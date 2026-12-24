package local.u39.containers;

/**
 * v5.8 Unattended Server Operating Modes, Resource Profiles & Boot/Recovery Gate Policy.
 * Pure Java (zero Android dependencies) for strict unit-testability.
 * Preserves existing manual defaults so upgrading never silently alters device behavior.
 */
final class ServerPolicy {

    enum ServerMode {
        MANUAL("manual", "手动模式", "手动启停，不持有 WakeLock，不自动拉起，优先零额外耗电"),
        ALWAYS_ON("always_on", "常驻模式", "保持后台常驻（WakeLock + 异常有界恢复 + 开机恢复）"),
        POWER_SAVE("power_save", "节能模式", "降低监控采样至 10s，不持有 WakeLock，保守退避恢复"),
        CUSTOM("custom", "自定义模式", "分别自定义开机策略、后台保活、低电量保护与恢复开关");

        final String id;
        final String label;
        final String summary;

        ServerMode(String id, String label, String summary) {
            this.id = id;
            this.label = label;
            this.summary = summary;
        }

        static ServerMode fromId(String id) {
            if (id != null) {
                for (ServerMode m : values()) {
                    if (m.id.equals(id)) return m;
                }
            }
            return MANUAL;
        }
    }

    enum ResourceProfile {
        LIGHT("light", "轻量级", 1, 512, "1 核 / 512 MiB · 优先保障 4GB 平板 Android 流畅度"),
        BALANCED("balanced", "均衡", 2, 768, "2 核 / 768 MiB · 推荐：兼顾日常服务与宿主余量"),
        PERFORMANCE("performance", "高性能", 4, 1024, "4 核 / 1024 MiB · 多容器编排，注意宿主内存压力"),
        CUSTOM("custom", "自定义", 2, 512, "手动指定 vCPU 与内存上限");

        final String id;
        final String label;
        final int cpus;
        final int memMb;
        final String summary;

        ResourceProfile(String id, String label, int cpus, int memMb, String summary) {
            this.id = id;
            this.label = label;
            this.cpus = cpus;
            this.memMb = memMb;
            this.summary = summary;
        }

        static ResourceProfile match(int cpus, int memMb) {
            for (ResourceProfile p : values()) {
                if (p != CUSTOM && p.cpus == cpus && p.memMb == memMb) return p;
            }
            return CUSTOM;
        }
    }

    static final class StartupPolicy {
        final ServerMode mode;
        final boolean bootAutoStart;
        final boolean unlockResume;
        final int bootDelaySec;
        final boolean waitForNetwork;
        final int minBatteryPct;
        final boolean autoRecoverEnabled;
        final boolean autoRecoverPaused;
        final boolean wakeLockEnabled;
        final int pollIntervalSec;

        StartupPolicy(ServerMode mode, boolean bootAutoStart, boolean unlockResume,
                      int bootDelaySec, boolean waitForNetwork, int minBatteryPct,
                      boolean autoRecoverEnabled, boolean autoRecoverPaused,
                      boolean wakeLockEnabled, int pollIntervalSec) {
            this.mode = mode == null ? ServerMode.MANUAL : mode;
            this.bootAutoStart = bootAutoStart;
            this.unlockResume = unlockResume;
            this.bootDelaySec = Math.max(0, Math.min(120, bootDelaySec));
            this.waitForNetwork = waitForNetwork;
            this.minBatteryPct = Math.max(0, Math.min(50, minBatteryPct));
            this.autoRecoverEnabled = autoRecoverEnabled;
            this.autoRecoverPaused = autoRecoverPaused;
            this.wakeLockEnabled = wakeLockEnabled;
            this.pollIntervalSec = (pollIntervalSec == 3 || pollIntervalSec == 5 || pollIntervalSec == 10)
                    ? pollIntervalSec : 5;
        }

        static StartupPolicy presetForMode(ServerMode mode) {
            if (mode == ServerMode.ALWAYS_ON) {
                return new StartupPolicy(mode, true, true, 15, false, 15, true, false, true, 5);
            }
            if (mode == ServerMode.POWER_SAVE) {
                return new StartupPolicy(mode, false, false, 30, false, 20, true, false, false, 10);
            }
            return new StartupPolicy(mode == null ? ServerMode.MANUAL : mode,
                    false, false, 0, false, 20, false, false, false, 5);
        }
    }

