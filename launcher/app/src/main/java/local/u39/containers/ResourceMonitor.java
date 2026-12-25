package local.u39.containers;

import java.util.*;

/**
 * 1.6 / 3.4 Read-Only Resource Monitor & Unified Service Center Model (pure Java, unit-testable).
 * - Parses guest /proc/loadavg, /proc/meminfo, /proc/uptime, `df -h /persist`, `docker stats`
 * - Analyzes multi-source CPU platform identification with explicit confidence levels (never guesses exact SoC)
 * - Parses thermal zones, CPU frequency clusters, uptime formatting, and unified service health states
 */
final class ResourceMonitor {
    static final long MIN_POLL_INTERVAL_MS = 5_000L;

    static final String GUEST_SNAPSHOT_CMD =
            "printf '===LOAD===\\n'; cat /proc/loadavg 2>/dev/null || true; "
          + "printf '===MEM===\\n'; grep -E '^(MemTotal|MemAvailable|MemFree|Buffers|Cached):' /proc/meminfo 2>/dev/null || true; "
          + "printf '===DF===\\n'; df -h /persist 2>/dev/null | tail -n 1 || true; "
          + "printf '===UPTIME===\\n'; cat /proc/uptime 2>/dev/null || true; "
          + "printf '===DOCKER_SVC===\\n'; docker info --format '{{.ServerVersion}}|{{.ContainersRunning}}|{{.Containers}}' 2>/dev/null || echo 'UNAVAILABLE'; "
          + "printf '===STATS===\\n'; docker stats --no-stream --format '{{.Name}}\\t{{.CPUPerc}}\\t{{.MemUsage}}\\t{{.NetIO}}\\t{{.BlockIO}}' 2>/dev/null || true; "
          + "printf '===STAT===\\n'; grep '^cpu[0-9]' /proc/stat 2>/dev/null || true; "
          + "printf '===CTIME===\\n'; for c in $(docker ps -q 2>/dev/null); do n=$(docker inspect --format '{{.Name}}' $c 2>/dev/null | sed 's|^/||'); cid=$(docker inspect --format '{{.Id}}' $c 2>/dev/null); cg=\"/sys/fs/cgroup/docker/$cid/cpu.stat\"; if [ -f \"$cg\" ]; then t=$(awk '/^usage_usec /{printf \"%d\", $2/10000}' \"$cg\" 2>/dev/null || echo 0); else p=$(docker inspect --format '{{.State.Pid}}' $c 2>/dev/null); t=$(awk '{print $14+$15}' /proc/$p/stat 2>/dev/null || echo 0); fi; echo \"$n|$t\"; done 2>/dev/null || true; "
          + "printf '===MOUNTS===\\n'; df -hP 2>/dev/null | awk 'NR>1 && $1 !~ /^(tmpfs|devtmpfs|overlay|proc|sysfs|none)$/ {printf \"%s|%s|%s|%s|%s|%s\\n\", $1, $2, $3, $4, $5, $6}' | head -n 8 || true; "
          + "printf '===FDS===\\n'; cat /proc/sys/fs/file-nr 2>/dev/null || true; "
          + "printf '===TCP===\\n'; cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | awk 'NF>=4 && $4 ~ /^[0-9A-Fa-f][0-9A-Fa-f]$/ {if($4==\"01\")e++; else if($4==\"0A\")l++; else if($4==\"06\")tw++; else if($4==\"08\")cw++; else o++} END{printf \"%d|%d|%d|%d|%d\\n\", e+0, l+0, tw+0, cw+0, o+0}' || true; "
          + "printf '===NET===\\n'; awk 'NR>2 {gsub(/:/,\" \",$0); if($1!=\"lo\" && $1!=\"\") {rx+=$2; tx+=$10}} END{printf \"%s|%s\\n\", rx+0, tx+0}' /proc/net/dev 2>/dev/null || true; "
          + "printf '===PROCS===\\n'; ps -o pid,user,rss,comm 2>/dev/null | awk 'NR>1 {printf \"%s|%s|%s|%s\\n\", $1, $2, $3, $4}' | sort -t'|' -k3 -nr | head -n 5 || true";

    enum Confidence {
        HIGH("高可信"),
        MEDIUM("中可信"),
        LOW("低可信");
        final String label;
        Confidence(String label) { this.label = label; }
    }

