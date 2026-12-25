package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * v8.1.0 Regression Tests for ServerBox Telemetry, Systemd, Auto-Poll & known_hosts Alignment:
 * - 64-bit /proc/stat parsing (counters > 10^10), intra-poll CPU0->CPU1 delta, inter-poll prev->now delta,
 *   user/sys/iowait breakdown, fractional formatCpuPct(), and strict NO-fabrication on single sample.
 * - 64-bit /proc/net/dev parsing (counters > 10^11), physical NIC prefix prioritization & fallback,
 *   intra-poll T0/T1 + NETIF0/NETIF1 B/s calculation, and hasNetRate=false on single sample.
 * - /proc/meminfo parsing (used = total - avail, fallback to free when avail=0) & CPU brand.
 * - Failed systemd unit names (U39_RT_FAILED_UNITS) parsing, deduplication, and count sync.
 * - LanClusterManager.rawServicesListScript() (--plain, multi-type), ● bullet handling (attached & shifted),
 *   and sortServicesFailedFirst() ordering (preserving parseRemoteServices input order for V73).
 * - ServerOpsToolbox.rawServiceResetFailedScript() / buildServiceResetFailedCommand() & injection guard.
 * - NativeSshManager.clearHostKey() matching host, [host]:port, host:port while preserving other hosts.
 */
