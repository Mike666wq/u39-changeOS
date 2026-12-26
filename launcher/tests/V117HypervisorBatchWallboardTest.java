package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v11.7.0 Phase 3 Regression Tests — Hypervisor Engine (KVM/VMPal),
 * Role-Based Parallel Batch Execution (Mini Ansible), LabStore 8->10 col TSV migration,
 * OpsApprovalGate/OpsToolRegistry lab_hypervisor_list, and Wallboard static wiring.
 *
 * Pure Java 8 — zero android.* or org.json.* imports.
 */
public final class V117HypervisorBatchWallboardTest {

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("u39-v117-").toFile();
        try {
            testKvmDiscoverySnapshotsAndInjectionGuard();
            testMacVmpalJsonParsingAndCommands();
            testSanitizeSnapshotNameAndToLabHost();
            testBatchExecRoleFilterOrderIsolationAndReport();
            testLabStoreBackwardCompatibleTsv(tmp);
            testOpsApprovalGateLabHypervisorList();
            testStaticWiringChecks();
            System.out.println("ALL V117 HYPERVISOR, BATCH EXEC & WALLBOARD TESTS PASSED");
        } finally {
            deleteRecursively(tmp);
        }
    }

    private static void testKvmDiscoverySnapshotsAndInjectionGuard() {
        String kvmStdout = "===U39_KVM_LIST===\n"
                + " Id   Name           State\n"
                + "--------------------------------\n"
                + " 1    k8s-master-1   running\n"
                + " 2    k8s-worker-1   running\n"
                + " -    ubuntu-paused  paused\n"
                + " -    dev-box        shut off\n"
                + "===U39_KVM_IPS===\n"
                + "VM:k8s-master-1\n"
                + " Name       MAC address          Protocol     Address\n"
                + "-------------------------------------------------------------------------------\n"
                + " vnet0      52:54:00:11:22:33    ipv4         192.168.122.11/24\n"
                + "VM_END\n"
                + "VM:k8s-worker-1\n"
                + " vnet1      52:54:00:11:22:34    ipv4         127.0.0.1/8\n"
                + " vnet1      52:54:00:11:22:34    ipv4         192.168.122.12/24\n"
                + "VM_END\n";

        LabHypervisorEngine.VmListResult listRes = LabHypervisorEngine.parseKvmListOutput(kvmStdout);
        assertTrue(!listRes.hasError(), "KVM list should have no error");
        assertEq(LabHypervisorEngine.HypervisorType.KVM_LIBVIRT, listRes.type, "type is KVM_LIBVIRT");
        assertEq(4, listRes.vms.size(), "4 KVM VMs parsed");

        LabHypervisorEngine.VmEntry vm0 = listRes.vms.get(0);
        assertEq("k8s-master-1", vm0.name, "vm0 name");
        assertTrue(vm0.isRunning(), "vm0 running");
        assertEq("192.168.122.11", vm0.ipAddress, "vm0 IP parsed without CIDR");

        LabHypervisorEngine.VmEntry vm1 = listRes.vms.get(1);
        assertEq("192.168.122.12", vm1.ipAddress, "vm1 skips 127.0.0.1 and picks LAN IP");

        LabHypervisorEngine.VmEntry vm2 = listRes.vms.get(2);
        assertEq("paused", vm2.state, "vm2 paused");
        assertTrue(!vm2.isRunning(), "vm2 not running");

        LabHypervisorEngine.VmEntry vm3 = listRes.vms.get(3);
        assertEq("stopped", vm3.state, "shut off normalized to stopped");

        // KVM snapshot-list parsing
        String snapOut = " Name                  Creation Time               State\n"
                + "------------------------------------------------------------\n"
                + " snap-clean-install    2026-12-26 10:15:00 +0800   shutoff\n"
                + " before-upgrade        2026-12-26 12:30:11 +0800   running\n";
        LabHypervisorEngine.VmSnapshotListResult snaps =
                LabHypervisorEngine.parseKvmSnapshotListOutput("k8s-master-1", snapOut);
        assertTrue(!snaps.hasError(), "KVM snapshots no error");
        assertEq(2, snaps.snapshots.size(), "2 KVM snapshots");
        assertEq("snap-clean-install", snaps.snapshots.get(0).name, "snap 0 name");
        assertEq("shutoff", snaps.snapshots.get(0).state, "snap 0 state");
        assertEq("before-upgrade", snaps.snapshots.get(1).name, "snap 1 name");

        // Shell injection prevention via DockerClient.shQuote
        String malicious = "vm1; rm -rf /";
        String actCmd = LabHypervisorEngine.buildKvmActionCommand(malicious, "destroy");
        assertTrue(actCmd.contains("'vm1; rm -rf /'"), "KVM action quotes malicious VM name: " + actCmd);
        assertTrue(actCmd.contains("destroy"), "KVM destroy action present");

        String createSnapCmd = LabHypervisorEngine.buildKvmSnapshotCreateCommand(malicious, "snap_1");
        assertTrue(createSnapCmd.contains("'vm1; rm -rf /'"), "KVM snapshot create quotes VM name");
        assertTrue(createSnapCmd.contains("'snap_1'"), "KVM snapshot create quotes snap name");

        String listCmd = LabHypervisorEngine.buildKvmListCommand();
        assertTrue(listCmd.contains("LANG=C") && listCmd.contains("===U39_KVM_LIST===") && listCmd.contains("===U39_KVM_IPS==="),
                "KVM list command includes LANG=C and markers");
    }

    private static void testMacVmpalJsonParsingAndCommands() {
        String vmpalJson = "{\"vms\":["
                + "{\"id\":\"0928B7A7-1111-2222-3333-444455556666\",\"name\":\"Kali Linux虚拟机1\",\"state\":\"stopped\","
                + "\"system\":\"Kali GNU/Linux Rolling\",\"guest\":\"linux\",\"cpuCount\":6,\"memoryGB\":8,\"diskUsedGB\":17.2,"
                + "\"internetAddress\":null,\"localAddress\":null,\"hostName\":\"kali-linux-1\"},"
                + "{\"id\":\"AABBCCDD-1111-2222-3333-444455556666\",\"name\":\"ubuntu-k3s\",\"state\":\"running\","
                + "\"system\":\"Ubuntu 24.04\",\"guest\":\"linux\",\"cpuCount\":4,\"memoryGB\":6,\"diskUsedGB\":12.5,"
                + "\"internetAddress\":\"198.51.100.10\",\"localAddress\":\"192.168.64.5\",\"hostName\":\"ubuntu-k3s\"},"
                + "{\"id\":\"EEFF0011-1111-2222-3333-444455556666\",\"name\":\"fallback-ip\",\"state\":\"running\","
                + "\"system\":\"Debian 12\",\"guest\":\"linux\",\"cpuCount\":2,\"memoryGB\":4,\"diskUsedGB\":8.0,"
                + "\"internetAddress\":\"10.20.30.40\",\"localAddress\":null}"
                + "]}";

        LabHypervisorEngine.VmListResult res = LabHypervisorEngine.parseVmpalListJson(vmpalJson);
        assertTrue(!res.hasError(), "VMPal JSON no error");
        assertEq(LabHypervisorEngine.HypervisorType.MAC_VMPAL, res.type, "type MAC_VMPAL");
        assertEq(3, res.vms.size(), "3 VMPal VMs parsed");

        LabHypervisorEngine.VmEntry v0 = res.vms.get(0);
        assertEq("0928B7A7-1111-2222-3333-444455556666", v0.id, "v0 id");
        assertEq("Kali Linux虚拟机1", v0.name, "v0 name");
        assertEq("stopped", v0.state, "v0 state");
        assertEq(6, v0.vcpus, "v0 vcpus");
        assertTrue(Math.abs(v0.memoryGb - 8.0) < 0.01, "v0 memoryGb");
        assertTrue(Math.abs(v0.diskUsedGb - 17.2) < 0.01, "v0 diskUsedGb");
        assertEq("", v0.ipAddress, "v0 null IP -> empty");

        LabHypervisorEngine.VmEntry v1 = res.vms.get(1);
        assertTrue(v1.isRunning(), "v1 running");
        assertEq("192.168.64.5", v1.ipAddress, "v1 prefers localAddress over internetAddress");

        LabHypervisorEngine.VmEntry v2 = res.vms.get(2);
        assertEq("10.20.30.40", v2.ipAddress, "v2 falls back to internetAddress");

        // Missing VMPal CLI handling
        LabHypervisorEngine.VmListResult missing = LabHypervisorEngine.parseVmpalListJson("U39_VMPAL_MISSING\n");
        assertTrue(missing.hasError(), "U39_VMPAL_MISSING yields error");
        assertTrue(missing.error.contains("VMPal"), "error message mentions VMPal");

        // VMPal snapshots JSON (both object array and string array)
        String snapJsonObj = "{\"snapshots\":[{\"name\":\"snap-1\",\"createdAt\":\"2026-12-26T08:00:00Z\",\"state\":\"stopped\"}]}";
        LabHypervisorEngine.VmSnapshotListResult sr1 = LabHypervisorEngine.parseVmpalSnapshotListJson("vm-id-1", snapJsonObj);
        assertTrue(!sr1.hasError() && sr1.snapshots.size() == 1, "VMPal object snapshot parsed");
        assertEq("snap-1", sr1.snapshots.get(0).name, "VMPal object snapshot name");

        String snapJsonStr = "{\"snapshots\":[\"base\",\"clean-v2\"]}";
        LabHypervisorEngine.VmSnapshotListResult sr2 = LabHypervisorEngine.parseVmpalSnapshotListJson("vm-id-1", snapJsonStr);
        assertTrue(!sr2.hasError() && sr2.snapshots.size() == 2, "VMPal string snapshot array parsed");
        assertEq("clean-v2", sr2.snapshots.get(1).name, "VMPal string snapshot 1");

        // VMPal commands
        String startCmd = LabHypervisorEngine.buildVmpalActionCommand("id-1; whoami", "start");
        assertTrue(!startCmd.contains("eval "), "VMPal commands must never use eval");
        assertTrue(startCmd.contains("--background --json") && startCmd.contains("'id-1; whoami'"),
                "VMPal start quotes target and uses --background --json");
        String forceCmd = LabHypervisorEngine.buildVmpalActionCommand("id-1", "destroy");
        assertTrue(forceCmd.contains("--force --json"), "VMPal destroy uses --force --json");
        String snapCreate = LabHypervisorEngine.buildVmpalSnapshotCreateCommand("id-1", "before test");
        assertTrue(snapCreate.contains("'before-test'") && snapCreate.contains("snapshot"), "VMPal snapshot create");
        String snapRevert = LabHypervisorEngine.buildVmpalSnapshotRevertCommand("id-1", "before-test");
        assertTrue(snapRevert.contains("revert") && snapRevert.contains("'before-test'"), "VMPal snapshot revert");
        String snapDelete = LabHypervisorEngine.buildVmpalSnapshotDeleteCommand("id-1", "before-test");
        assertTrue(snapDelete.contains("delete-snapshot") && snapDelete.contains("'before-test'"), "VMPal snapshot delete");
    }

    private static void testSanitizeSnapshotNameAndToLabHost() {
        assertEq("before-k8s-upgrade_1.0-rm--rf",
                LabHypervisorEngine.sanitizeSnapshotName("  before k8s  upgrade_1.0; rm -rf /  "),
                "sanitize strips illegal chars and normalizes spaces");
        assertEq("before-k8s-upgrade_1.0",
                LabHypervisorEngine.sanitizeSnapshotName("  before k8s  upgrade_1.0;$/!  "),
                "sanitize removes punctuation outside [A-Za-z0-9._-]");
        assertEq("", LabHypervisorEngine.sanitizeSnapshotName("   ;$/\\!@#   "), "invalid returns empty");
        assertEq("", LabHypervisorEngine.sanitizeSnapshotName(".."), "dotdot returns empty");
        String longName = LabHypervisorEngine.sanitizeSnapshotName("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        assertEq(48, longName.length(), "max length 48");

        LabHypervisorEngine.VmEntry noIp = new LabHypervisorEngine.VmEntry(
                "v1", "vm-no-ip", "stopped", "Ubuntu", "", 2, 4.0, 10.0, LabHypervisorEngine.HypervisorType.KVM_LIBVIRT);
        assertTrue(LabHypervisorEngine.toLabHost("env-1", noIp, "root", 22, "prod-host-1", LabStore.HostRole.WORKER) == null,
                "toLabHost returns null when IP is empty");

        LabHypervisorEngine.VmEntry withIp = new LabHypervisorEngine.VmEntry(
                "v2", "k8s-node-1", "running", "Ubuntu 24.04", "192.168.122.21", 4, 8.0, 20.0, LabHypervisorEngine.HypervisorType.KVM_LIBVIRT);
        LabStore.LabHost h = LabHypervisorEngine.toLabHost("env-1", withIp, "ubuntu", 2222, "prod-kvm-1", LabStore.HostRole.CONTROL_PLANE);
        assertTrue(h != null, "toLabHost non-null with IP");
        assertTrue(h.id.startsWith(LabStore.LAB_ID_PREFIX), "generated host id has lab: prefix");
        assertEq("prod-kvm-1", h.jumpNodeId, "jumpNodeId preserved");
        assertEq("192.168.122.21", h.host, "host IP preserved");
        assertEq("ubuntu", h.sshUser, "sshUser preserved");
        assertEq(2222, h.port, "port preserved");
        assertEq(LabStore.HostRole.CONTROL_PLANE, h.role, "role preserved");
    }

    private static void testBatchExecRoleFilterOrderIsolationAndReport() {
        List<LabBatchExecEngine.CommandPreset> presets = LabBatchExecEngine.defaultPresets();
        assertEq(6, presets.size(), "6 built-in presets");
        assertEq("K8s 节点基础体检", presets.get(0).title, "preset 0 title");

        LabStore.LabHost cp1 = new LabStore.LabHost("lab:cp1", "env1", "master-1", "10.0.0.1", 22, "root",
                SshKeyVault.AuthMode.PASSWORD, "", "", LabStore.HostRole.CONTROL_PLANE, "");
        LabStore.LabHost w1 = new LabStore.LabHost("lab:w1", "env1", "worker-1", "10.0.0.2", 22, "root",
                SshKeyVault.AuthMode.PASSWORD, "", "", LabStore.HostRole.WORKER, "");
        LabStore.LabHost w2 = new LabStore.LabHost("lab:w2", "env1", "worker-2", "10.0.0.3", 22, "root",
                SshKeyVault.AuthMode.PASSWORD, "", "", LabStore.HostRole.WORKER, "");
        LabStore.LabHost lb1 = new LabStore.LabHost("lab:lb1", "env1", "haproxy-1", "10.0.0.4", 22, "root",
                SshKeyVault.AuthMode.PASSWORD, "", "", LabStore.HostRole.LB, "");
        List<LabStore.LabHost> all = Arrays.asList(cp1, w1, w2, lb1);

        assertEq(4, LabBatchExecEngine.selectHosts(all, LabBatchExecEngine.RoleFilter.ALL, null).size(), "ALL=4");
        assertEq(1, LabBatchExecEngine.selectHosts(all, LabBatchExecEngine.RoleFilter.CONTROL_PLANE, null).size(), "CP=1");
        assertEq(2, LabBatchExecEngine.selectHosts(all, LabBatchExecEngine.RoleFilter.WORKER, null).size(), "WORKER=2");
        assertEq(1, LabBatchExecEngine.selectHosts(all, LabBatchExecEngine.RoleFilter.OTHER, null).size(), "OTHER=1");

        Set<String> explicit = new HashSet<>(Arrays.asList("lab:lb1", "lab:cp1"));
        List<LabStore.LabHost> explicitRes = LabBatchExecEngine.selectHosts(all, LabBatchExecEngine.RoleFilter.WORKER, explicit);
        assertEq(2, explicitRes.size(), "explicitIds overrides role filter");
        assertEq("lab:cp1", explicitRes.get(0).id, "explicit preserves original order [0]");
        assertEq("lab:lb1", explicitRes.get(1).id, "explicit preserves original order [1]");

        // Parallel execution: order preservation + single-node exception isolation
        LabBatchExecEngine.BatchExecSummary summary = LabBatchExecEngine.runParallel(
                all,
                "uname -a",
                10, // clamped to <= 6
                new LabBatchExecEngine.HostRunner() {
                    @Override
                    public LabBatchExecEngine.HostExecResult run(LabStore.LabHost host, String command) throws Exception {
                        if ("lab:cp1".equals(host.id)) Thread.sleep(40L);
                        if ("lab:w1".equals(host.id)) throw new RuntimeException("simulated ssh timeout");
                        if ("lab:w2".equals(host.id)) {
                            return new LabBatchExecEngine.HostExecResult(host.id, host.name, host.role, 2, 12L, "non-zero", false);
                        }
                        return new LabBatchExecEngine.HostExecResult(host.id, host.name, host.role, 0, 5L, "Linux " + host.name, true);
                    }
                });

        assertEq(4, summary.results.size(), "4 results returned");
        assertEq("lab:cp1", summary.results.get(0).hostId, "order[0] preserved");
        assertEq("lab:w1", summary.results.get(1).hostId, "order[1] preserved");
        assertEq("lab:w2", summary.results.get(2).hostId, "order[2] preserved");
        assertEq("lab:lb1", summary.results.get(3).hostId, "order[3] preserved");

        assertTrue(summary.results.get(0).ok, "cp1 ok");
        assertTrue(!summary.results.get(1).ok && summary.results.get(1).exitCode == -1, "w1 exception isolated as exitCode=-1");
        assertTrue(summary.results.get(1).output.contains("simulated ssh timeout"), "w1 error message preserved");
        assertTrue(!summary.results.get(2).ok && summary.results.get(2).exitCode == 2, "w2 non-zero exit preserved");
        assertTrue(summary.results.get(3).ok, "lb1 ok despite w1 exception");
        assertEq(2, summary.passCount(), "passCount=2");
        assertEq(2, summary.failCount(), "failCount=2");

        String md = summary.toMarkdownReport();
        assertTrue(md.contains("uname -a") && md.contains("成功 2 / 失败 2") && md.contains("master-1") && md.contains("simulated ssh timeout"),
                "Markdown report includes command, counts, host names, and outputs");
    }

    private static void testLabStoreBackwardCompatibleTsv(File root) throws Exception {
        File home = new File(root, "lab_home");
        if (!home.mkdirs()) throw new AssertionError("mkdir failed");

        // Write a legacy 8-column lab_environments.tsv
        File envFile = new File(home, "lab_environments.tsv");
        String legacy = "# id\tname\tkind\tcontrolNodeId\tnotes\tarchived\tcreatedAtMs\tupdatedAtMs\n"
                + "env-legacy\tLegacy K8s\tK8S\tlab:cp1\told note\t0\t1000\t2000\n";
        Files.write(envFile.toPath(), legacy.getBytes(StandardCharsets.UTF_8));

        LabStore store = new LabStore(home);
        LabStore.LabEnvironment loaded = store.getEnvironment("env-legacy");
        assertTrue(loaded != null, "legacy 8-col env loaded");
        assertEq("", loaded.hypervisorNodeId, "legacy hypervisorNodeId defaults to empty");
        assertEq(LabHypervisorEngine.HypervisorType.NONE, loaded.hypervisorType, "legacy hypervisorType defaults to NONE");

        // Update with hypervisor binding and reload from disk (10 columns)
        store.upsertEnvironment(loaded.withHypervisor("prod-mac-1", LabHypervisorEngine.HypervisorType.MAC_VMPAL));
        LabStore reloaded = new LabStore(home);
        LabStore.LabEnvironment after = reloaded.getEnvironment("env-legacy");
        assertTrue(after != null, "10-col env reloaded");
        assertEq("prod-mac-1", after.hypervisorNodeId, "hypervisorNodeId persisted");
        assertEq(LabHypervisorEngine.HypervisorType.MAC_VMPAL, after.hypervisorType, "hypervisorType persisted");
        assertEq("lab:cp1", after.controlNodeId, "controlNodeId preserved");
        assertEq("old note", after.notes, "notes preserved");
    }

    private static void testOpsApprovalGateLabHypervisorList() {
        OpsApprovalGate.Assessment a = OpsApprovalGate.classifyTool("lab_hypervisor_list", "{}");
        assertEq(OpsApprovalGate.RiskLevel.L0_READ, a.level, "lab_hypervisor_list classified as L0_READ");
        assertTrue(!a.hardBlocked, "lab_hypervisor_list not hardBlocked");

        OpsApprovalGate gate = new OpsApprovalGate();
        assertTrue(!gate.requiresPrompt(OpsApprovalGate.PolicyMode.STANDARD, a),
                "STANDARD policy auto-allows lab_hypervisor_list");
        assertTrue(gate.requiresPrompt(OpsApprovalGate.PolicyMode.STRICT, a),
                "STRICT policy still prompts for L0_READ");
    }

    private static void testStaticWiringChecks() throws Exception {
        File javaDir = locateJavaSourceDir();
        String labHubSrc = readFile(new File(javaDir, "LabHubUi.java"));
        String mainActSrc = readFile(new File(javaDir, "MainActivity.java"));
        String toolRegSrc = readFile(new File(javaDir, "OpsToolRegistry.java"));

        assertTrue(labHubSrc.contains("大屏看板") && labHubSrc.contains("退出大屏") && labHubSrc.contains("exitWallboardFromHost"),
                "LabHubUi wires Wallboard mode");
        assertTrue(labHubSrc.contains("宿主机与批量") && labHubSrc.contains("OpsApprovalGate.classifyShellCommand"),
                "LabHubUi wires Hypervisor/Batch tab with approval gate");

        assertTrue(mainActSrc.contains("FLAG_SECURE"), "MainActivity preserves FLAG_SECURE");
        assertTrue(mainActSrc.contains("FLAG_KEEP_SCREEN_ON")
                && mainActSrc.contains("addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)")
                && mainActSrc.contains("clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)")
                && mainActSrc.contains("setLabWallboardMode"),
                "MainActivity toggles FLAG_KEEP_SCREEN_ON cleanly in setLabWallboardMode");
        int wbStart = mainActSrc.indexOf("private void setLabWallboardMode(boolean enabled)");
        int wbEnd = mainActSrc.indexOf("private void applyResponsiveLayout()");
        assertTrue(wbStart > 0 && wbEnd > wbStart, "located setLabWallboardMode body");
        String wbBody = mainActSrc.substring(wbStart, wbEnd);
        assertTrue(!wbBody.contains("FLAG_SECURE"),
                "setLabWallboardMode never modifies or clears FLAG_SECURE");

        assertTrue(toolRegSrc.contains("\"lab_hypervisor_list\"") && toolRegSrc.contains("runLabHypervisorList"),
                "OpsToolRegistry registers and dispatches lab_hypervisor_list");
    }

    private static File locateJavaSourceDir() {
        File[] candidates = new File[] {
                new File("app/src/main/java/local/u39/containers"),
                new File("launcher/app/src/main/java/local/u39/containers")
        };
        for (File c : candidates) {
            if (c.isDirectory() && new File(c, "MainActivity.java").isFile()) return c;
        }
        throw new AssertionError("Cannot locate Java source dir from cwd=" + new File(".").getAbsolutePath());
    }

    private static String readFile(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERT FAILED: " + msg);
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("ASSERT EQ FAILED (" + msg + "): expected=<" + expected + "> actual=<" + actual + ">");
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursively(c);
        }
        f.delete();
    }
}
