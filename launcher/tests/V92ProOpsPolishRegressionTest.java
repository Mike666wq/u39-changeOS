package local.u39.containers;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * v9.2.0 Pro-Ops Polish Regression Suite:
 * 1. Tmux persistent session validation, attach-or-create script (non-exec + fallback hint), list script
 * 2. ClusterCompareOps sorting across DEFAULT/CPU/MEM/DISK/LATENCY & summaryLine formatting
 * 3. FileManagerOps batch delete/archive guards, traversal rejection, auto .tar.gz, and du -sh parser
 */
public final class V92ProOpsPolishRegressionTest {
    public static void main(String[] args) {
        testTmuxBuilders();
        testClusterCompareOps();
        testBatchFileOpsAndDirUsage();
        System.out.println("V92ProOpsPolishRegressionTest OK");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void expectThrows(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException: " + msg);
    }

    private static void testTmuxBuilders() {
        check("u39".equals(ServerOpsToolbox.validateTmuxSessionName(null)), "null defaults to u39");
        check("u39".equals(ServerOpsToolbox.validateTmuxSessionName("   ")), "blank defaults to u39");
        check("ops_1.a-b".equals(ServerOpsToolbox.validateTmuxSessionName(" ops_1.a-b ")), "valid tmux session trimmed");
        expectThrows(() -> ServerOpsToolbox.validateTmuxSessionName("."), "dot rejected");
        expectThrows(() -> ServerOpsToolbox.validateTmuxSessionName(".."), "dotdot rejected");
        expectThrows(() -> ServerOpsToolbox.validateTmuxSessionName("a; rm -rf /"), "injection rejected");
        expectThrows(() -> ServerOpsToolbox.validateTmuxSessionName("has space"), "space rejected");
        expectThrows(() -> ServerOpsToolbox.validateTmuxSessionName("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"), ">32 chars rejected");

        String attach = ServerOpsToolbox.rawTmuxAttachOrCreateScript("u39");
        check(attach.contains("tmux new-session -A -s 'u39'"), "attach-or-create uses quoted session name");
        check(!attach.startsWith("exec "), "must not exec tmux so detach keeps shell alive");
        check(attach.contains("command -v tmux"), "checks tmux existence");
        check(attach.contains("未检测到 tmux"), "graceful fallback message when tmux missing");

        String listCmd = ServerOpsToolbox.rawTmuxListSessionsScript();
        check(listCmd.contains("tmux list-sessions"), "list command queries tmux");
        check(listCmd.contains("NO_TMUX_SESSIONS"), "list command handles no server");
    }

    private static void testClusterCompareOps() {
        Arm64BuildWorkflow.BuildNode nA = new Arm64BuildWorkflow.BuildNode(
                "n-a", "alpha-lan", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.60", 22, "root", "", "amd64", false, "/opt", "");
        Arm64BuildWorkflow.BuildNode nB = new Arm64BuildWorkflow.BuildNode(
                "n-b", "beta-pub", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "bbben.xyz", 22, "root", "", "amd64", false, "/opt", "");
        Arm64BuildWorkflow.BuildNode nC = new Arm64BuildWorkflow.BuildNode(
                "n-c", "gamma-off", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.99", 22, "user", "", "amd64", false, "/opt", "");
        List<Arm64BuildWorkflow.BuildNode> remotes = Arrays.asList(nA, nB, nC);

        ClusterStateStore store = new ClusterStateStore();
        ClusterNodeState.RichTelemetry tA = new ClusterNodeState.RichTelemetry(
                "alpha", "Linux Mint", "6.8", "x86_64", "1d",
                16, 12, 12.4, 8.0, 4.0, 0.4, "i9",
                "0.5", "0.4", "0.3",
                4096, 8192, 0, 0,
                "45/100G", 45,
                0L, 0L, 0L, 0L, false,
                "27", 3, 4,
                0, Collections.emptyList(),
                1000L, 800L, 120L, 60L, 20L, 1000L);
        ClusterNodeState.RichTelemetry tB = new ClusterNodeState.RichTelemetry(
                "beta", "Debian 12", "6.1", "x86_64", "10d",
                2, 35, 35.2, 25.0, 9.0, 1.2, "EPYC",
                "0.8", "0.7", "0.6",
                1024, 4096, 0, 0,
                "32/40G", 80,
                0L, 0L, 0L, 0L, false,
                "26", 7, 7,
                2, Collections.singletonList("rc-local.service"),
                1000L, 650L, 250L, 90L, 10L, 1000L);

        store.putRuntime(nA.id, new ClusterNodeState.NodeRuntime(
                ClusterNodeState.ConnState.FINISHED, ClusterNodeState.ErrorKind.NONE, "", 12L, 100L, tA));
        store.putRuntime(nB.id, new ClusterNodeState.NodeRuntime(
                ClusterNodeState.ConnState.FINISHED, ClusterNodeState.ErrorKind.NONE, "", 85L, 100L, tB));
        store.putRuntime(nC.id, new ClusterNodeState.NodeRuntime(
                ClusterNodeState.ConnState.FAILED, ClusterNodeState.ErrorKind.NETWORK_ERROR, "timeout", -1L, 0L, null));

        List<ClusterCompareOps.CompareRow> byDef = ClusterCompareOps.buildRows(remotes, store, ClusterCompareOps.SortKey.DEFAULT);
        check(byDef.size() == 3, "3 rows expected");
        check("n-b".equals(byDef.get(0).node.id), "DEFAULT puts online with failed services first");
        check("n-a".equals(byDef.get(1).node.id), "DEFAULT second online");
        check("n-c".equals(byDef.get(2).node.id), "DEFAULT offline last");

        List<ClusterCompareOps.CompareRow> byCpu = ClusterCompareOps.buildRows(remotes, store, ClusterCompareOps.SortKey.CPU);
        check("n-b".equals(byCpu.get(0).node.id) && "n-a".equals(byCpu.get(1).node.id), "CPU desc");

        List<ClusterCompareOps.CompareRow> byMem = ClusterCompareOps.buildRows(remotes, store, ClusterCompareOps.SortKey.MEM);
        check("n-a".equals(byMem.get(0).node.id) && "n-b".equals(byMem.get(1).node.id), "MEM desc (50% vs 25%)");

        List<ClusterCompareOps.CompareRow> byDisk = ClusterCompareOps.buildRows(remotes, store, ClusterCompareOps.SortKey.DISK);
        check("n-b".equals(byDisk.get(0).node.id) && "n-a".equals(byDisk.get(1).node.id), "DISK desc (80% vs 45%)");

        List<ClusterCompareOps.CompareRow> byLat = ClusterCompareOps.buildRows(remotes, store, ClusterCompareOps.SortKey.LATENCY);
        check("n-a".equals(byLat.get(0).node.id) && "n-b".equals(byLat.get(1).node.id), "LATENCY asc (12ms vs 85ms)");

        String sum = ClusterCompareOps.summaryLine(byDef);
        check(sum.contains("在线 2/3"), "summary online count: " + sum);
        check(sum.contains("容器 10/11"), "summary containers: " + sum);
        check(sum.contains("异常单元 2"), "summary failed units: " + sum);
        check(sum.contains("beta-pub 35.2%"), "summary max CPU: " + sum);
    }

    private static void testBatchFileOpsAndDirUsage() {
        check(FileManagerOps.isBatchPathAllowed("/persist/apps/a", false), "local app dir allowed");
        check(!FileManagerOps.isBatchPathAllowed("/persist", false), "local root /persist rejected");
        check(!FileManagerOps.isBatchPathAllowed("/persist/docker/overlay2/x", false), "docker overlay2 rejected");
        check(!FileManagerOps.isBatchPathAllowed("/persist/apps/../docker/image", false), "traversal rejected");
        check(!FileManagerOps.isBatchPathAllowed("/proc/1/cmdline", true), "remote /proc rejected");
        check(!FileManagerOps.isBatchPathAllowed("/sys/kernel", true), "remote /sys rejected");
        check(!FileManagerOps.isBatchPathAllowed("/dev/sda", true), "remote /dev rejected");
        check(FileManagerOps.isBatchPathAllowed("/home/user/work/a.txt", true), "remote home file allowed");

        String delCmd = FileManagerOps.buildBatchDeleteCommand(
                Arrays.asList("/persist/apps/a", "/persist/apps/b"), false);
        check(delCmd.equals("rm -rf -- '/persist/apps/a' '/persist/apps/b'"), "batch delete cmd: " + delCmd);
        expectThrows(() -> FileManagerOps.buildBatchDeleteCommand(Collections.emptyList(), false), "empty delete");
        expectThrows(() -> FileManagerOps.buildBatchDeleteCommand(
                Arrays.asList("/persist/apps/a", "/proc/1"), true), "protected path in batch delete");

        String archCmd = FileManagerOps.buildBatchArchiveCommand(
                "/persist/apps", Arrays.asList("app1", "notes.txt"), "my-backup", false);
        check(archCmd.equals("tar -czf '/persist/apps/my-backup.tar.gz' -C '/persist/apps' -- 'app1' 'notes.txt'"),
                "batch archive auto .tar.gz: " + archCmd);
        expectThrows(() -> FileManagerOps.buildBatchArchiveCommand(
                "/etc", Arrays.asList("hosts"), "bad", false), "protected local parent");
        expectThrows(() -> FileManagerOps.buildBatchArchiveCommand(
                "/persist/apps", Arrays.asList("../secret"), "bad", false), "invalid entry name");

        String props = "drwxr-xr-x 2 root root 4096 Jan 1 00:00 app1\n---\n  File: /persist/apps/app1\n--- 目录占用 ---\n42M\t/persist/apps/app1\n";
        check("42M".equals(FileManagerOps.parseDirUsageFromPropertiesOutput(props)), "du -sh parsed");
        check("".equals(FileManagerOps.parseDirUsageFromPropertiesOutput("no marker")), "missing marker empty");
    }
}
