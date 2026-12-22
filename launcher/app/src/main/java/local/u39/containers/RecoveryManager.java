package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * 1.5 Background Keep-Alive, Disk Health Pre-Check & Bounded Auto-Recovery Engine.
 * - Persists lifecycle/exit/unmount diagnostics in files/recovery_state.tsv.
 * - Detects stale running state (SERVICE_KILLED), data.img.partial, data.img.expand.tmp,
 *   data.img.undo, and unclean unmount (missing U39:CLEAN).
 * - Never auto-overwrites data.img; offline e2fsck -f -n is strictly read-only.
 * - Enforces bounded auto-recovery (max 2 retries per 10-minute window) to prevent boot loops.
 */
final class RecoveryManager {
    static final int MAX_AUTO_RETRIES = 2;
    static final long RETRY_WINDOW_MS = 10L * 60_000L;
    static final long RETRY_DELAY_MS = 15_000L;
    static final String STATE_FILE = "recovery_state.tsv";

    static final String REASON_NONE = "NONE";
    static final String REASON_USER_STOP = "USER_STOP";
    static final String REASON_PROCESS_CRASH = "PROCESS_CRASH";
    static final String REASON_SERVICE_KILLED = "SERVICE_KILLED";
    static final String REASON_LAUNCH_FAILED = "LAUNCH_FAILED";
    static final String REASON_BOOT_BLOCKED = "BOOT_AUTO_BLOCKED";

    static final class State {
        boolean running;
        boolean cleanUnmount = true;
        String lastEvent = "";
        String lastReason = REASON_NONE;
        int lastExitCode = 0;
        long lastStartMs = 0;
        long lastStopMs = 0;
        int retryCount = 0;
        long retryWindowStartMs = 0;
    }

    static final class DiskReport {
        final boolean diskExists;
        final long diskBytes;
        final boolean diskSizeValid;
        final boolean hasPartial;
        final boolean hasExpandTmp;
        final boolean hasUndo;
        final boolean uncleanShutdown;
        final boolean fsckAttempted;
        final boolean fsckClean;
        final String fsckSummary;
        final boolean safeForAutoStart;
        final String summary;

        DiskReport(boolean diskExists, long diskBytes, boolean diskSizeValid,
                   boolean hasPartial, boolean hasExpandTmp, boolean hasUndo,
                   boolean uncleanShutdown, boolean fsckAttempted, boolean fsckClean,
                   String fsckSummary, boolean safeForAutoStart, String summary) {
            this.diskExists = diskExists;
            this.diskBytes = diskBytes;
            this.diskSizeValid = diskSizeValid;
            this.hasPartial = hasPartial;
            this.hasExpandTmp = hasExpandTmp;
            this.hasUndo = hasUndo;
            this.uncleanShutdown = uncleanShutdown;
            this.fsckAttempted = fsckAttempted;
            this.fsckClean = fsckClean;
            this.fsckSummary = fsckSummary == null ? "" : fsckSummary;
            this.safeForAutoStart = safeForAutoStart;
            this.summary = summary == null ? "" : summary;
        }
    }

    static final class RecoveryDecision {
        final boolean shouldRetry;
        final long delayMs;
        final int nextRetryCount;
        final long nextWindowStartMs;
        final String reason;

        RecoveryDecision(boolean shouldRetry, long delayMs, int nextRetryCount,
                         long nextWindowStartMs, String reason) {
            this.shouldRetry = shouldRetry;
            this.delayMs = delayMs;
            this.nextRetryCount = nextRetryCount;
            this.nextWindowStartMs = nextWindowStartMs;
            this.reason = reason == null ? "" : reason;
        }
    }

    private final File home;
    private final File instanceDir;

    RecoveryManager(File home) {
        this(home, home);
    }

    RecoveryManager(File home, File instanceDir) {
        this.home = home;
        this.instanceDir = instanceDir != null ? instanceDir : home;
    }

    static RecoveryManager forActiveInstance(File home, int defaultCpus, int defaultMemMb) {
        InstanceContext ctx = InstanceContext.resolveActive(home, defaultCpus, defaultMemMb);
        return new RecoveryManager(home, ctx.instanceDir);
    }

    File stateFile() {
        return new File(instanceDir, STATE_FILE);
    }

