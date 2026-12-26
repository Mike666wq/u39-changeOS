package local.u39.containers;

import java.util.Arrays;

/**
 * v9.0.0 Regression Tests for Public/LAN Adaptive Cluster Architecture & Full ServerBox Parity:
 * - ClusterStateStore.NetworkScope classification, timeouts (5s LAN / 10s PUBLIC), PUBLIC >= 10s refresh,
 *   and scope-accurate timeout messages (PUBLIC NEVER says "同一局域网").
 * - ClusterStateStore.StatusHistory 100-sample ring buffer wrap-around & NaN preservation.
 * - Extended ClusterNodeState.RichTelemetry: per-core CPU%, /proc/diskstats I/O B/s, per-NIC stats & totals,
 *   /proc/meminfo buffers/cached, and hwmon/thermal host temperature.
 * - NodeExtras.hasAlter() & effectiveAlterPort().
 * - WorkspaceNav 6-workspace layout with top-level CLUSTER under CONSOLE.
 */
final class V90ClusterArchitectureRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    public static void main(String[] args) {
        // 1. NetworkScope classification, timeouts, polling throttle & error text
        check("classify LOCAL loopback/empty",
                ClusterStateStore.classifyHost("") == ClusterStateStore.NetworkScope.LOCAL
                        && ClusterStateStore.classifyHost("127.0.0.1") == ClusterStateStore.NetworkScope.LOCAL
                        && ClusterStateStore.classifyHost("localhost") == ClusterStateStore.NetworkScope.LOCAL
                        && ClusterStateStore.classifyHost("::1") == ClusterStateStore.NetworkScope.LOCAL);
        check("classify LAN RFC1918 & .local",
                ClusterStateStore.classifyHost("192.168.31.200") == ClusterStateStore.NetworkScope.LAN
                        && ClusterStateStore.classifyHost("10.0.0.5") == ClusterStateStore.NetworkScope.LAN
                        && ClusterStateStore.classifyHost("172.16.1.8") == ClusterStateStore.NetworkScope.LAN
                        && ClusterStateStore.classifyHost("nas.local") == ClusterStateStore.NetworkScope.LAN);
        check("classify PUBLIC domain & public IP",
                ClusterStateStore.classifyHost("bbben.xyz") == ClusterStateStore.NetworkScope.PUBLIC
                        && ClusterStateStore.classifyHost("1.1.1.1") == ClusterStateStore.NetworkScope.PUBLIC);
        check("connectTimeoutMs 5s LAN / 10s PUBLIC",
                ClusterStateStore.connectTimeoutMs(ClusterStateStore.NetworkScope.LAN) == 5_000
                        && ClusterStateStore.connectTimeoutMs(ClusterStateStore.NetworkScope.PUBLIC) == 10_000);
        check("effectiveAutoRefreshSec throttles PUBLIC >= 10s",
                ClusterStateStore.effectiveAutoRefreshSec(ClusterStateStore.NetworkScope.LAN, 5) == 5
                        && ClusterStateStore.effectiveAutoRefreshSec(ClusterStateStore.NetworkScope.PUBLIC, 3) == 10
                        && ClusterStateStore.effectiveAutoRefreshSec(ClusterStateStore.NetworkScope.PUBLIC, 5) == 10
                        && ClusterStateStore.effectiveAutoRefreshSec(ClusterStateStore.NetworkScope.PUBLIC, 0) == 0);
        String pubTimeoutMsg = ClusterStateStore.timeoutMessage(ClusterStateStore.NetworkScope.PUBLIC, 10);
        check("PUBLIC timeout message NEVER mentions 局域网",
                pubTimeoutMsg.contains("10s") && pubTimeoutMsg.contains("公网") && !pubTimeoutMsg.contains("局域网"));

        // 2. Shared ClusterStateStore shouldAutoPoll throttling
        ClusterStateStore store = new ClusterStateStore();
        store.markPolled("pub1", 100_000L);
        check("shouldAutoPoll blocks PUBLIC at +5s",
                !store.shouldAutoPoll("pub1", ClusterStateStore.NetworkScope.PUBLIC, 5, 105_000L));
        check("shouldAutoPoll allows PUBLIC at +10s",
                store.shouldAutoPoll("pub1", ClusterStateStore.NetworkScope.PUBLIC, 5, 110_000L));
        store.markPolled("lan1", 100_000L);
        check("shouldAutoPoll allows LAN at +5s",
                store.shouldAutoPoll("lan1", ClusterStateStore.NetworkScope.LAN, 5, 105_000L));

        // 3. v9 telemetry parsing: per-core, disk I/O, per-NIC, buffers/cached, temp
        String script = ClusterNodeState.buildRawRichTelemetryScript(true);
        check("v9 script includes CORE/DISKIO/TEMP/MEMINFO",
                script.contains("U39_RT_CORE0|") && script.contains("U39_RT_CORE1|")
                        && script.contains("U39_RT_DISKIO0|") && script.contains("U39_RT_DISKIO1|")
                        && script.contains("U39_RT_TEMP=") && script.contains("Buffers:"));

