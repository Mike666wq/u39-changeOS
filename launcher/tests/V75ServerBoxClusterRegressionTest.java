package local.u39.containers;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * v7.5.0 Regression Tests for ServerBox-Inspired Cluster Lifecycle, Live Delta Telemetry & Snippets:
 * - ClusterNodeState: TryLimiter, instant 0ms password prompt decision, ErrorKind classification,
 *   single-shot rich telemetry command & delta CPU%/Net B/s calculation, uptime formatting, tag extraction.
 * - SnippetStore: default seeding, CRUD persistence, validation, and macro expansion.
 */
final class V75ServerBoxClusterRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        Arm64BuildWorkflow.BuildNode pwdNode = new Arm64BuildWorkflow.BuildNode(
                "n_pwd", "Mint", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.60", 22, "root", "", "x86_64", true, "~/u39-builds", "#工作站 #Ubuntu 客厅主机");
        Arm64BuildWorkflow.BuildNode keyNode = new Arm64BuildWorkflow.BuildNode(
                "n_key", "NAS", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.200", 2222, "admin", "/persist/.ssh/u39-cluster", "arm64", true, "/opt", "");

        // 1. TryLimiter
        ClusterNodeState.TryLimiter lim = new ClusterNodeState.TryLimiter();
        check("TryLimiter initially allows", lim.canTry("a", 3) && lim.attempts("a") == 0);
        lim.inc("a");
        lim.inc("a");
        check("TryLimiter allows at 2/3", lim.canTry("a", 3));
        lim.inc("a");
        check("TryLimiter blocks at 3/3", !lim.canTry("a", 3));
        lim.reset("a");
        check("TryLimiter allows after reset", lim.canTry("a", 3) && lim.attempts("a") == 0);

        // 2. Instant 0ms password prompt decision
        check("prompt immediately for disconnected password node with no pwd",
                ClusterNodeState.shouldPromptPasswordImmediately(pwdNode, null, false));
        ClusterNodeState.NodeRuntime connectedRt = new ClusterNodeState.NodeRuntime(
                ClusterNodeState.ConnState.CONNECTED, ClusterNodeState.ErrorKind.NONE, "", 5, 1000, null);
        check("no immediate prompt when CONNECTED",
                !ClusterNodeState.shouldPromptPasswordImmediately(pwdNode, connectedRt, false));
        check("no immediate prompt when saved/session pwd exists",
                !ClusterNodeState.shouldPromptPasswordImmediately(pwdNode, null, true));
        check("no immediate prompt for KEYPAIR node",
                !ClusterNodeState.shouldPromptPasswordImmediately(keyNode, null, false));

        // 3. Error classification
        check("classify AUTH_REQUIRED",
                ClusterNodeState.classifyError(255, "Permission denied (publickey,password)") == ClusterNodeState.ErrorKind.AUTH_REQUIRED);
        check("classify TIMEOUT",
                ClusterNodeState.classifyError(255, "ssh: connect to host x: Connection timed out") == ClusterNodeState.ErrorKind.TIMEOUT);
        check("classify NETWORK_ERROR",
                ClusterNodeState.classifyError(255, "Connection refused") == ClusterNodeState.ErrorKind.NETWORK_ERROR);
        check("classify UNKNOWN",
                ClusterNodeState.classifyError(1, "weird failure") == ClusterNodeState.ErrorKind.UNKNOWN);
        check("classify NONE",
                ClusterNodeState.classifyError(0, "U39_RT_OK=1\n") == ClusterNodeState.ErrorKind.NONE);

        // 4. Rich telemetry command & delta parsing
        String cmd = ClusterNodeState.buildRichTelemetryCommand(pwdNode);
        check("rich telemetry includes OS/stat/net/docker/systemd",
                cmd.contains("U39_RT_OK=1") && cmd.contains("/proc/stat") && cmd.contains("/proc/net/dev")
                        && cmd.contains("/etc/os-release") && cmd.contains("ControlMaster=auto"));

        String sample1 = "U39_RT_OK=1\n"
                + "U39_RT_HOST=mint-box\n"
                + "U39_RT_OS=Ubuntu 24.04 LTS\n"
                + "U39_RT_KERNEL=6.8.0-generic\n"
                + "U39_RT_ARCH=x86_64\n"
                + "U39_RT_UPTIME=93600\n"
                + "U39_RT_CORES=8\n"
                + "U39_RT_LOAD=1.00 0.80 0.60\n"
                + "U39_RT_CPUSTAT=1000 600\n"
                + "U39_RT_MEM=4096/16384\n"
                + "U39_RT_SWAP=512/4096\n"
                + "U39_RT_DISK=50G|200G|150G|25%\n"
                + "U39_RT_NET=1000000 500000\n"
                + "U39_RT_DOCKER=27.3.1\n"
                + "U39_RT_CONTS=5/8\n"
                + "U39_RT_FAILED_SVC=2\n";
        ClusterNodeState.RichTelemetry t1 = ClusterNodeState.parseRichTelemetry(sample1, null, 10_000L);
        check("t1 parsed host/os/uptime",
                t1 != null && "mint-box".equals(t1.hostname)
                        && "Ubuntu 24.04 LTS".equals(t1.osName)
                        && "1天 2小时".equals(t1.uptimeHuman));
        check("t1 mem/swap/disk pct",
                t1.memPct() == 25 && t1.swapPct() == 13 && t1.diskPct == 25 && t1.failedServices == 2);

        String sample2 = sample1
                .replace("U39_RT_CPUSTAT=1000 600", "U39_RT_CPUSTAT=1200 720") // dTot=200, dIdle=120 -> busy=80 -> 40%
                .replace("U39_RT_NET=1000000 500000", "U39_RT_NET=1020480 510240"); // dt=10s -> rx=2048 B/s, tx=1024 B/s
        ClusterNodeState.RichTelemetry t2 = ClusterNodeState.parseRichTelemetry(sample2, t1, 20_000L);
        check("t2 delta CPU% == 40", t2.cpuUsagePct == 40);
        check("t2 delta net RX/TX B/s", t2.netRxBps == 2048L && t2.netTxBps == 1024L);
        check("formatBytesPerSec KB/s", "2 KB/s".equals(ClusterNodeState.RichTelemetry.formatBytesPerSec(2048L)));
        check("formatBytesPerSec MB/s", "1.5 MB/s".equals(ClusterNodeState.RichTelemetry.formatBytesPerSec(1572864L)));

        // 5. Tag extraction
        List<String> tags = ClusterNodeState.extractTags("#工作站 #Ubuntu 客厅主机 #Ubuntu");
        check("extractTags deduplicates", tags.equals(Arrays.asList("工作站", "Ubuntu")));

        // 6. SnippetStore CRUD & macros
        File tmpDir = Files.createTempDirectory("u39-snptest-").toFile();
        try {
            SnippetStore store = new SnippetStore(tmpDir);
            List<SnippetStore.Snippet> defaults = store.list();
            check("default snippets seeded (6)", defaults.size() == 6);

            SnippetStore.Snippet created = store.save(null, "检查主机", "echo ${user}@${host}:${port} ${name}", "自定义", "test");
            check("saved snippet persisted across reload", new SnippetStore(tmpDir).list().size() == 7);

            store.save(created.id, "检查主机v2", "echo ${id}", "自定义", "updated");
            List<SnippetStore.Snippet> afterEdit = new SnippetStore(tmpDir).list();
            check("edited snippet keeps count 7", afterEdit.size() == 7);
            check("edited snippet updated name", "检查主机v2".equals(afterEdit.get(6).name));

            boolean badRejected = false;
            try {
                store.save(null, "", "echo hi", "", "");
            } catch (IOException expected) {
                badRejected = true;
            }
            check("empty snippet name rejected", badRejected);

            store.delete(created.id);
            check("deleted snippet back to 6", new SnippetStore(tmpDir).list().size() == 6);

            String expanded = SnippetStore.expandMacros("ssh -p ${port} ${user}@${host} # ${name}(${id})", pwdNode);
            check("expandMacros substitutes all fields",
                    "ssh -p 22 root@192.168.31.60 # Mint(n_pwd)".equals(expanded));
        } finally {
            File[] fs = tmpDir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            tmpDir.delete();
        }

        System.out.println("PASS: V75ServerBoxClusterRegressionTest (" + passed + " checks)");
    }
}
