package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 2.8 Long-Running Unattended Stability & Charge/Discharge Power Bucket Tracker.
 * - Persists up to MAX_POINTS time-series samples in stability_history.tsv for trend charts.
 * - Strictly separates CHARGING vs DISCHARGING (battery) power/thermal buckets so charging
 *   heat and current never pollute battery endurance measurements.
 */
final class StabilityTracker {
    static final int MAX_POINTS = 120;

    static final class Point {
        final long timestampMs;
        final boolean linuxRunning;
        final boolean charging;
        final int batteryPct;
        final double batteryTempC;
        final double powerWatts;   // -1 if unavailable
        final double guestMemPct;  // 0..100, -1 if stopped
        final double load1m;       // -1 if stopped
        final long uptimeSec;

        Point(long timestampMs, boolean linuxRunning, boolean charging, int batteryPct,
              double batteryTempC, double powerWatts, double guestMemPct, double load1m, long uptimeSec) {
            this.timestampMs = timestampMs;
            this.linuxRunning = linuxRunning;
            this.charging = charging;
            this.batteryPct = batteryPct;
            this.batteryTempC = batteryTempC;
            this.powerWatts = powerWatts;
            this.guestMemPct = guestMemPct;
            this.load1m = load1m;
            this.uptimeSec = uptimeSec;
        }
    }

    static final class BucketStats {
        final int count;
        final double avgTempC;
        final double maxTempC;
        final double avgPowerW; // -1 if none
        final double maxMemPct; // -1 if none

        BucketStats(int count, double avgTempC, double maxTempC, double avgPowerW, double maxMemPct) {
            this.count = count;
            this.avgTempC = avgTempC;
            this.maxTempC = maxTempC;
            this.avgPowerW = avgPowerW;
            this.maxMemPct = maxMemPct;
        }
    }

    static final class Summary {
        final BucketStats batteryRunning;
        final BucketStats chargingRunning;
        final BucketStats idle;
        final long maxContinuousUptimeSec;
        final String enduranceTier;

        Summary(BucketStats batteryRunning, BucketStats chargingRunning, BucketStats idle,
                long maxContinuousUptimeSec, String enduranceTier) {
            this.batteryRunning = batteryRunning;
            this.chargingRunning = chargingRunning;
            this.idle = idle;
            this.maxContinuousUptimeSec = maxContinuousUptimeSec;
            this.enduranceTier = enduranceTier;
        }
    }

    private final File historyFile;

    StabilityTracker(File homeDir) {
        this.historyFile = new File(homeDir, "stability_history.tsv");
    }

    synchronized List<Point> load() {
        List<Point> out = new ArrayList<>();
        if (!historyFile.isFile()) return out;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(historyFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] c = line.split("\t", -1);
                if (c.length < 9) continue;
                try {
                    out.add(new Point(
                            Long.parseLong(c[0]),
                            "1".equals(c[1]),
                            "1".equals(c[2]),
                            Integer.parseInt(c[3]),
                            Double.parseDouble(c[4]),
                            Double.parseDouble(c[5]),
                            Double.parseDouble(c[6]),
                            Double.parseDouble(c[7]),
                            Long.parseLong(c[8])
                    ));
                } catch (NumberFormatException ignored) { }
            }
        } catch (IOException ignored) { }
        return out;
    }

    synchronized void append(Point pt) throws IOException {
        List<Point> list = load();
        list.add(pt);
        while (list.size() > MAX_POINTS) list.remove(0);
        File parent = historyFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(historyFile.getParentFile(), historyFile.getName() + ".tmp");
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
            bw.write("# ts\trunning\tcharging\tbatPct\ttempC\tpowerW\tmemPct\tload1m\tuptimeSec\n");
            for (Point p : list) {
                bw.write(p.timestampMs + "\t" + (p.linuxRunning ? "1" : "0") + "\t" + (p.charging ? "1" : "0") + "\t"
                        + p.batteryPct + "\t" + String.format(Locale.US, "%.1f", p.batteryTempC) + "\t"
                        + String.format(Locale.US, "%.2f", p.powerWatts) + "\t"
                        + String.format(Locale.US, "%.1f", p.guestMemPct) + "\t"
                        + String.format(Locale.US, "%.2f", p.load1m) + "\t" + p.uptimeSec + "\n");
            }
        }
        if (!tmp.renameTo(historyFile)) {
            historyFile.delete();
            if (!tmp.renameTo(historyFile)) throw new IOException("无法保存稳定性趋势数据");
        }
    }

    synchronized void clear() {
        if (historyFile.exists()) historyFile.delete();
    }

    static BucketStats computeBucket(List<Point> pts) {
        if (pts == null || pts.isEmpty()) return new BucketStats(0, -1, -1, -1, -1);
        double sumTemp = 0, maxTemp = -1;
        int tempCnt = 0;
        double sumPow = 0;
        int powCnt = 0;
        double maxMem = -1;
        for (Point p : pts) {
            if (p.batteryTempC > 0) {
                sumTemp += p.batteryTempC;
                tempCnt++;
                if (p.batteryTempC > maxTemp) maxTemp = p.batteryTempC;
            }
            if (p.powerWatts >= 0) {
                sumPow += p.powerWatts;
                powCnt++;
            }
            if (p.guestMemPct >= 0 && p.guestMemPct > maxMem) maxMem = p.guestMemPct;
        }
        return new BucketStats(
                pts.size(),
                tempCnt > 0 ? sumTemp / tempCnt : -1,
                maxTemp,
                powCnt > 0 ? sumPow / powCnt : -1,
                maxMem
        );
    }

    static Summary summarize(List<Point> all) {
        List<Point> batRun = new ArrayList<>();
        List<Point> chgRun = new ArrayList<>();
        List<Point> idle = new ArrayList<>();
        long maxUp = 0;
        if (all != null) {
            for (Point p : all) {
                if (p.uptimeSec > maxUp) maxUp = p.uptimeSec;
                if (!p.linuxRunning) idle.add(p);
                else if (p.charging) chgRun.add(p);
                else batRun.add(p);
            }
        }
        String tier;
        if (maxUp >= 8 * 3600) tier = "过夜长稳已记录 (≥8h)";
        else if (maxUp >= 2 * 3600) tier = "2 小时耐力已记录 (≥2h)";
        else if (maxUp >= 30 * 60) tier = "30 分钟息屏耐力已记录 (≥30m)";
        else if (maxUp > 0) tier = "短期运行采样 (" + formatDuration(maxUp) + ")";
        else tier = "尚未记录运行态";
        return new Summary(computeBucket(batRun), computeBucket(chgRun), computeBucket(idle), maxUp, tier);
    }

    static String formatDuration(long sec) {
        if (sec < 60) return sec + "s";
        long min = sec / 60;
        if (min < 60) return min + "m " + (sec % 60) + "s";
        long hr = min / 60;
        return hr + "h " + (min % 60) + "m";
    }

    static String formatBucketLine(String title, BucketStats b) {
        if (b.count == 0) return title + "：暂无样本";
        String temp = b.avgTempC > 0
                ? String.format(Locale.US, "均温 %.1f°C / 峰值 %.1f°C", b.avgTempC, b.maxTempC)
                : "温度未上报";
        String pow = b.avgPowerW >= 0
                ? String.format(Locale.US, " · 均功 %.2fW", b.avgPowerW)
                : "";
        String mem = b.maxMemPct >= 0
                ? String.format(Locale.US, " · 内存峰值 %.0f%%", b.maxMemPct)
                : "";
        return title + "（" + b.count + " 次）：" + temp + pow + mem;
    }
}
