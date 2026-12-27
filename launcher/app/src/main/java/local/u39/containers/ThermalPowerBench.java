package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 2.1 Read-only thermal, power & performance baseline tracker.
 * Stores up to MAX_SAMPLES snapshots in files/bench_history.tsv for idle-vs-running delta analysis.
 */
final class ThermalPowerBench {
    static final int MAX_SAMPLES = 50;

    static final class Sample {
        final long timestampMs;
        final String label;
        final boolean linuxRunning;
        final int batteryPct;
        final double batteryTempC;
        final int voltageMv;
        final int currentUa;
        final double powerWatts;
        final double thermalMaxC;
        final long bootMs;
        final long guestMemUsedMb;
        final long guestMemTotalMb;

        Sample(long timestampMs, String label, boolean linuxRunning, int batteryPct,
               double batteryTempC, int voltageMv, int currentUa, double thermalMaxC,
               long bootMs, long guestMemUsedMb, long guestMemTotalMb) {
            this.timestampMs = timestampMs;
            this.label = label == null ? "" : label.replace('\t', ' ').replace('\n', ' ').trim();
            this.linuxRunning = linuxRunning;
            this.batteryPct = batteryPct;
            this.batteryTempC = batteryTempC;
            this.voltageMv = voltageMv;
            this.currentUa = currentUa;
            this.powerWatts = estimatePowerWatts(voltageMv, currentUa);
            this.thermalMaxC = thermalMaxC;
            this.bootMs = bootMs;
            this.guestMemUsedMb = guestMemUsedMb;
            this.guestMemTotalMb = guestMemTotalMb;
        }
    }

    private final File historyFile;

    ThermalPowerBench(File homeDir) {
        this.historyFile = new File(homeDir, "bench_history.tsv");
    }

    static double estimatePowerWatts(int voltageMv, int currentUa) {
        if (voltageMv <= 0 || currentUa == 0) return -1.0;
        double volts = voltageMv / 1000.0;
        double amps = Math.abs((double) currentUa) / 1_000_000.0;
        return volts * amps;
    }

    /** Process-wide SELinux denial cache to prevent repeated avc: denied log spam. */
    private static volatile boolean procLoadavgBlocked = false;
    private static volatile boolean sysThermalBlocked = false;

    /**
     * Read first line of /proc/loadavg (read-only). Caches SELinux denial to avoid repeated probing.
     */
    static String readProcLoadavg() {
        if (procLoadavgBlocked) return "";
        File f = new File("/proc/loadavg");
        try {
            if (!f.canRead()) {
                procLoadavgBlocked = true;
                return "";
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line = br.readLine();
                return line == null ? "" : line.trim();
            }
        } catch (SecurityException e) {
            procLoadavgBlocked = true;
            return "";
        } catch (IOException e) {
            procLoadavgBlocked = true;
            return "";
        }
    }

    /**
     * List /sys/class/thermal entries (read-only). Caches SELinux denial to avoid repeated probing.
     */
    static File[] listThermalZones() {
        if (sysThermalBlocked) return null;
        File dir = new File("/sys/class/thermal");
        try {
            File[] zones = dir.listFiles();
            if (zones == null) {
                sysThermalBlocked = true;
                return null;
            }
            return zones;
        } catch (SecurityException e) {
            sysThermalBlocked = true;
            return null;
        }
    }