    synchronized State loadState() {
        State s = new State();
        File f = stateFile();
        if (!f.isFile()) return s;
        try {
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                String k = line.substring(0, tab);
                String v = line.substring(tab + 1);
                switch (k) {
                    case "running": s.running = "true".equals(v); break;
                    case "clean_unmount": s.cleanUnmount = "true".equals(v); break;
                    case "last_event": s.lastEvent = v; break;
                    case "last_reason": s.lastReason = v; break;
                    case "last_exit_code": s.lastExitCode = parseInt(v, 0); break;
                    case "last_start_ms": s.lastStartMs = parseLong(v, 0L); break;
                    case "last_stop_ms": s.lastStopMs = parseLong(v, 0L); break;
                    case "retry_count": s.retryCount = parseInt(v, 0); break;
                    case "retry_window_start_ms": s.retryWindowStartMs = parseLong(v, 0L); break;
                    default: break;
                }
            }
        } catch (IOException ignored) { }
        return s;
    }

    synchronized void saveState(State s) {
        if (!home.isDirectory()) home.mkdirs();
        StringBuilder sb = new StringBuilder();
        sb.append("running\t").append(s.running).append('\n');
        sb.append("clean_unmount\t").append(s.cleanUnmount).append('\n');
        sb.append("last_event\t").append(sanitize(s.lastEvent)).append('\n');
        sb.append("last_reason\t").append(sanitize(s.lastReason)).append('\n');
        sb.append("last_exit_code\t").append(s.lastExitCode).append('\n');
        sb.append("last_start_ms\t").append(s.lastStartMs).append('\n');
        sb.append("last_stop_ms\t").append(s.lastStopMs).append('\n');
        sb.append("retry_count\t").append(s.retryCount).append('\n');
        sb.append("retry_window_start_ms\t").append(s.retryWindowStartMs).append('\n');
        File tmp = new File(home, STATE_FILE + ".tmp");
        try {
            Files.write(tmp.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), stateFile().toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                Files.move(tmp.toPath(), stateFile().toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            tmp.delete();
        }
    }

    synchronized State recordStart(long nowMs, boolean isAutoRetry) {
        State s = loadState();
        s.running = true;
        s.cleanUnmount = false;
        s.lastEvent = "STARTING";
        s.lastStartMs = nowMs;
        if (!isAutoRetry) {
            s.retryCount = 0;
            s.retryWindowStartMs = 0;
        }
        saveState(s);
        return s;
    }

    synchronized void recordLifecycleEvent(String event) {
        if (event == null || event.isEmpty()) return;
        State s = loadState();
        s.lastEvent = event;
        if ("U39:CLEAN".equals(event)) {
            s.cleanUnmount = true;
        } else if ("U39:ERROR-disk-busy".equals(event)) {
            s.cleanUnmount = false;
        }
        saveState(s);
    }

    synchronized State recordStop(String reason, int exitCode, boolean cleanUnmount, long nowMs) {
        State s = loadState();
        s.running = false;
        s.cleanUnmount = cleanUnmount;
        s.lastReason = reason == null || reason.isEmpty() ? REASON_USER_STOP : reason;
        s.lastExitCode = exitCode;
        s.lastStopMs = nowMs;
        if (REASON_USER_STOP.equals(s.lastReason)) {
            s.retryCount = 0;
            s.retryWindowStartMs = 0;
        }
        saveState(s);
        return s;
    }

    synchronized void recordAutoRetryScheduled(int nextRetryCount, long nextWindowStartMs) {
        State s = loadState();
        s.retryCount = nextRetryCount;
        s.retryWindowStartMs = nextWindowStartMs;
        saveState(s);
    }

    synchronized void recordBootBlocked(String detail, long nowMs) {
        State s = loadState();
        s.running = false;
        s.lastReason = REASON_BOOT_BLOCKED;
        s.lastEvent = sanitize(detail);
        s.lastStopMs = nowMs;
        saveState(s);
    }

    synchronized boolean reconcileStaleRunning(boolean serviceAlive, long nowMs) {
        State s = loadState();
        if (s.running && !serviceAlive) {
            s.running = false;
            s.cleanUnmount = false;
            s.lastReason = REASON_SERVICE_KILLED;
            s.lastStopMs = nowMs;
            saveState(s);
            return true;
        }
        return false;
    }

    DiskReport inspectDisk(File libsDir, boolean linuxRunning, boolean runOfflineFsck) {
        return inspectDisk(libsDir, linuxRunning, runOfflineFsck, DiskExpander.SYSTEM_RUNNER, null);
    }

    DiskReport inspectDisk(File libsDir, boolean linuxRunning, boolean runOfflineFsck,
                           DiskExpander.ToolRunner runner, String e2fsckOverride) {
        State s = loadState();
        File disk = new File(instanceDir, "data.img");
        boolean diskExists = disk.isFile();
        long diskBytes = diskExists ? disk.length() : 0L;
        boolean diskSizeValid = diskExists && GuestFiles.isValidDiskSize(diskBytes);
        boolean hasPartial = new File(instanceDir, "data.img.partial").exists();
        boolean hasExpandTmp = new File(instanceDir, "data.img.expand.tmp").exists();
        boolean hasUndo = new File(instanceDir, "data.img.undo").isFile();
        boolean unclean = !s.cleanUnmount && (s.lastStartMs > 0 || REASON_SERVICE_KILLED.equals(s.lastReason)
                || REASON_PROCESS_CRASH.equals(s.lastReason));

        boolean fsckAttempted = false;
        boolean fsckClean = true;
        String fsckSummary = linuxRunning ? "Linux 运行中，跳过离线只读检查" : "未执行离线只读检查";

        if (!linuxRunning && runOfflineFsck && diskSizeValid) {
            DiskExpander.Capability cap = DiskExpander.probeCapability(libsDir, runner, e2fsckOverride, e2fsckOverride);
            String e2fsck = e2fsckOverride != null ? e2fsckOverride : cap.e2fsckPath;
            if (e2fsck != null && !e2fsck.isEmpty()) {
                fsckAttempted = true;
                try {
                    DiskExpander.CmdOutput out = runner.run(
                            Arrays.asList(e2fsck, "-f", "-n", disk.getAbsolutePath()), instanceDir, 120);
                    if (out.exitCode == 0 && !out.output.contains("CANNOT LINK")) {
                        fsckClean = true;
                        fsckSummary = "只读检查通过 (e2fsck -f -n exit=0)";
                    } else {
                        fsckClean = false;
                        fsckSummary = "发现文件系统异常 (exit=" + out.exitCode + "): " + brief(out.output);
                    }
                } catch (IOException e) {
                    fsckClean = false;
                    fsckSummary = "只读检查执行失败: " + e.getMessage();
                }
            } else {
                fsckSummary = "离线 e2fsck 工具不可用，仅完成文件结构检查";
            }
        }

        List<String> issues = new ArrayList<>();
        if (!diskExists) issues.add("缺少 data.img");
        else if (!diskSizeValid) issues.add("data.img 容量异常 (" + GuestFiles.formatDiskSize(diskBytes) + ")");
        if (hasPartial) issues.add("存在残留 data.img.partial");
        if (hasExpandTmp) issues.add("存在未清理的 data.img.expand.tmp");
        if (unclean) issues.add("上次运行未收到 U39:CLEAN 洁净卸载信号");
        if (fsckAttempted && !fsckClean) issues.add("ext4 只读检查未通过");

        boolean safe = diskExists && diskSizeValid && !hasPartial && !hasExpandTmp
                && !unclean && (!fsckAttempted || fsckClean);

        StringBuilder sb = new StringBuilder();
        sb.append("数据盘：").append(diskExists ? GuestFiles.formatDiskSize(diskBytes) : "不存在");
        if (hasUndo) sb.append("（保留有 data.img.undo 撤销副本）");
        sb.append("\n离线检查：").append(fsckSummary);
        if (issues.isEmpty()) {
            sb.append("\n结论：状态正常，可安全启动");
        } else {
            sb.append("\n告警：").append(String.join("；", issues));
        }
        return new DiskReport(diskExists, diskBytes, diskSizeValid, hasPartial, hasExpandTmp,
                hasUndo, unclean, fsckAttempted, fsckClean, fsckSummary, safe, sb.toString());
    }

    String repairDiskOffline(File libsDir, DiskExpander.ToolRunner runner, String e2fsckOverride) throws IOException {
        File disk = new File(instanceDir, "data.img");
        if (!disk.isFile() || !GuestFiles.isValidDiskSize(disk.length())) {
            throw new IOException("数据盘不存在或大小异常，拒绝自动修复");
        }
        DiskExpander.Capability cap = DiskExpander.probeCapability(libsDir, runner, e2fsckOverride, e2fsckOverride);
        String e2fsck = e2fsckOverride != null ? e2fsckOverride : cap.e2fsckPath;
        if (e2fsck == null || e2fsck.isEmpty()) {
            throw new IOException("离线 e2fsck 工具不可用");
        }
        DiskExpander.CmdOutput fix = runner.run(Arrays.asList(e2fsck, "-f", "-p", disk.getAbsolutePath()), instanceDir, 180);
        if ((fix.exitCode != 0 && fix.exitCode != 1) || fix.output.contains("CANNOT LINK")) {
            throw new IOException("e2fsck -f -p 修复失败 (exit=" + fix.exitCode + "): " + brief(fix.output));
        }
        DiskExpander.CmdOutput verify = runner.run(Arrays.asList(e2fsck, "-f", "-n", disk.getAbsolutePath()), instanceDir, 180);
        if (verify.exitCode != 0 || verify.output.contains("CANNOT LINK")) {
            throw new IOException("修复后只读复核未通过 (exit=" + verify.exitCode + "): " + brief(verify.output));
        }
        State s = loadState();
        s.cleanUnmount = true;
        s.lastEvent = "OFFLINE_FSCK_REPAIRED";
        saveState(s);
        return "离线修复与只读复核均已通过 (fix=" + fix.exitCode + ", verify=0)";
    }

    static RecoveryDecision evaluateAutoRecovery(State state, DiskReport diskReport,
                                                 boolean autoRecoverEnabled, long nowMs) {
        if (!autoRecoverEnabled) {
            return new RecoveryDecision(false, 0, state.retryCount, state.retryWindowStartMs, "未开启异常自动恢复");
        }
        if (REASON_USER_STOP.equals(state.lastReason)) {
            return new RecoveryDecision(false, 0, 0, 0, "用户主动停机，不触发自动恢复");
        }
        if (diskReport != null && (!diskReport.diskExists || !diskReport.diskSizeValid
                || diskReport.hasPartial || diskReport.hasExpandTmp)) {
            return new RecoveryDecision(false, 0, state.retryCount, state.retryWindowStartMs,
                    "数据盘存在残留或容量异常，已阻止自动恢复（请先手动检查）");
        }
        int curCount = state.retryCount;
        long winStart = state.retryWindowStartMs;
        if (winStart <= 0 || (nowMs - winStart) > RETRY_WINDOW_MS) {
            curCount = 0;
            winStart = nowMs;
        }
        if (curCount >= MAX_AUTO_RETRIES) {
            return new RecoveryDecision(false, 0, curCount, winStart,
                    "10 分钟内已达最大自动恢复次数（" + MAX_AUTO_RETRIES + " 次），已停止重试以防耗电");
        }
        return new RecoveryDecision(true, RETRY_DELAY_MS, curCount + 1, winStart,
                "将在 " + (RETRY_DELAY_MS / 1000) + " 秒后执行第 " + (curCount + 1) + "/" + MAX_AUTO_RETRIES + " 次自动恢复");
    }

    static String reasonLabel(String reason) {
        if (reason == null || reason.isEmpty() || REASON_NONE.equals(reason)) return "无记录";
        switch (reason) {
            case REASON_USER_STOP: return "用户正常关机";
            case REASON_PROCESS_CRASH: return "虚拟机或路由进程异常退出";
            case REASON_SERVICE_KILLED: return "后台服务被系统回收或强制终止";
            case REASON_LAUNCH_FAILED: return "启动流程失败";
            case REASON_BOOT_BLOCKED: return "开机自启因数据盘检查未通过已阻止";
            default: return reason;
        }
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    private static String brief(String s) {
        String flat = sanitize(s).replaceAll("\\s+", " ");
        return flat.length() > 220 ? flat.substring(0, 220) + "..." : flat;
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }
}
