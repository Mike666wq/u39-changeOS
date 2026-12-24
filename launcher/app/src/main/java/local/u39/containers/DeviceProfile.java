package local.u39.containers;

/**
 * v6.7 Hardware-decoupled device profile preparing for generic ARM64 Android support (v7.0).
 * Centralizes brand labels, RAM pressure thresholds, control script paths, and workspace roots
 * (pure Java, zero Android dependencies).
 */
final class DeviceProfile {
    final String id;
    final String appTitle;
    final String deviceLabel;
    final int recommendedUmlMemMb;
    final long criticalHostAvailMb;
    final long tightHostAvailMb;
    final String hostCtlPath;
    final String workspaceRoot;

    DeviceProfile(String id, String appTitle, String deviceLabel,
                  int recommendedUmlMemMb, long criticalHostAvailMb, long tightHostAvailMb,
                  String hostCtlPath, String workspaceRoot) {
        this.id = id;
        this.appTitle = appTitle;
        this.deviceLabel = deviceLabel;
        this.recommendedUmlMemMb = recommendedUmlMemMb;
        this.criticalHostAvailMb = criticalHostAvailMb;
        this.tightHostAvailMb = tightHostAvailMb;
        this.hostCtlPath = hostCtlPath;
        this.workspaceRoot = workspaceRoot;
    }

    /** Current verified hardware baseline: 优学派 U39 / P738 (4GB RAM, 128GB UFS). */
    static DeviceProfile defaultU39() {
        return new DeviceProfile(
                "u39-p738",
                "U39 Linux",
                "优学派 U39 (P738 / 4GB RAM)",
                512,
                384L,
                768L,
                "/data/local/u39ctl",
                "/persist/workspaces"
        );
    }

    /** Generic ARM64 Android tablet/phone baseline for open-source forks & multi-device builds. */
    static DeviceProfile genericArm64(long totalRamMb) {
        long safeTotal = Math.max(2048L, totalRamMb);
        int umlMem = safeTotal >= 8192L ? 1024 : (safeTotal >= 6144L ? 768 : 512);
        long critAvail = safeTotal >= 8192L ? 512L : 384L;
        long tightAvail = safeTotal >= 8192L ? 1024L : 768L;
        return new DeviceProfile(
                "generic-arm64",
                "Pocket Linux",
                "Generic ARM64 Android (" + (safeTotal / 1024L) + "GB RAM)",
                umlMem,
                critAvail,
                tightAvail,
                "/data/local/pocketctl",
                "/persist/workspaces"
        );
    }

    /** Evaluates whether the host available RAM is healthy, tight, or critical under this profile. */
    String classifyHostRam(long hostAvailMb) {
        if (hostAvailMb >= 0 && hostAvailMb < criticalHostAvailMb) return "CRITICAL";
        if (hostAvailMb >= 0 && hostAvailMb < tightHostAvailMb) return "TIGHT";
        return "HEALTHY";
    }
}