    enum ServiceState {
        RUNNING("运行中"),
        STOPPED("已停止"),
        DEGRADED("异常/受限"),
        UNAVAILABLE("不可用/未部署");
        final String label;
        ServiceState(String label) { this.label = label; }
    }

    static final class CpuEvidence {
        final String source;
        final String rawValue;
        final Confidence confidence;
        final String note;

        CpuEvidence(String source, String rawValue, Confidence confidence, String note) {
            this.source = source;
            this.rawValue = rawValue;
            this.confidence = confidence;
            this.note = note;
        }
    }

    static final class CpuPlatformReport {
        final List<CpuEvidence> evidences;
        final int reportedCores;
        final boolean hasConflict;
        final String summary;

        CpuPlatformReport(List<CpuEvidence> evidences, int reportedCores, boolean hasConflict, String summary) {
            this.evidences = Collections.unmodifiableList(evidences);
            this.reportedCores = reportedCores;
            this.hasConflict = hasConflict;
            this.summary = summary;
        }
    }

    static final class ThermalReading {
        final String zone;
        final String type;
        final double tempC;

        ThermalReading(String zone, String type, double tempC) {
            this.zone = zone;
            this.type = type;
            this.tempC = tempC;
        }
    }

    static final class ServiceStatus {
        final String id;
        final String name;
        final ServiceState state;
        final String detail;
        final long checkedAtMs;

        ServiceStatus(String id, String name, ServiceState state, String detail, long checkedAtMs) {
            this.id = id;
            this.name = name;
            this.state = state;
            this.detail = detail == null ? "" : detail;
            this.checkedAtMs = checkedAtMs;
        }
    }

    static final class ContainerStat {
        final String name;
        final String cpu;
        final String mem;
        final String netIo;
        final String blockIo;

        ContainerStat(String name, String cpu, String mem, String netIo, String blockIo) {
            this.name = name;
            this.cpu = cpu;
            this.mem = mem;
            this.netIo = netIo;
            this.blockIo = blockIo;
        }
    }

    static final class GuestSnapshot {
        final String loadAvg;
        final long memTotalKb;
        final long memUsedKb;
        final int memPercent;
        final String persistLine;
        final List<ContainerStat> containers;
        final long collectedAtMs;
        final long uptimeSec;
        final String dockerVersion;
        final int dockerRunning;
        final int dockerTotal;
        final boolean dockerHealthy;
        final Map<String, long[]> cpuStats;
        final Map<String, Long> containerCpuTicks;
        final long memBuffersKb;
        final long memCachedKb;
        final int tasksRunning;
        final int tasksTotal;
        final long fdOpen;
        final long fdMax;
        final int tcpEstab;
        final int tcpListen;
        final int tcpTimeWait;
        final int tcpCloseWait;
        final int tcpOther;
        final boolean hasTcpStats;
        final long netRxBytes;
        final long netTxBytes;
        final List<ClusterNodeState.DiskMountStat> disks;
        final List<ClusterNodeState.TopProcStat> topProcs;

        GuestSnapshot(String loadAvg, long memTotalKb, long memUsedKb, int memPercent,
                      String persistLine, List<ContainerStat> containers, long collectedAtMs) {
            this(loadAvg, memTotalKb, memUsedKb, memPercent, persistLine, containers, collectedAtMs,
                    0L, "", 0, 0, false, null, null);
        }

        GuestSnapshot(String loadAvg, long memTotalKb, long memUsedKb, int memPercent,
                      String persistLine, List<ContainerStat> containers, long collectedAtMs,
                      long uptimeSec, String dockerVersion, int dockerRunning, int dockerTotal, boolean dockerHealthy) {
            this(loadAvg, memTotalKb, memUsedKb, memPercent, persistLine, containers, collectedAtMs,
                    uptimeSec, dockerVersion, dockerRunning, dockerTotal, dockerHealthy, null, null);
        }

        GuestSnapshot(String loadAvg, long memTotalKb, long memUsedKb, int memPercent,
                      String persistLine, List<ContainerStat> containers, long collectedAtMs,
                      long uptimeSec, String dockerVersion, int dockerRunning, int dockerTotal, boolean dockerHealthy,
                      Map<String, long[]> cpuStats, Map<String, Long> containerCpuTicks) {
            this(loadAvg, memTotalKb, memUsedKb, memPercent, persistLine, containers, collectedAtMs,
                    uptimeSec, dockerVersion, dockerRunning, dockerTotal, dockerHealthy, cpuStats, containerCpuTicks,
                    0L, 0L, 0, 0, 0L, 0L, 0, 0, 0, 0, 0, false, 0L, 0L,
                    Collections.emptyList(), Collections.emptyList());
        }

