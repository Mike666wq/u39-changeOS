package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * v6.3 Unattended Reliability, 4GB RAM Coexistence Policy, PTY Heartbeat Tracker,
 * and Isolated Encrypted Backup/Restore Verification (pure Java, zero Android deps).
 */
final class UnattendedWatchdog {
    static final int MAX_CONSECUTIVE_MISSES = 3;
    static final long HEARTBEAT_INTERVAL_MS = 60_000L;

    enum PressureLevel {
        HEALTHY("健康"),
        TIGHT("偏紧"),
        CRITICAL("告急");
        final String label;
        PressureLevel(String label) { this.label = label; }
    }

    static final class PressureReport {
        final PressureLevel level;
        final long hostAvailMb;
        final int guestMemPct;
        final double batteryTempC;
        final String summary;
        final String recommendation;

        PressureReport(PressureLevel level, long hostAvailMb, int guestMemPct, double batteryTempC,
                       String summary, String recommendation) {
            this.level = level;
            this.hostAvailMb = hostAvailMb;
            this.guestMemPct = guestMemPct;
            this.batteryTempC = batteryTempC;
            this.summary = summary;
            this.recommendation = recommendation;
        }
    }

    /** Evaluates 4GB tablet host RAM + UML guest memory + battery thermal pressure. */
    static PressureReport evaluateMemoryPressure(long hostAvailMb, int guestMemPct, double batteryTempC) {
        return evaluateMemoryPressure(hostAvailMb, guestMemPct, batteryTempC, DeviceProfile.defaultU39());
    }

    /** v6.7 Profile-aware host/guest/thermal pressure evaluation (decoupled from hardcoded U39 thresholds). */
    static PressureReport evaluateMemoryPressure(long hostAvailMb, int guestMemPct, double batteryTempC, DeviceProfile profile) {
        DeviceProfile dp = profile == null ? DeviceProfile.defaultU39() : profile;
        boolean critRam = hostAvailMb >= 0 && hostAvailMb < dp.criticalHostAvailMb;
        boolean tightRam = hostAvailMb >= 0 && hostAvailMb < dp.tightHostAvailMb;
        boolean critGuest = guestMemPct >= 95;
        boolean tightGuest = guestMemPct >= 85;
        boolean critTemp = batteryTempC >= 48.0;
        boolean tightTemp = batteryTempC >= 43.0;

        String metrics = String.format(Locale.US, "宿主可用 %d MiB · UML 内存 %d%% · 电池 %.1f°C",
                Math.max(0L, hostAvailMb), Math.max(0, guestMemPct), batteryTempC);

        if (critRam || critGuest || critTemp) {
            StringBuilder rec = new StringBuilder();
            if (critRam) rec.append("宿主内存告急，建议切换「轻量级 512 MiB」并停止非必要应用或 Debian Chroot；");
            if (critGuest) rec.append("UML 客体内存接近上限，建议停止闲置容器；");
            if (critTemp) rec.append("机身温度过高，建议降低负载并暂停高占用任务。");
            return new PressureReport(PressureLevel.CRITICAL, hostAvailMb, guestMemPct, batteryTempC,
                    "资源告急（" + metrics + "）", rec.toString());
        }
        if (tightRam || tightGuest || tightTemp) {
            StringBuilder rec = new StringBuilder();
            if (tightRam) rec.append("4GB 宿主余量偏紧，建议优先使用 512–768 MiB 配置；");
            if (tightGuest) rec.append("UML 内存占用偏高，可检查容器内存水位；");
            if (tightTemp) rec.append("机身温升偏高，建议保持通风或切换节能模式。");
            return new PressureReport(PressureLevel.TIGHT, hostAvailMb, guestMemPct, batteryTempC,
                    "资源偏紧（" + metrics + "）", rec.toString());
        }
        return new PressureReport(PressureLevel.HEALTHY, hostAvailMb, guestMemPct, batteryTempC,
                "运行健康（" + metrics + "）", "当前 4GB 内存与温控水位健康，适合长期常驻。");
    }

    /** Tracks consecutive PTY control channel heartbeat misses with bounded alerting. */
    static final class HeartbeatTracker {
        private int consecutiveMisses = 0;
        private boolean alertFired = false;
        private long lastOkMs = 0L;

        synchronized void recordSuccess(long nowMs) {
            consecutiveMisses = 0;
            alertFired = false;
            lastOkMs = nowMs;
        }

