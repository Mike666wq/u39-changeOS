package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * v9.1.0 Regression Tests for Rich Cluster Switcher, Scoped Auto-Refresh Policy & ServerBox Metrics:
 * - ClusterStateStore.PollPolicy & isEligibleForAutoPoll (ACTIVE_ONLY, LAN_ONLY, ALL, per-node autoPoll=false)
 * - NodeExtrasStore 7th TSV column autoPoll persistence, backward-compatible 6-col load, setAutoPoll()
 * - ClusterNodeState v9.1 metrics: CPUFREQ_KHZ/MHZ & formatCpuFreq, TASKS, FDS, INODE, TCP,
 *   NETSPD (linkSpeedMbps), SWAPDEV, NVIDIA & DRM GPU, and StatusHistory TCP_ESTAB / GPU_UTIL series.
 */
final class V91MetricsAndSwitcherRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        // 1. PollPolicy eligibility matrix
        check("ACTIVE_ONLY polls ONLY active node",
                ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ACTIVE_ONLY,
                        "n_mint", "n_mint", ClusterStateStore.NetworkScope.LAN, true)
                        && !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ACTIVE_ONLY,
                        "n_pub", "n_mint", ClusterStateStore.NetworkScope.PUBLIC, true));
        check("LAN_ONLY skips PUBLIC node even if active",
                ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.LAN_ONLY,
                        "n_mint", "n_pub", ClusterStateStore.NetworkScope.LAN, true)
                        && !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.LAN_ONLY,
                        "n_pub", "n_pub", ClusterStateStore.NetworkScope.PUBLIC, true));
        check("ALL polls both LAN and PUBLIC",
                ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ALL,
                        "n_pub", "n_mint", ClusterStateStore.NetworkScope.PUBLIC, true));
        check("per-node autoPoll=false overrides ALL and ACTIVE_ONLY",
                !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ALL,
                        "n_pub", "n_pub", ClusterStateStore.NetworkScope.PUBLIC, false)
                        && !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ACTIVE_ONLY,
                        "n_pub", "n_pub", ClusterStateStore.NetworkScope.PUBLIC, false));
        check("PollPolicy cycles ACTIVE_ONLY -> LAN_ONLY -> ALL -> ACTIVE_ONLY",
                ClusterStateStore.PollPolicy.ACTIVE_ONLY.next() == ClusterStateStore.PollPolicy.LAN_ONLY
                        && ClusterStateStore.PollPolicy.LAN_ONLY.next() == ClusterStateStore.PollPolicy.ALL
                        && ClusterStateStore.PollPolicy.ALL.next() == ClusterStateStore.PollPolicy.ACTIVE_ONLY);

        // 2. NodeExtrasStore 7th column autoPoll & backward compatibility
        File tmp = Files.createTempDirectory("u39-v91-").toFile();
        try {
            File tsv = new File(tmp, NodeExtrasStore.FILE_NAME);
            String legacy6 = "# nodeId\twolMac\twolBroadcastIp\tjumpNodeId\talterHost\talterPort\n"
                    + "n_old\t\t\t\t192.168.31.10\t22\n";
            Files.write(tsv.toPath(), legacy6.getBytes(StandardCharsets.UTF_8));
            NodeExtrasStore es = new NodeExtrasStore(tmp);
            NodeExtrasStore.NodeExtras oldEx = es.get("n_old");
            check("legacy 6-col TSV defaults autoPoll=true", oldEx.autoPoll && "192.168.31.10".equals(oldEx.alterHost));

            es.setAutoPoll("n_pub", false);
            NodeExtrasStore reloaded = new NodeExtrasStore(tmp);
            check("autoPoll=false persists even when all other fields empty", !reloaded.get("n_pub").autoPoll);
            reloaded.setAutoPoll("n_pub", true);
            check("setAutoPoll(true) re-enables and clears empty record", reloaded.get("n_pub").autoPoll);
        } finally {
            File[] fs = tmp.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            tmp.delete();
        }

        // 3. v9.1 rich telemetry parsing (NVIDIA GPU, freq KHz, tasks, FDs, inode, TCP, link speed, swap areas)
        String script = ClusterNodeState.buildRawRichTelemetryScript(false);
        check("v9.1 script collects freq/tasks/fds/inode/tcp/netspd/swapdev/gpu",
                script.contains("U39_RT_CPUFREQ_") && script.contains("U39_RT_TASKS=")
                        && script.contains("U39_RT_FDS=") && script.contains("U39_RT_INODE=")
                        && script.contains("U39_RT_TCP=") && script.contains("U39_RT_NETSPD|")
                        && script.contains("U39_RT_SWAPDEV|") && script.contains("U39_RT_GPU="));

        String nvSample = "U39_RT_OK=1\n"
                + "U39_RT_HOST=gpu-box\n"
                + "U39_RT_CPUFREQ_KHZ=3450000\n"
                + "U39_RT_TASKS=3/412\n"
                + "U39_RT_FDS=4096|9223372036854775807\n"
                + "U39_RT_INODE=17%\n"
                + "U39_RT_TCP=42|9|15|3\n"
                + "U39_RT_NETIF0|enp3s0|5000000|2000000\n"
                + "U39_RT_NETSPD|enp3s0|2500\n"
                + "U39_RT_SWAPDEV|/swapfile|file|4194304|524288\n"
                + "U39_RT_GPU=NVIDIA GeForce RTX 4090|63|8192|24564|58|215.4\n";
        ClusterNodeState.RichTelemetry t = ClusterNodeState.parseRichTelemetry(nvSample, null, 10_000L);
        check("CPU freq KHz -> 3.45 GHz", t.cpuFreqMhz == 3450 && "3.45 GHz".equals(t.formatCpuFreq()));
        check("tasks 3/412", t.tasksRunning == 3 && t.tasksTotal == 412);
        check("fds 4096/max", t.fdOpen == 4096L && t.fdMax == Long.MAX_VALUE);
        check("root inode 17%", t.rootInodePct == 17);
        check("TCP 42/9/15/3", t.hasTcpStats && t.tcpEstab == 42 && t.tcpListen == 9 && t.tcpTimeWait == 15 && t.tcpOther == 3);
        check("NIC linkSpeedMbps == 2500", t.netIfaces.size() == 1 && t.netIfaces.get(0).linkSpeedMbps == 2500);
        check("swap area parsed", t.swapAreas.size() == 1
                && "/swapfile".equals(t.swapAreas.get(0).path)
                && t.swapAreas.get(0).totalMb == 4096 && t.swapAreas.get(0).usedMb == 512);
        check("NVIDIA GPU parsed", t.hasGpu() && t.gpu.name.contains("4090")
                && t.gpu.utilPct == 63 && t.gpu.memUsedMb == 8192 && t.gpu.memTotalMb == 24564
                && Math.abs(t.gpu.tempC - 58.0) < 0.01 && Math.abs(t.gpu.powerW - 215.4) < 0.01);

        // 4. StatusHistory records TCP_ESTAB & GPU_UTIL
        ClusterStateStore store = new ClusterStateStore();
        store.recordTelemetry("gpu-box", t);
        ClusterStateStore.StatusHistory h = store.history("gpu-box");
        check("StatusHistory records TCP_ESTAB & GPU_UTIL",
                Math.abs(h.latest(ClusterStateStore.StatusHistory.Series.TCP_ESTAB) - 42.0) < 0.01
                        && Math.abs(h.latest(ClusterStateStore.StatusHistory.Series.GPU_UTIL) - 63.0) < 0.01);

        // 5. Fallback MHz & DRM GPU (zero VRAM/temp)
        String mhzSample = "U39_RT_OK=1\n"
                + "U39_RT_CPUFREQ_MHZ=850.2\n"
                + "U39_RT_GPU=card0|28|0|0|0|0\n";
        ClusterNodeState.RichTelemetry t2 = ClusterNodeState.parseRichTelemetry(mhzSample, null, 20_000L);
        check("CPU freq MHz -> 850 MHz", t2.cpuFreqMhz == 850 && "850 MHz".equals(t2.formatCpuFreq()));
        check("DRM GPU parsed", t2.hasGpu() && "card0".equals(t2.gpu.name) && t2.gpu.utilPct == 28 && t2.gpu.memTotalMb == 0);

        System.out.println("PASS: V91MetricsAndSwitcherRegressionTest (" + passed + " checks)");
    }
}