        GuestSnapshot(String loadAvg, long memTotalKb, long memUsedKb, int memPercent,
                      String persistLine, List<ContainerStat> containers, long collectedAtMs,
                      long uptimeSec, String dockerVersion, int dockerRunning, int dockerTotal, boolean dockerHealthy,
                      Map<String, long[]> cpuStats, Map<String, Long> containerCpuTicks,
                      long memBuffersKb, long memCachedKb, int tasksRunning, int tasksTotal,
                      long fdOpen, long fdMax, int tcpEstab, int tcpListen, int tcpTimeWait,
                      int tcpCloseWait, int tcpOther, boolean hasTcpStats,
                      long netRxBytes, long netTxBytes,
                      List<ClusterNodeState.DiskMountStat> disks,
                      List<ClusterNodeState.TopProcStat> topProcs) {
            this.loadAvg = loadAvg == null ? "" : loadAvg;
            this.memTotalKb = memTotalKb;
            this.memUsedKb = memUsedKb;
            this.memPercent = memPercent;
            this.persistLine = persistLine == null ? "" : persistLine;
            this.containers = containers == null ? Collections.emptyList() : containers;
            this.collectedAtMs = collectedAtMs;
            this.uptimeSec = uptimeSec;
            this.dockerVersion = dockerVersion == null ? "" : dockerVersion;
            this.dockerRunning = dockerRunning;
            this.dockerTotal = dockerTotal;
            this.dockerHealthy = dockerHealthy;
            this.cpuStats = cpuStats == null ? Collections.emptyMap() : cpuStats;
            this.containerCpuTicks = containerCpuTicks == null ? Collections.emptyMap() : containerCpuTicks;
            this.memBuffersKb = Math.max(0L, memBuffersKb);
            this.memCachedKb = Math.max(0L, memCachedKb);
            this.tasksRunning = Math.max(0, tasksRunning);
            this.tasksTotal = Math.max(0, tasksTotal);
            this.fdOpen = Math.max(0L, fdOpen);
            this.fdMax = Math.max(0L, fdMax);
            this.tcpEstab = Math.max(0, tcpEstab);
            this.tcpListen = Math.max(0, tcpListen);
            this.tcpTimeWait = Math.max(0, tcpTimeWait);
            this.tcpCloseWait = Math.max(0, tcpCloseWait);
            this.tcpOther = Math.max(0, tcpOther);
            this.hasTcpStats = hasTcpStats;
            this.netRxBytes = Math.max(0L, netRxBytes);
            this.netTxBytes = Math.max(0L, netTxBytes);
            this.disks = disks == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(disks));
            this.topProcs = topProcs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(topProcs));
        }
    }

    private long lastPollMs = 0L;

    synchronized boolean shouldPoll(long nowMs, boolean force) {
        if (!force && lastPollMs > 0 && (nowMs - lastPollMs) < MIN_POLL_INTERVAL_MS) {
            return false;
        }
        lastPollMs = nowMs;
        return true;
    }

    synchronized void resetThrottle() {
        lastPollMs = 0L;
    }

    static GuestSnapshot parseGuestSnapshot(String raw, long nowMs) {
        String section = "";
        String loadAvg = "-";
        long memTotal = 0, memAvail = -1, memFree = 0, buffers = 0, cached = 0;
        String persistLine = "-";
        long uptimeSec = 0L;
        String dockerVersion = "";
        int dockerRunning = 0, dockerTotal = 0;
        boolean dockerHealthy = false;
        List<ContainerStat> stats = new ArrayList<>();
        Map<String, long[]> cpuStats = new LinkedHashMap<>();
        Map<String, Long> containerCpuTicks = new LinkedHashMap<>();
        int tasksRunning = 0, tasksTotal = 0;
        long fdOpen = 0L, fdMax = 0L;
        int tcpEstab = 0, tcpListen = 0, tcpTimeWait = 0, tcpCloseWait = 0, tcpOther = 0;
        boolean hasTcpStats = false;
        long netRxBytes = 0L, netTxBytes = 0L;
        List<ClusterNodeState.DiskMountStat> disks = new ArrayList<>();
        List<ClusterNodeState.TopProcStat> topProcs = new ArrayList<>();

        if (raw != null) {
            for (String line : raw.split("\r?\n")) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (t.equals("===LOAD===")) { section = "LOAD"; continue; }
                if (t.equals("===MEM===")) { section = "MEM"; continue; }
                if (t.equals("===DF===")) { section = "DF"; continue; }
                if (t.equals("===UPTIME===")) { section = "UPTIME"; continue; }
                if (t.equals("===DOCKER_SVC===")) { section = "DOCKER_SVC"; continue; }
                if (t.equals("===STATS===")) { section = "STATS"; continue; }
                if (t.equals("===STAT===")) { section = "STAT"; continue; }
                if (t.equals("===CTIME===")) { section = "CTIME"; continue; }
                if (t.equals("===MOUNTS===")) { section = "MOUNTS"; continue; }
                if (t.equals("===FDS===")) { section = "FDS"; continue; }
                if (t.equals("===TCP===")) { section = "TCP"; continue; }
                if (t.equals("===NET===")) { section = "NET"; continue; }
                if (t.equals("===PROCS===")) { section = "PROCS"; continue; }

                switch (section) {
                    case "LOAD": {
                        String[] p = t.split("\\s+");
                        if (p.length >= 3) loadAvg = p[0] + " / " + p[1] + " / " + p[2];
                        if (p.length >= 4 && p[3].contains("/")) {
                            String[] tp = p[3].split("/");
                            if (tp.length >= 2) {
                                tasksRunning = (int) parseLong(tp[0], 0L);
                                tasksTotal = (int) parseLong(tp[1], 0L);
                            }
                        }
                        break;
                    }
                    case "MEM": {
                        String[] p = t.split("\\s+");
                        if (p.length >= 2) {
                            long kb = parseLong(p[1], 0L);
                            if (t.startsWith("MemTotal:")) memTotal = kb;
                            else if (t.startsWith("MemAvailable:")) memAvail = kb;
                            else if (t.startsWith("MemFree:")) memFree = kb;
                            else if (t.startsWith("Buffers:")) buffers = kb;
                            else if (t.startsWith("Cached:")) cached = kb;
                        }
                        break;
                    }
                    case "DF": {
                        String[] p = t.split("\\s+");
                        if (p.length >= 5) {
                            persistLine = "已用 " + p[2] + " / " + p[1] + "（可用 " + p[3] + "，" + p[4] + "）";
                        } else {
                            persistLine = t;
                        }
                        break;
                    }
                    case "UPTIME": {
                        String[] p = t.split("\\s+");
                        if (p.length >= 1) {
                            try { uptimeSec = (long) Double.parseDouble(p[0]); } catch (NumberFormatException ignored) {}
                        }
                        break;
                    }
                    case "DOCKER_SVC": {
                        if (!"UNAVAILABLE".equals(t) && t.contains("|")) {
                            String[] p = t.split("\\|");
                            if (p.length >= 3 && !p[0].trim().isEmpty()) {
                                dockerVersion = p[0].trim();
                                dockerRunning = (int) parseLong(p[1], 0L);
                                dockerTotal = (int) parseLong(p[2], 0L);
                                dockerHealthy = true;
                            }
                        }
                        break;
                    }
                    case "STATS": {
                        String[] p = line.split("\t");
                        if (p.length >= 5) {
                            stats.add(new ContainerStat(
                                    p[0].trim(), p[1].trim(), p[2].trim(), p[3].trim(), p[4].trim()));
                        }
                        break;
                    }
                    case "STAT": {
                        String[] p = t.split("\\s+");
                        if (p.length >= 5 && p[0].startsWith("cpu")) {
                            long user = parseLong(p[1], 0L);
                            long nice = parseLong(p[2], 0L);
                            long sys = parseLong(p[3], 0L);
                            long idle = parseLong(p[4], 0L);
                            long iowait = p.length > 5 ? parseLong(p[5], 0L) : 0L;
                            long irq = p.length > 6 ? parseLong(p[6], 0L) : 0L;
                            long softirq = p.length > 7 ? parseLong(p[7], 0L) : 0L;
                            long busy = user + nice + sys + irq + softirq;
                            long total = busy + idle + iowait;
                            cpuStats.put(p[0], new long[]{busy, total});
                        }
                        break;
                    }
                    case "CTIME": {
                        int bar = t.indexOf('|');
                        if (bar > 0) {
                            String name = t.substring(0, bar).trim();
                            long ticks = parseLong(t.substring(bar + 1).trim(), 0L);
                            containerCpuTicks.put(name, ticks);
                        }
                        break;
                    }
                    case "MOUNTS": {
                        String[] mp = t.split("\\|", 6);
                        if (mp.length >= 6) {
                            int pct = (int) parseLong(mp[4].replace("%", "").trim(), 0L);
                            disks.add(new ClusterNodeState.DiskMountStat(
                                    mp[0].trim(), mp[5].trim(), "",
                                    mp[2].trim(), mp[1].trim(), mp[3].trim(), pct, -1));
                        }
                        break;
                    }
                    case "FDS": {
                        String[] fp = t.split("\\s+");
                        if (fp.length >= 3) {
                            fdOpen = parseLong(fp[0], 0L);
                            fdMax = parseLong(fp[2], 0L);
                        }
                        break;
                    }
                    case "TCP": {
                        String[] tp = t.split("\\|");
                        if (tp.length >= 5) {
                            tcpEstab = (int) parseLong(tp[0], 0L);
                            tcpListen = (int) parseLong(tp[1], 0L);
                            tcpTimeWait = (int) parseLong(tp[2], 0L);
                            tcpCloseWait = (int) parseLong(tp[3], 0L);
                            tcpOther = (int) parseLong(tp[4], 0L);
                            hasTcpStats = true;
                        }
                        break;
                    }
                    case "NET": {
                        String[] np = t.split("\\|");
                        if (np.length >= 2) {
                            netRxBytes = parseLong(np[0], 0L);
                            netTxBytes = parseLong(np[1], 0L);
                        }
                        break;
                    }
                    case "PROCS": {
                        String[] pp = t.split("\\|", 4);
                        if (pp.length >= 4) {
                            long rssKb = parseLong(pp[2], 0L);
                            double memPct = memTotal > 0 ? Math.min(100.0, rssKb * 100.0 / memTotal) : 0.0;
                            topProcs.add(new ClusterNodeState.TopProcStat(
                                    (int) parseLong(pp[0], 0L), pp[1].trim(),
                                    rssKb / 1024.0, memPct, pp[3].trim()));
                        }
                        break;
                    }
                    default:
                        break;
                }
            }
        }

        long avail = memAvail >= 0 ? memAvail : (memFree + buffers + cached);
        long used = Math.max(0L, memTotal - avail);
        int pct = memTotal > 0 ? (int) Math.min(100, Math.round(used * 100.0 / memTotal)) : 0;
        return new GuestSnapshot(loadAvg, memTotal, used, pct, persistLine, stats, nowMs,
                uptimeSec, dockerVersion, dockerRunning, dockerTotal, dockerHealthy, cpuStats, containerCpuTicks,
                buffers, cached, tasksRunning, tasksTotal, fdOpen, fdMax,
                tcpEstab, tcpListen, tcpTimeWait, tcpCloseWait, tcpOther, hasTcpStats,
                netRxBytes, netTxBytes, disks, topProcs);
    }

    /**
     * v3.4 Multi-source CPU platform identification.
     * Preserves all raw identification fields with confidence tags and flags conflicts
     * without guessing an exact SoC marketing name.
     */
    static CpuPlatformReport analyzeCpuPlatform(Map<String, String> props, String procCpuinfo) {
        List<CpuEvidence> list = new ArrayList<>();
        Set<String> normalizedTokens = new LinkedHashSet<>();

        if (props != null) {
            addPropEvidence(list, normalizedTokens, props, "ro.board.platform", Confidence.HIGH, "内核/板级平台标识");
            addPropEvidence(list, normalizedTokens, props, "ro.soc.model", Confidence.HIGH, "Android SoC 属性");
            addPropEvidence(list, normalizedTokens, props, "ro.hardware", Confidence.MEDIUM, "HAL 硬件平台名（可能为通用代号）");
            addPropEvidence(list, normalizedTokens, props, "Build.HARDWARE", Confidence.MEDIUM, "Android Build.HARDWARE");
            addPropEvidence(list, normalizedTokens, props, "Build.BOARD", Confidence.LOW, "主板/ODM 代号（常与芯片名不同）");
        }

        int cores = 0;
        String hwLine = "";
        Set<String> parts = new LinkedHashSet<>();
        String impl = "";
        if (procCpuinfo != null && !procCpuinfo.isEmpty()) {
            for (String line : procCpuinfo.split("\r?\n")) {
                String t = line.trim();
                if (t.startsWith("processor")) {
                    cores++;
                } else if (t.startsWith("Hardware")) {
                    int idx = t.indexOf(':');
                    if (idx >= 0) hwLine = t.substring(idx + 1).trim();
                } else if (t.startsWith("CPU implementer")) {
                    int idx = t.indexOf(':');
                    if (idx >= 0) impl = t.substring(idx + 1).trim();
                } else if (t.startsWith("CPU part")) {
                    int idx = t.indexOf(':');
                    if (idx >= 0) parts.add(t.substring(idx + 1).trim());
                }
            }
        }
        if (!hwLine.isEmpty()) {
            list.add(new CpuEvidence("/proc/cpuinfo Hardware", hwLine, Confidence.MEDIUM, "内核上报硬件名（GSI/原厂内核可能保留旧代号）"));
            normalizedTokens.add(hwLine.toLowerCase(Locale.US));
        }
        if (!impl.isEmpty() || !parts.isEmpty()) {
            String archVal = (impl.isEmpty() ? "" : ("impl=" + impl + " "))
                    + (parts.isEmpty() ? "" : ("part=" + String.join(",", parts)));
            list.add(new CpuEvidence("/proc/cpuinfo 架构微码", archVal.trim(), Confidence.HIGH, "直接来自 ARM 寄存器，不依赖 ROM 字符串"));
        }

        boolean conflict = normalizedTokens.size() > 1;
        String summary;
        if (list.isEmpty()) {
            summary = "未读取到有效 CPU 平台字段";
        } else if (conflict) {
            summary = "检测到多源识别结果（" + normalizedTokens.size() + " 项差异），保留原始字段不猜测精确型号";
        } else {
            summary = "各来源标识一致：" + list.get(0).rawValue;
        }
        return new CpuPlatformReport(list, cores, conflict, summary);
    }

    private static void addPropEvidence(List<CpuEvidence> list, Set<String> normTokens,
                                        Map<String, String> props, String key, Confidence conf, String note) {
        String v = props.get(key);
        if (v == null) return;
        String clean = v.trim();
        if (clean.isEmpty() || "unknown".equalsIgnoreCase(clean)) return;
        list.add(new CpuEvidence(key, clean, conf, note));
        normTokens.add(clean.toLowerCase(Locale.US));
    }

    /**
     * Parse thermal zone lines formatted as "thermal_zone0|battery|32500".
     * Normalizes millidegree values (>= 1000) to Celsius and filters invalid readings.
     */
    static List<ThermalReading> parseThermalZones(String raw) {
        List<ThermalReading> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String line : raw.split("\r?\n")) {
            String[] p = line.trim().split("\\|");
            if (p.length < 3) continue;
            String zone = p[0].trim();
            String type = p[1].trim();
            if (type.isEmpty()) type = zone;
            double v;
            try { v = Double.parseDouble(p[2].trim()); } catch (NumberFormatException e) { continue; }
            if (Math.abs(v) >= 1000.0) v = v / 1000.0;
            if (v < -10.0 || v > 125.0) continue;
            out.add(new ThermalReading(zone, type, v));
        }
        return out;
    }

    /**
     * Format per-core CPU frequencies (kHz values separated by spaces/newlines) into readable MHz ranges.
     */
    static String formatCpuFreqsKhz(List<Long> khzList) {
        if (khzList == null || khzList.isEmpty()) return "不可读";
        long min = Long.MAX_VALUE, max = Long.MIN_VALUE;
        int valid = 0;
        for (Long v : khzList) {
            if (v == null || v <= 0) continue;
            if (v < min) min = v;
            if (v > max) max = v;
            valid++;
        }
        if (valid == 0) return "不可读";
        if (min == max) {
            return String.format(Locale.US, "%d MHz（%d 核）", Math.round(max / 1000.0), valid);
        }
        return String.format(Locale.US, "%d – %d MHz（%d 核在线）",
                Math.round(min / 1000.0), Math.round(max / 1000.0), valid);
    }

    static String formatUptime(long uptimeMs) {
        if (uptimeMs <= 0) return "0s";
        long totalSec = uptimeMs / 1000L;
        long days = totalSec / 86400L;
        long hours = (totalSec % 86400L) / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (days > 0) return String.format(Locale.US, "%d 天 %d 小时 %d 分", days, hours, mins);
        if (hours > 0) return String.format(Locale.US, "%d 小时 %d 分 %d 秒", hours, mins, secs);
        if (mins > 0) return String.format(Locale.US, "%d 分 %d 秒", mins, secs);
        return secs + " 秒";
    }

    /**
     * Evaluate unified service status for UML Linux Guest, Docker Daemon, and Debian Chroot.
     */
    static List<ServiceStatus> evaluateServices(boolean umlRunning, boolean umlReady, boolean ptyReady,
                                                GuestSnapshot guestSnap,
                                                EnvironmentHub.EnvSnapshot debianSnap,
                                                long nowMs) {
        List<ServiceStatus> list = new ArrayList<>();
        // 1. UML Guest Engine
        ServiceState umlState;
        String umlDetail;
        if (umlRunning && umlReady && ptyReady) {
            umlState = ServiceState.RUNNING;
            umlDetail = "客体就绪 · PTY 端口正常" + (guestSnap != null && guestSnap.uptimeSec > 0
                    ? (" · 已运行 " + formatUptime(guestSnap.uptimeSec * 1000L)) : "");
        } else if (umlRunning) {
            umlState = ServiceState.DEGRADED;
            umlDetail = "启动中或 PTY 尚未就绪";
        } else {
            umlState = ServiceState.STOPPED;
            umlDetail = "已安全停机（零后台能耗）";
        }
        list.add(new ServiceStatus("uml", "UML ARM64 Linux 虚拟机", umlState, umlDetail, nowMs));

        // 2. Docker Daemon inside UML
        ServiceState docState;
        String docDetail;
        if (!umlRunning || !umlReady) {
            docState = ServiceState.STOPPED;
            docDetail = "随 UML 虚拟机停机";
        } else if (guestSnap != null && guestSnap.dockerHealthy) {
            docState = ServiceState.RUNNING;
            docDetail = "Docker " + guestSnap.dockerVersion + " · 运行中 " + guestSnap.dockerRunning + " / 总计 " + guestSnap.dockerTotal + " 容器";
        } else {
            docState = ServiceState.DEGRADED;
            docDetail = "等待采样或 dockerd 未响应";
        }
        list.add(new ServiceStatus("docker", "Docker 容器服务（UML 客体内）", docState, docDetail, nowMs));

        // 3. Debian Chroot on Android Host
        ServiceState debState;
        String debDetail;
        if (debianSnap == null) {
            debState = ServiceState.UNAVAILABLE;
            debDetail = "尚未探测（点击健康检查只读复核）";
        } else if (debianSnap.state == EnvironmentHub.AccessState.READY) {
            debState = ServiceState.RUNNING;
            debDetail = debianSnap.detail.isEmpty() ? debianSnap.statusText : debianSnap.detail;
        } else if (debianSnap.state == EnvironmentHub.AccessState.PERMISSION_DENIED) {
            debState = ServiceState.DEGRADED;
            debDetail = "目录权限受限（宿主机 Chroot，需 RootManager 授权访问）";
        } else if (debianSnap.state == EnvironmentHub.AccessState.STOPPED) {
            debState = ServiceState.STOPPED;
            debDetail = debianSnap.detail.isEmpty() ? debianSnap.statusText : debianSnap.detail;
        } else {
            debState = ServiceState.UNAVAILABLE;
            debDetail = debianSnap.detail.isEmpty() ? debianSnap.statusText : debianSnap.detail;
        }
        list.add(new ServiceStatus("debian", "Debian Chroot 环境（宿主机）", debState, debDetail, nowMs));
        return list;
    }

    static String formatMemMb(long kb) {
        if (kb <= 0) return "0 MiB";
        return String.format(Locale.US, "%.0f MiB", kb / 1024.0);
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }
}