    /**
     * Read max CPU/SoC thermal zone temperature in Celsius from /sys/class/thermal (read-only).
     * Returns -1.0 if inaccessible under SELinux.
     */
    static double readMaxThermalZoneC() {
        File[] zones = listThermalZones();
        if (zones == null) return -1.0;
        double maxC = -1.0;
        for (File z : zones) {
            if (!z.getName().startsWith("thermal_zone")) continue;
            File tf = new File(z, "temp");
            if (!tf.canRead()) continue;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(tf), StandardCharsets.UTF_8))) {
                String line = br.readLine();
                if (line == null) continue;
                long raw = Long.parseLong(line.trim());
                double c = raw > 1000 ? raw / 1000.0 : (raw > 150 ? raw / 10.0 : raw);
                if (c > 0 && c < 130 && c > maxC) maxC = c;
            } catch (Exception ignored) {
            }
        }
        return maxC;
    }

    synchronized List<Sample> load() {
        List<Sample> list = new ArrayList<>();
        if (!historyFile.isFile()) return list;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(historyFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\t", -1);
                if (parts.length < 11) continue;
                try {
                    long ts = Long.parseLong(parts[0]);
                    String label = parts[1];
                    boolean running = "1".equals(parts[2]);
                    int pct = Integer.parseInt(parts[3]);
                    double tempC = Double.parseDouble(parts[4]);
                    int mv = Integer.parseInt(parts[5]);
                    int ua = Integer.parseInt(parts[6]);
                    double thC = Double.parseDouble(parts[7]);
                    long bootMs = Long.parseLong(parts[8]);
                    long memUsed = Long.parseLong(parts[9]);
                    long memTotal = Long.parseLong(parts[10]);
                    list.add(new Sample(ts, label, running, pct, tempC, mv, ua, thC, bootMs, memUsed, memTotal));
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        return list;
    }

    synchronized void append(Sample s) throws IOException {
        List<Sample> all = load();
        all.add(s);
        while (all.size() > MAX_SAMPLES) {
            all.remove(0);
        }
        save(all);
    }

    synchronized void clear() {
        if (historyFile.exists()) historyFile.delete();
    }

    private void save(List<Sample> list) throws IOException {
        File parent = historyFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(historyFile.getParentFile(), historyFile.getName() + ".tmp");
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
            bw.write("# ts\tlabel\trunning\tpct\ttempC\tmV\tuA\tthermalMaxC\tbootMs\tmemUsedMb\tmemTotalMb\n");
            for (Sample s : list) {
                bw.write(s.timestampMs + "\t" + s.label + "\t" + (s.linuxRunning ? "1" : "0") + "\t"
                        + s.batteryPct + "\t" + String.format(Locale.US, "%.1f", s.batteryTempC) + "\t"
                        + s.voltageMv + "\t" + s.currentUa + "\t"
                        + String.format(Locale.US, "%.1f", s.thermalMaxC) + "\t"
                        + s.bootMs + "\t" + s.guestMemUsedMb + "\t" + s.guestMemTotalMb + "\n");
            }
        }
        if (!tmp.renameTo(historyFile)) {
            historyFile.delete();
            if (!tmp.renameTo(historyFile)) {
                throw new IOException("无法保存性能基线历史: " + historyFile.getName());
            }
        }
    }

    /**
     * Compare the latest stopped baseline against the latest running snapshot.
     */
    static String formatDeltaSummary(List<Sample> samples) {
        if (samples == null || samples.isEmpty()) {
            return "尚未采集快照。建议在 Linux 停机态先采 1 次「停机基线」，启动后再采 1 次「UML 运行态」进行温升与功耗对比。";
        }
        Sample lastIdle = null;
        Sample lastRun = null;
        for (Sample s : samples) {
            if (s.linuxRunning) lastRun = s;
            else lastIdle = s;
        }
        if (lastIdle == null || lastRun == null) {
            return String.format(Locale.US, "已采集 %d 条快照（当前仅有%s记录，再采集一次%s即可生成温升/功耗差值）。",
                    samples.size(),
                    lastRun != null ? "运行态" : "停机基线",
                    lastRun != null ? "停机基线" : "UML 运行态");
        }
        double dTemp = lastRun.batteryTempC - lastIdle.batteryTempC;
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "停机基线 (%.1f°C) → 运行态 (%.1f°C)：温升 %+.1f°C",
                lastIdle.batteryTempC, lastRun.batteryTempC, dTemp));
        if (lastIdle.powerWatts >= 0 && lastRun.powerWatts >= 0) {
            double dPow = lastRun.powerWatts - lastIdle.powerWatts;
            sb.append(String.format(Locale.US, " · 功耗 %.2fW → %.2fW (%+.2fW)",
                    lastIdle.powerWatts, lastRun.powerWatts, dPow));
        } else {
            sb.append(" · 电流传感器未上报（跳过功率差值）");
        }
        if (lastRun.bootMs > 0) {
            sb.append(String.format(Locale.US, " · 启动耗时 %.1fs", lastRun.bootMs / 1000.0));
        }
        return sb.toString();
    }

    static String formatSampleLine(Sample s) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(s.timestampMs));
        String pow = s.powerWatts >= 0 ? String.format(Locale.US, "%.2fW", s.powerWatts) : "N/A";
        String th = s.thermalMaxC > 0 ? String.format(Locale.US, "SoC %.1f°C", s.thermalMaxC) : "SoC 受限";
        String mem = s.guestMemTotalMb > 0 ? (s.guestMemUsedMb + "/" + s.guestMemTotalMb + " MiB") : "-";
        return String.format(Locale.US, "[%s] %s · 电量 %d%% · 电池 %.1f°C · 功率 %s · %s · 客体内存 %s",
                time, s.label, s.batteryPct, s.batteryTempC, pow, th, mem);
    }
}