        /**
         * Records a failed heartbeat probe. Returns true exactly once when consecutive misses
         * reach MAX_CONSECUTIVE_MISSES and the service is not stopping / user-stopped.
         */
        synchronized boolean recordMiss(boolean stopping, RecoveryManager.DesiredState desiredState) {
            if (stopping || desiredState == RecoveryManager.DesiredState.USER_STOPPED) {
                consecutiveMisses = 0;
                return false;
            }
            consecutiveMisses++;
            if (consecutiveMisses >= MAX_CONSECUTIVE_MISSES && !alertFired) {
                alertFired = true;
                return true;
            }
            return false;
        }

        synchronized int consecutiveMisses() { return consecutiveMisses; }
        synchronized boolean isAlertFired() { return alertFired; }
        synchronized long lastOkMs() { return lastOkMs; }

        synchronized void reset() {
            consecutiveMisses = 0;
            alertFired = false;
            lastOkMs = 0L;
        }
    }

    static final class BackupDrillResult {
        final boolean passed;
        final String sha256;
        final String detail;

        BackupDrillResult(boolean passed, String sha256, String detail) {
            this.passed = passed;
            this.sha256 = sha256 == null ? "" : sha256;
            this.detail = detail == null ? "" : detail;
        }
    }

    /**
     * Runs an isolated streaming AES-256-GCM (.u39enc v2) encrypt -> decrypt -> SHA-256 ->
     * wrong-passphrase rejection -> tamper rejection drill in workDir without touching live data.
     */
    static BackupDrillResult verifyEncryptedBackupRoundTrip(File workDir, int payloadBytes) {
        if (workDir == null) return new BackupDrillResult(false, "", "workDir is null");
        File drillDir = new File(workDir, "v63_backup_drill_" + System.nanoTime());
        if (!drillDir.mkdirs()) return new BackupDrillResult(false, "", "cannot create isolated drill dir");
        try {
            int size = Math.max(1024, Math.min(2 * 1024 * 1024, payloadBytes));
            byte[] plain = new byte[size];
            for (int i = 0; i < size; i++) plain[i] = (byte) ((i * 31 + 17) & 0xFF);
            File src = new File(drillDir, "sample.zip");
            File enc = new File(drillDir, "sample.u39enc");
            File dec = new File(drillDir, "restored.zip");
            try (FileOutputStream fos = new FileOutputStream(src)) { fos.write(plain); }
            String origSha = sha256Hex(src);

            char[] pass = "U39-v63-Drill-Pass#2026".toCharArray();
            BackupEncryption.encryptFile(src, enc, pass);
            if (!BackupEncryption.isEncryptedFile(enc)) {
                return new BackupDrillResult(false, origSha, "encrypted header magic check failed");
            }
            BackupEncryption.decryptFile(enc, dec, pass);
            String decSha = sha256Hex(dec);
            if (!origSha.equals(decSha)) {
                return new BackupDrillResult(false, origSha, "restored SHA-256 mismatch");
            }

            // Wrong passphrase must fail
            boolean wrongBlocked = false;
            try {
                BackupEncryption.decryptFile(enc, new File(drillDir, "bad_pass.zip"), "wrong-pass".toCharArray());
            } catch (Exception expected) {
                wrongBlocked = true;
            }
            if (!wrongBlocked) return new BackupDrillResult(false, origSha, "wrong passphrase was not rejected");

            // Single-byte tamper must fail GCM tag
            byte[] tampered;
            try (FileInputStream fis = new FileInputStream(enc)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = fis.read(buf)) > 0) baos.write(buf, 0, n);
                tampered = baos.toByteArray();
            }
            tampered[tampered.length - 5] ^= 0x5A;
            File tamFile = new File(drillDir, "tampered.u39enc");
            try (FileOutputStream fos = new FileOutputStream(tamFile)) { fos.write(tampered); }
            boolean tamperBlocked = false;
            try {
                BackupEncryption.decryptFile(tamFile, new File(drillDir, "bad_tamper.zip"), pass);
            } catch (Exception expected) {
                tamperBlocked = true;
            }
            if (!tamperBlocked) return new BackupDrillResult(false, origSha, "tampered ciphertext was not rejected");

            return new BackupDrillResult(true, origSha,
                    "隔离加密备份/还原演练通过 (" + size + " B, SHA-256 一致, 错误口令与篡改均拦截)");
        } catch (Exception e) {
            return new BackupDrillResult(false, "", "drill exception: " + e.getMessage());
        } finally {
            deleteRecursive(drillDir);
        }
    }

    private static String sha256Hex(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[8192];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursive(c);
        f.delete();
    }
}