    static final class BootGateDecision {
        final boolean allow;
        final int delaySec;
        final String reason;

        BootGateDecision(boolean allow, int delaySec, String reason) {
            this.allow = allow;
            this.delaySec = delaySec;
            this.reason = reason == null ? "" : reason;
        }
    }

    /**
     * Evaluates whether an unattended boot/unlock auto-start is allowed.
     * Strictly blocks on disabled switch, user-requested stop, low battery (unplugged),
     * missing required network, or unsafe disk report.
     */
    static BootGateDecision evaluateBootGate(StartupPolicy policy,
                                             boolean isUnlockTrigger,
                                             String lastStopReason,
                                             int batteryPct,
                                             boolean charging,
                                             boolean networkAvailable,
                                             boolean diskSafeForAutoStart,
                                             String diskSummary) {
        RecoveryManager.DesiredState inferred = RecoveryManager.REASON_USER_STOP.equals(lastStopReason)
                ? RecoveryManager.DesiredState.USER_STOPPED : RecoveryManager.DesiredState.WANT_RUNNING;
        return evaluateBootGate(policy, isUnlockTrigger, inferred, lastStopReason,
                batteryPct, charging, networkAvailable, diskSafeForAutoStart, diskSummary);
    }

    static BootGateDecision evaluateBootGate(StartupPolicy policy,
                                             boolean isUnlockTrigger,
                                             RecoveryManager.DesiredState desiredState,
                                             String lastStopReason,
                                             int batteryPct,
                                             boolean charging,
                                             boolean networkAvailable,
                                             boolean diskSafeForAutoStart,
                                             String diskSummary) {
        if (policy == null) return new BootGateDecision(false, 0, "未配置启动策略");
        boolean triggerEnabled = isUnlockTrigger ? (policy.bootAutoStart || policy.unlockResume) : policy.bootAutoStart;
        if (!triggerEnabled) return new BootGateDecision(false, 0, "未开启开机/解锁自动恢复");
        if (desiredState == RecoveryManager.DesiredState.USER_STOPPED || RecoveryManager.REASON_USER_STOP.equals(lastStopReason)) {
            return new BootGateDecision(false, 0, "上次为用户主动停机，尊重停机意图，不自动拉起");
        }
        if (desiredState == RecoveryManager.DesiredState.AUTO_RECOVER_PAUSED || policy.autoRecoverPaused) {
            return new BootGateDecision(false, 0, "用户已暂停自动恢复，不自动拉起");
        }
        if (!charging && policy.minBatteryPct > 0 && batteryPct >= 0 && batteryPct < policy.minBatteryPct) {
            return new BootGateDecision(false, 0,
                    "当前电量 " + batteryPct + "% 低于低电量保护阈值（" + policy.minBatteryPct + "%，未充电），已阻止自启");
        }
        if (policy.waitForNetwork && !networkAvailable) {
            return new BootGateDecision(false, 0, "已启用「等待网络可用」，当前无网络连接，暂缓自启");
        }
        if (!diskSafeForAutoStart) {
            return new BootGateDecision(false, 0,
                    "数据盘预检未通过，已阻止自启：" + (diskSummary == null ? "" : diskSummary));
        }
        return new BootGateDecision(true, policy.bootDelaySec, "所有前置门控检查通过，允许启动");
    }

    /**
     * Exponential backoff for bounded auto-recovery: 15s -> 30s -> 60s (capped at 120s).
     */
    static long computeExponentialBackoffMs(int nextRetryIndex) {
        int exp = Math.max(0, Math.min(3, nextRetryIndex - 1));
        long ms = RecoveryManager.RETRY_DELAY_MS << exp;
        return Math.min(120_000L, ms);
    }

    static String formatUptimeBrief(long elapsedMs) {
        if (elapsedMs < 0) return "0m";
        long sec = elapsedMs / 1000L;
        long d = sec / 86400L;
        long h = (sec % 86400L) / 3600L;
        long m = (sec % 3600L) / 60L;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        return m + "m";
    }
}