        String sample = "U39_RT_OK=1\n"
                + "U39_RT_HOST=srv-pub\n"
                + "U39_RT_OS=Debian 12\n"
                + "U39_RT_MEMINFO=4096000|512000|2048000|1024000|512000|204800|1024000\n"
                + "U39_RT_TEMP=Package id 0|48500\n"
                + "U39_RT_T0=100.00\n"
                + "U39_RT_CPU0=cpu 1000 0 0 9000 0 0 0 0\n"
                + "U39_RT_CORE0|cpu0 500 0 0 4500 0 0 0 0\n"
                + "U39_RT_CORE0|cpu1 500 0 0 4500 0 0 0 0\n"
                + "U39_RT_NETIF0|eth0|10000000|5000000\n"
                + "U39_RT_NETIF0|docker0|50000|50000\n"
                + "U39_RT_DISKIO0|vda|1000|2000\n"
                + "U39_RT_T1=100.50\n"
                + "U39_RT_CPU1=cpu 1050 0 0 9050 0 0 0 0\n"
                + "U39_RT_CORE1|cpu0 540 0 0 4510 0 0 0 0\n"
                + "U39_RT_CORE1|cpu1 510 0 0 4540 0 0 0 0\n"
                + "U39_RT_NETIF1|eth0|10005120|5002560\n"
                + "U39_RT_NETIF1|docker0|50000|50000\n"
                + "U39_RT_DISKIO1|vda|1004|2002\n"; // r=+4*512=2048/0.5=4096 B/s, w=+2*512=1024/0.5=2048 B/s

        ClusterNodeState.RichTelemetry t = ClusterNodeState.parseRichTelemetry(sample, null, 200_000L);
        check("meminfo buffers/cached MB", t.memBuffersMb == 200 && t.memCachedMb == 1000);
        check("temp parsed milli-C -> 49C",
                Math.abs(t.tempCelsius - 48.5) < 0.01 && "49°C".equals(t.formatTemp()) && "Package id 0".equals(t.tempLabel));
        check("per-core CPU% cpu0=80% cpu1=20%",
                t.perCoreCpuPct.length == 2
                        && Math.abs(t.perCoreCpuPct[0] - 80.0) < 0.01
                        && Math.abs(t.perCoreCpuPct[1] - 20.0) < 0.01);
        check("disk I/O B/s parsed from /proc/diskstats",
                t.hasDiskIoRate && t.diskReadBps == 4096L && t.diskWriteBps == 2048L);
        check("per-NIC sorted physical first with rates",
                t.netIfaces.size() == 2
                        && "eth0".equals(t.netIfaces.get(0).name)
                        && t.netIfaces.get(0).physical
                        && t.netIfaces.get(0).rxBps == 10240L
                        && t.netIfaces.get(0).txBps == 5120L
                        && "docker0".equals(t.netIfaces.get(1).name));

        // 4. StatusHistory 100-sample wrap-around & NaN preservation
        ClusterStateStore.StatusHistory hist = store.history("srv-pub");
        for (int i = 0; i < 120; i++) {
            hist.record(t);
        }
        check("StatusHistory caps at 100", hist.size() == 100 && hist.values(ClusterStateStore.StatusHistory.Series.CPU).length == 100);
        check("StatusHistory latest CPU == 50", Math.abs(hist.latest(ClusterStateStore.StatusHistory.Series.CPU) - 50.0) < 0.01);
        ClusterNodeState.RichTelemetry noTemp = ClusterNodeState.parseRichTelemetry("U39_RT_OK=1\n", null, 300_000L);
        hist.record(noTemp);
        check("StatusHistory stores NaN for missing temp/cpu",
                Double.isNaN(hist.latest(ClusterStateStore.StatusHistory.Series.TEMP_C))
                        && Double.isNaN(hist.latest(ClusterStateStore.StatusHistory.Series.CPU)));

        // 5. NodeExtras alterHost helpers
        NodeExtrasStore.NodeExtras ex = new NodeExtrasStore.NodeExtras("n1", "", "", "", "192.168.31.88", 2222);
        check("NodeExtras alter helpers", ex.hasAlter() && ex.effectiveAlterPort(22) == 2222);
        NodeExtrasStore.NodeExtras exDef = new NodeExtrasStore.NodeExtras("n2", "", "", "", "192.168.31.88", 0);
        check("NodeExtras effectiveAlterPort falls back", exDef.effectiveAlterPort(22) == 22);

        // 6. WorkspaceNav 8-workspace layout
        check("WorkspaceNav has 8 workspaces with CLUSTER, LAB & NOTES under CONSOLE",
                WorkspaceNav.Workspace.values().length == 8
                        && WorkspaceNav.Workspace.CLUSTER.group == WorkspaceNav.Group.CONSOLE
                        && WorkspaceNav.Workspace.LAB.group == WorkspaceNav.Group.CONSOLE
                        && WorkspaceNav.Workspace.NOTES.group == WorkspaceNav.Group.CONSOLE
                        && WorkspaceNav.resolveLegacyIndex(10).workspace == WorkspaceNav.Workspace.CLUSTER
                        && WorkspaceNav.resolveLegacyIndex(11).workspace == WorkspaceNav.Workspace.LAB
                        && WorkspaceNav.resolveLegacyIndex(12).workspace == WorkspaceNav.Workspace.NOTES
                        && WorkspaceNav.Workspace.COMPUTE.subTabLabels.length == 3);

        System.out.println("PASS: V90ClusterArchitectureRegressionTest (" + passed + " checks)");
    }
}