final class V81ServerBoxAlignmentRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    private static void checkThrows(String name, Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL (expected IllegalArgumentException): " + name);
    }

    public static void main(String[] args) throws Exception {
        Arm64BuildWorkflow.BuildNode remote = new Arm64BuildWorkflow.BuildNode(
                "n_r", "cloud-shouer", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "bbben.xyz", 22, "root", "", "x86_64", true, "~/u39-builds", "");
        Arm64BuildWorkflow.BuildNode local = Arm64BuildWorkflow.BuildNode.localUml();

        // 1. Raw telemetry script guarantees no awk summing & supports short delta sleep
        String sNoSleep = ClusterNodeState.buildRawRichTelemetryScript(false);
        String sSleep = ClusterNodeState.buildRawRichTelemetryScript(true);
        check("default script matches false", sNoSleep.equals(ClusterNodeState.buildRawRichTelemetryScript()));
        check("no-sleep script omits sleep", !sNoSleep.contains("sleep 0.35"));
        check("sleep script includes CPU0/CPU1 & NETIF0/NETIF1 & sleep 0.35",
                sSleep.contains("sleep 0.35") && sSleep.contains("U39_RT_CPU0=")
                        && sSleep.contains("U39_RT_CPU1=") && sSleep.contains("U39_RT_NETIF0")
                        && sSleep.contains("U39_RT_NETIF1") && sSleep.contains("--failed --plain --no-legend --no-pager"));

        // 2. Single-point raw sample: NO load1/cores fabrication, hasNetRate=false, formatCpuPct="--"
        String singleSample = "U39_RT_OK=1\n"
                + "U39_RT_HOST=cloud-shouer\n"
                + "U39_RT_OS=Debian GNU/Linux 12 (bookworm)\n"
                + "U39_RT_KERNEL=6.1.0-18-amd64\n"
                + "U39_RT_ARCH=x86_64\n"
                + "U39_RT_CPUBRAND=Intel(R) Xeon(R) Platinum 8269CY CPU @ 2.50GHz\n"
                + "U39_RT_UPTIME=943200\n"
                + "U39_RT_CORES=2\n"
                + "U39_RT_LOAD=0.80 0.50 0.30\n"
                + "U39_RT_MEMINFO=2048000|200000|1000000|1024000|768000\n"
                + "U39_RT_DISK=10G|20G|10G|53%\n"
                + "U39_RT_T0=943200.10\n"
                + "U39_RT_CPU0=cpu  10000000000 100000000 2000000000 50000000000 500000000 0 100000000 0 0 0\n"
                + "U39_RT_NETIF0|eth0|150000000000|90000000000\n"
                + "U39_RT_NETIF0|docker0|500000000|500000000\n"
                + "U39_RT_DOCKER=26.1.0\n"
                + "U39_RT_CONTS=7/7\n"
                + "U39_RT_FAILED_SVC=0\n"
                + "U39_RT_FAILED_UNITS=certbot.service,certbot.service, backup.timer\n";

        ClusterNodeState.RichTelemetry tSingle = ClusterNodeState.parseRichTelemetry(singleSample, null, 1000L);
        check("tSingle non-null", tSingle != null);
        check("tSingle does NOT fabricate CPU% from load1/cores",
                tSingle.cpuUsagePct == -1 && tSingle.cpuUsagePctPrecise < 0.0 && "--".equals(tSingle.formatCpuPct()));
        check("tSingle hasNetRate is false", !tSingle.hasNetRate && tSingle.netRxBps == 0L && tSingle.netTxBps == 0L);
        check("tSingle meminfo total/used MB",
                tSingle.memTotalMb == 2000 && tSingle.memUsedMb == 1023
                        && tSingle.swapTotalMb == 1000 && tSingle.swapUsedMb == 250);
        check("tSingle cpuBrand parsed",
                tSingle.cpuBrand.contains("Xeon(R) Platinum 8269CY"));
        check("tSingle 64-bit net ignores docker0 in favor of eth0",
                tSingle.netRxBytes == 150_000_000_000L && tSingle.netTxBytes == 90_000_000_000L);
        check("tSingle failedUnitNames deduplicated & synced count",
                tSingle.failedUnitNames.equals(Arrays.asList("certbot.service", "backup.timer"))
                        && tSingle.failedServices == 2);

        // 3. Meminfo fallback to MemFree when MemAvailable == 0
        String memFallback = "U39_RT_OK=1\n"
                + "U39_RT_MEMINFO=1024000|256000|0|0|0\n";
        ClusterNodeState.RichTelemetry tMemFb = ClusterNodeState.parseRichTelemetry(memFallback, null, 1000L);
        check("meminfo falls back to MemFree", tMemFb.memTotalMb == 1000 && tMemFb.memUsedMb == 750);

        // 4. Intra-poll 64-bit CPU0->CPU1 (huge counters > 10^10) + breakdown + NETIF0->NETIF1 B/s
        // dUser=200, dNice=0, dSys=50, dIdle=700, dIo=50 => dTot=1000, dIdleTot=750, busy=250 (25.0%), user=20%, sys=5%, io=5%
        String intraSample = "U39_RT_OK=1\n"
                + "U39_RT_T0=100.00\n"
                + "U39_RT_CPU0=cpu  10000000000 0 2000000000 50000000000 500000000 0 0 0\n"
                + "U39_RT_NETIF0|enp3s0|200000000000|100000000000\n"
                + "U39_RT_NETIF0|vethabc123|1000|2000\n"
                + "U39_RT_T1=100.50\n"
                + "U39_RT_CPU1=cpu  10000000200 0 2000000050 50000000700 500000050 0 0 0\n"
                + "U39_RT_NETIF1|enp3s0|200000001024|100000000512\n"
                + "U39_RT_NETIF1|vethabc123|999999|999999\n";
        ClusterNodeState.RichTelemetry tIntra = ClusterNodeState.parseRichTelemetry(intraSample, null, 2000L);
        check("intra CPU% == 25", tIntra.cpuUsagePct == 25 && "25%".equals(tIntra.formatCpuPct()));
        check("intra CPU breakdown user/sys/iowait",
                Math.abs(tIntra.cpuUserPct - 20.0) < 0.01
                        && Math.abs(tIntra.cpuSysPct - 5.0) < 0.01
                        && Math.abs(tIntra.cpuIowaitPct - 5.0) < 0.01);
        check("intra net B/s ignores veth and divides by T1-T0 (0.5s)",
                tIntra.hasNetRate && tIntra.netRxBps == 2048L && tIntra.netTxBps == 1024L);

        // 5. Fractional CPU formatting (< 10%)
        // dUser=8, dIdle=992 => dTot=1000, busy=0.8%
        String fracSample = "U39_RT_OK=1\n"
                + "U39_RT_CPU0=cpu 10000000000 0 0 50000000000 0 0 0 0\n"
                + "U39_RT_CPU1=cpu 10000000008 0 0 50000000992 0 0 0 0\n";
        ClusterNodeState.RichTelemetry tFrac = ClusterNodeState.parseRichTelemetry(fracSample, null, 3000L);
        check("fractional CPU% formats 0.8%",
                tFrac.cpuUsagePct == 1 && "0.8%".equals(tFrac.formatCpuPct()));

        // 6. Inter-poll prev->now with fallback non-prefix NIC (venet0)
        String p0 = "U39_RT_OK=1\n"
                + "U39_RT_CPU0=cpu 5000000000 0 1000000000 10000000000 0 0 0 0\n"
                + "U39_RT_NETIF0|venet0|1000000|500000\n";
        String p1 = "U39_RT_OK=1\n"
                + "U39_RT_CPU0=cpu 5000000040 0 1000000010 10000000050 0 0 0 0\n"
                + "U39_RT_NETIF0|venet0|1010240|505120\n";
        ClusterNodeState.RichTelemetry r0 = ClusterNodeState.parseRichTelemetry(p0, null, 10_000L);
        ClusterNodeState.RichTelemetry r1 = ClusterNodeState.parseRichTelemetry(p1, r0, 15_000L);
        check("inter-poll 64-bit CPU% == 50", r1.cpuUsagePct == 50 && "50%".equals(r1.formatCpuPct()));
        check("inter-poll CPU breakdown user=40% sys=10%",
                Math.abs(r1.cpuUserPct - 40.0) < 0.01 && Math.abs(r1.cpuSysPct - 10.0) < 0.01);
        check("inter-poll fallback venet0 B/s over 5s",
                r1.hasNetRate && r1.netRxBps == 2048L && r1.netTxBps == 1024L);

        // 7. Systemd --plain multi-type script, ● bullet stripping (attached & shifted), failed-first sort
        String svcScript = LanClusterManager.rawServicesListScript();
        check("rawServicesListScript uses --plain & multi-type",
                svcScript.contains("--plain")
                        && svcScript.contains("--type=service,socket,timer,mount,path")
                        && svcScript.contains("head -n 500"));

        List<LanClusterManager.ServiceInfo> parsedSvcs = LanClusterManager.parseRemoteServices(
                "cron.service|loaded|active|running|Regular background program\n"
                        + "●nginx.service|loaded|failed|failed|Web server\n"
                        + "●|certbot.service|loaded|failed|failed Certbot renewal\n"
                        + "apt-daily.timer|loaded|inactive|dead|Daily apt download\n");
        check("parseRemoteServices keeps all 4 including ● attached & shifted", parsedSvcs.size() == 4);
        check("attached ● stripped cleanly", "nginx.service".equals(parsedSvcs.get(1).unit) && parsedSvcs.get(1).isFailed());
        check("shifted ● columns recovered cleanly",
                "certbot.service".equals(parsedSvcs.get(2).unit)
                        && parsedSvcs.get(2).isFailed()
                        && "failed".equals(parsedSvcs.get(2).subState)
                        && "Certbot renewal".equals(parsedSvcs.get(2).description));
        check("parseRemoteServices preserves original order", "cron.service".equals(parsedSvcs.get(0).unit));

        List<LanClusterManager.ServiceInfo> sorted = LanClusterManager.sortServicesFailedFirst(parsedSvcs);
        check("sortServicesFailedFirst puts FAILED first, RUNNING second, OTHER third",
                sorted.get(0).isFailed() && sorted.get(1).isFailed()
                        && "certbot.service".equals(sorted.get(0).unit)
                        && "nginx.service".equals(sorted.get(1).unit)
                        && sorted.get(2).isRunning()
                        && "apt-daily.timer".equals(sorted.get(3).unit));

        // 8. ServerOpsToolbox reset-failed
        String rfRaw = ServerOpsToolbox.rawServiceResetFailedScript("certbot.service");
        String rfCmd = ServerOpsToolbox.buildServiceResetFailedCommand(remote, "certbot.service");
        check("reset-failed script contains systemctl reset-failed & sudo fallback",
                rfRaw.contains("systemctl reset-failed") && rfRaw.contains("sudo -n systemctl reset-failed"));
        check("reset-failed remote cmd wraps exec", rfCmd.contains("certbot.service"));
        checkThrows("reset-failed rejects local node", () -> ServerOpsToolbox.buildServiceResetFailedCommand(local, "cron.service"));
        checkThrows("reset-failed rejects injection", () -> ServerOpsToolbox.rawServiceResetFailedScript("a;rm -rf /"));

        // 9. NativeSshManager.clearHostKey()
        File tmpDir = Files.createTempDirectory("u39-v81kh-").toFile();
        try {
            File kh = new File(tmpDir, "known_hosts");
            String initial = ""
                    + "# comment line\n"
                    + "bbben.xyz ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA1\n"
                    + "[bbben.xyz]:2222 ssh-rsa AAAAB3NzaC1yc2E=\n"
                    + "192.168.31.200,alias.local ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA2\n"
                    + "other.example.com ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA3\n";
            Files.write(kh.toPath(), initial.getBytes(StandardCharsets.UTF_8));
            NativeSshManager mgr = new NativeSshManager(tmpDir, id -> null);
            check("clearHostKey returns true for bbben.xyz:22", mgr.clearHostKey("bbben.xyz", 22));
            String after1 = new String(Files.readAllBytes(kh.toPath()), StandardCharsets.UTF_8);
            check("bbben.xyz removed, [bbben.xyz]:2222 & others kept",
                    !after1.contains("bbben.xyz ssh-ed25519")
                            && after1.contains("[bbben.xyz]:2222")
                            && after1.contains("other.example.com")
                            && after1.contains("192.168.31.200"));
            check("clearHostKey returns true for [bbben.xyz]:2222", mgr.clearHostKey("bbben.xyz", 2222));
            check("clearHostKey returns false when absent", !mgr.clearHostKey("missing.host", 22));
            check("clearHostKey returns true for comma-separated entry", mgr.clearHostKey("192.168.31.200", 22));
            String after3 = new String(Files.readAllBytes(kh.toPath()), StandardCharsets.UTF_8);
            check("other.example.com & comment preserved",
                    after3.contains("# comment line") && after3.contains("other.example.com"));
        } finally {
            File[] fs = tmpDir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            tmpDir.delete();
        }

        // 10. NativeSshManager.isRecoverableChannelError()
        check("recoverable: channel is not opened",
                NativeSshManager.isRecoverableChannelError(new Exception("channel is not opened."), true));
        check("recoverable: session is down",
                NativeSshManager.isRecoverableChannelError(new Exception("session is down"), true));
        check("recoverable: Broken pipe",
                NativeSshManager.isRecoverableChannelError(new Exception("Broken pipe"), true));
        check("recoverable: dead session regardless of message",
                NativeSshManager.isRecoverableChannelError(new Exception("random"), false));
        check("non-recoverable: auth fail on live session",
                !NativeSshManager.isRecoverableChannelError(new Exception("Auth fail"), true));
        check("non-recoverable: null error on live session",
                !NativeSshManager.isRecoverableChannelError(null, true));

        System.out.println("PASS: V81ServerBoxAlignmentRegressionTest (" + passed + " checks)");
    }
}
