package local.u39.containers;

import java.util.*;

/**
 * 1.6 Read-Only Resource Monitor Parser & Rate-Limiter (pure Java, unit-testable).
 * Parses guest /proc/loadavg, /proc/meminfo, `df -h /persist`, and `docker stats --no-stream`
 * in a single lightweight read-only command with strict minimum poll interval (5s).
 */
final class ResourceMonitor {
    static final long MIN_POLL_INTERVAL_MS = 5_000L;

    static final String GUEST_SNAPSHOT_CMD =
            "printf '===LOAD===\\n'; cat /proc/loadavg 2>/dev/null || true; "
          + "printf '===MEM===\\n'; grep -E '^(MemTotal|MemAvailable|MemFree|Buffers|Cached):' /proc/meminfo 2>/dev/null || true; "
          + "printf '===DF===\\n'; df -h /persist 2>/dev/null | tail -n 1 || true; "
          + "printf '===STATS===\\n'; docker stats --no-stream --format '{{.Name}}\\t{{.CPUPerc}}\\t{{.MemUsage}}\\t{{.NetIO}}\\t{{.BlockIO}}' 2>/dev/null || true";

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

        GuestSnapshot(String loadAvg, long memTotalKb, long memUsedKb, int memPercent,
                      String persistLine, List<ContainerStat> containers, long collectedAtMs) {
            this.loadAvg = loadAvg == null ? "" : loadAvg;
            this.memTotalKb = memTotalKb;
            this.memUsedKb = memUsedKb;
            this.memPercent = memPercent;
            this.persistLine = persistLine == null ? "" : persistLine;
            this.containers = containers == null ? Collections.emptyList() : containers;
            this.collectedAtMs = collectedAtMs;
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
        List<ContainerStat> stats = new ArrayList<>();

        if (raw != null) {
            for (String line : raw.split("\r?\n")) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (t.equals("===LOAD===")) { section = "LOAD"; continue; }
                if (t.equals("===MEM===")) { section = "MEM"; continue; }
                if (t.equals("===DF===")) { section = "DF"; continue; }
                if (t.equals("===STATS===")) { section = "STATS"; continue; }

                switch (section) {
                    case "LOAD": {
                        String[] p = t.split("\\s+");
                        if (p.length >= 3) loadAvg = p[0] + " / " + p[1] + " / " + p[2];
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
                    case "STATS": {
                        String[] p = line.split("\t");
                        if (p.length >= 5) {
                            stats.add(new ContainerStat(
                                    p[0].trim(), p[1].trim(), p[2].trim(), p[3].trim(), p[4].trim()));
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
        return new GuestSnapshot(loadAvg, memTotal, used, pct, persistLine, stats, nowMs);
    }

    static String formatMemMb(long kb) {
        if (kb <= 0) return "0 MiB";
        return String.format(Locale.US, "%.0f MiB", kb / 1024.0);
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }
}
