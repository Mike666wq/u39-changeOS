package local.u39.containers;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/**
 * v11.5.0 Regression Tests — Standalone "测试场 (Lab)" Core + K8s Dashboard + 小 A Integration.
 *
 * Covers:
 *  1. LabStore CRUD, archive/restore, cascade delete, controlNodeId reset, and isolation from build_nodes.tsv.
 *  2. LabHost "lab:" ID prefix enforcement & toBuildNode() conversion.
 *  3. IP-range parser (range, comma list, single IP, invalid/overflow rejection) & /etc/hosts block parser.
 *  4. K8sProbeEngine node probe output parsing & kubectl flavor detection.
 *  5. K8sProbeEngine JSON snapshot parsing (Nodes, Pods abnormal-first sorting, Deployments, Services 0-EP, Warning Events).
 *  6. K8sProbeEngine Pod diagnostic command builders + shell injection quoting safety.
 *  7. WorkspaceNav / ProductExperience / VectorIcon routing for NAV_LAB=11 ("lab"/"k8s"/"playground").
 *  8. OpsPageContext LAB quick prompts, OpsApprovalGate L0_READ classification, OpsToolRegistry lab_status & k8s_inspect schemas.
 */
public final class V115LabAndK8sRegressionTest {

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("u39-v115-lab-").toFile();
        try {
            testLabStoreCrudAndIsolation(tmp);
            testIpRangeAndHostsParsers();
            testNodeProbeAndKubectlDetection();
            testK8sSnapshotParsingAndSorting();
            testPodCommandBuildersAndInjectionSafety();
            testWorkspaceNavAndIconRouting();
            testOpsAgentLabIntegration(tmp);
            System.out.println("ALL V115 LAB & K8S REGRESSION TESTS PASSED");
        } finally {
            deleteRecursively(tmp);
        }
    }

    private static void testLabStoreCrudAndIsolation(File root) throws Exception {
        File home = new File(root, "home_crud");
        if (!home.mkdirs()) throw new AssertionError("mkdir failed");

        // Pre-populate production build_nodes.tsv with 1 production node
        Arm64BuildWorkflow.NodeStore prodStore = new Arm64BuildWorkflow.NodeStore(home);
        prodStore.saveRemoteNode("prod_mint", "Mint Server", "192.168.1.50", 22, "root", "", "x86_64", true, "~/u39-builds", "prod");

        LabStore lab = new LabStore(home);
        LabStore.LabEnvironment env = new LabStore.LabEnvironment(
                LabStore.generateEnvId("K8s v1.31 Lab"),
                "K8s v1.31 Lab",
                LabStore.LabKind.K8S,
                "",
                "kubeadm 3-node lab\nline2",
                false, 0L, 0L);
        lab.upsertEnvironment(env);

        List<LabStore.LabEnvironment> activeEnvs = lab.listEnvironments(false);
        assertEq(1, activeEnvs.size(), "active env count");
        assertEq("K8s v1.31 Lab", activeEnvs.get(0).name, "env name");
        assertEq(LabStore.LabKind.K8S, activeEnvs.get(0).kind, "env kind");
        assertEq("kubeadm 3-node lab\nline2", activeEnvs.get(0).notes, "env multiline notes roundtrip");

        // Add hosts — verify "lab:" prefix is enforced even when raw ID lacks prefix
        LabStore.LabHost cp = new LabStore.LabHost(
                "master-1", env.id, "master-1", "192.168.122.11", 22, "root",
                SshKeyVault.AuthMode.PASSWORD, "", "prod-mint",
                LabStore.HostRole.CONTROL_PLANE, "cp note");
        assertTrue(cp.id.startsWith(LabStore.LAB_ID_PREFIX), "cp id must start with lab:");
        lab.upsertHost(cp);

        LabStore.LabHost w1 = new LabStore.LabHost(
                "", env.id, "worker-1", "192.168.122.12", 2222, "ubuntu",
                SshKeyVault.AuthMode.KEYPAIR, "/persist/.ssh/id_ed25519", cp.id,
                LabStore.HostRole.WORKER, "");
        assertTrue(w1.id.startsWith(LabStore.LAB_ID_PREFIX), "w1 id must start with lab:");
        lab.upsertHost(w1);

        // Bind control node
        lab.upsertEnvironment(env.withControlNodeId(cp.id));
        assertEq(cp.id, lab.getEnvironment(env.id).controlNodeId, "controlNodeId persisted");

        // Verify toBuildNode preserves lab: prefix and fields
        Arm64BuildWorkflow.BuildNode bn = w1.toBuildNode();
        assertEq(w1.id, bn.id, "toBuildNode id");
        assertEq("192.168.122.12", bn.host, "toBuildNode host");
        assertEq(2222, bn.sshPort, "toBuildNode port");
        assertEq("ubuntu", bn.sshUser, "toBuildNode user");
        assertEq("/persist/.ssh/id_ed25519", bn.sshKeyPath, "toBuildNode sshKeyPath");

        // Strict isolation: production NodeStore MUST NOT contain any lab: hosts
        List<Arm64BuildWorkflow.BuildNode> prodNodes = prodStore.listNodes();
        for (Arm64BuildWorkflow.BuildNode n : prodNodes) {
            assertTrue(!n.id.startsWith(LabStore.LAB_ID_PREFIX), "production NodeStore polluted by lab host: " + n.id);
        }
        assertTrue(new File(home, LabStore.ENV_FILE_NAME).exists(), "lab_environments.tsv created");
        assertTrue(new File(home, LabStore.HOST_FILE_NAME).exists(), "lab_hosts.tsv created");

        // Archive / restore
        lab.setArchived(env.id, true);
        assertEq(0, lab.listEnvironments(false).size(), "archived env hidden from active list");
        assertEq(1, lab.listEnvironments(true).size(), "archived env present when includeArchived=true");
        lab.setArchived(env.id, false);
        assertEq(1, lab.listEnvironments(false).size(), "restored env visible");

        // Deleting control host clears environment.controlNodeId
        lab.deleteHost(cp.id);
        assertEq("", lab.getEnvironment(env.id).controlNodeId, "controlNodeId cleared on host delete");
        assertEq(1, lab.listHosts(env.id).size(), "remaining host count");

        // Cascade delete environment removes remaining hosts
        lab.deleteEnvironment(env.id);
        assertEq(0, lab.listEnvironments(true).size(), "env deleted");
        assertEq(0, lab.listHosts(env.id).size(), "hosts cascade deleted");
    }

    private static void testIpRangeAndHostsParsers() {
        assertTrue(LabStore.isValidIpv4("192.168.122.11"), "valid ipv4");
        assertTrue(!LabStore.isValidIpv4("192.168.122.256"), "invalid octet >255");
        assertTrue(!LabStore.isValidIpv4("192.168.1"), "invalid 3 octets");
        assertTrue(!LabStore.isValidIpv4("abc.def.ghi.jkl"), "non-numeric ipv4");

        List<String> r1 = LabStore.parseIpRangeSpec("192.168.122.11-14");
        assertEq(4, r1.size(), "range count");
        assertEq("192.168.122.11", r1.get(0), "range first");
        assertEq("192.168.122.14", r1.get(3), "range last");

        List<String> r2 = LabStore.parseIpRangeSpec("192.168.122.11,13,15");
        assertEq(3, r2.size(), "comma list count");
        assertEq("192.168.122.13", r2.get(1), "comma list mid");

        List<String> r3 = LabStore.parseIpRangeSpec("10.0.0.5");
        assertEq(1, r3.size(), "single ip count");
        assertEq("10.0.0.5", r3.get(0), "single ip value");

        // Reject invalid / reversed / oversized range
        expectIllegalArg(() -> LabStore.parseIpRangeSpec("192.168.122.20-10"), "reversed range");
        expectIllegalArg(() -> LabStore.parseIpRangeSpec("192.168.122.1-100"), "range > 64");
        expectIllegalArg(() -> LabStore.parseIpRangeSpec("not-an-ip"), "invalid spec");

        // Batch hosts builder
        List<LabStore.LabHost> batch = LabStore.buildBatchHosts(
                "env-k8s", "", "192.168.122.11-13", 22, "root",
                SshKeyVault.AuthMode.PASSWORD, "", "prod-mint", true);
        assertEq(3, batch.size(), "batch size");
        assertEq(LabStore.HostRole.CONTROL_PLANE, batch.get(0).role, "first host CP");
        assertEq(LabStore.HostRole.WORKER, batch.get(1).role, "second host worker");
        assertEq("prod-mint", batch.get(0).jumpNodeId, "jump inherited");

        // /etc/hosts block parser
        String block = "# K8s lab hosts\n"
                + "192.168.122.11 k8s-master-1\n"
                + "192.168.122.12 k8s-worker-1\n"
                + "192.168.122.13 etcd-01 etcd\n"
                + "192.168.122.14 haproxy-lb\n";
        List<LabStore.LabHost> parsed = LabStore.parseHostsBlock(
                "env-k8s", block, 22, "root", SshKeyVault.AuthMode.PASSWORD, "", "");
        assertEq(4, parsed.size(), "hosts block count");
        assertEq(LabStore.HostRole.CONTROL_PLANE, parsed.get(0).role, "master auto-role");
        assertEq(LabStore.HostRole.WORKER, parsed.get(1).role, "worker auto-role");
        assertEq(LabStore.HostRole.ETCD, parsed.get(2).role, "etcd explicit role");
        assertEq(LabStore.HostRole.LB, parsed.get(3).role, "lb auto-role");
    }

    private static void testNodeProbeAndKubectlDetection() {
        String probeOut = "U39_LAB_OK=1\n"
                + "U39_CPU=23\n"
                + "U39_MEM=2048|8192\n"
                + "U39_DISK=41\n"
                + "U39_LOAD=0.42\n"
                + "U39_SVC_kubelet=active\n"
                + "U39_SVC_containerd=active\n"
                + "U39_SVC_etcd=inactive\n"
                + "U39_SVC_docker=unknown\n";
        K8sProbeEngine.LabHostRuntime rt = K8sProbeEngine.parseNodeProbeOutput("lab:env:m1", probeOut, 37L);
        assertTrue(rt.online, "node online");
        assertEq(37L, rt.latencyMs, "latency");
        assertEq(23, rt.cpuPct, "cpuPct");
        assertEq(2048, rt.memUsedMb, "memUsedMb");
        assertEq(8192, rt.memTotalMb, "memTotalMb");
        assertEq(25, rt.memPct(), "memPct");
        assertEq(41, rt.diskPct, "diskPct");
        assertEq("0.42", rt.load1, "load1");
        assertEq("active", rt.kubeletState, "kubelet active");
        assertEq("active", rt.containerdState, "containerd active");
        assertEq("inactive", rt.etcdState, "etcd inactive");

        assertEq("k3s kubectl", K8sProbeEngine.parseKubectlDetectOutput("U39_KUBECTL=k3s kubectl\n"), "detect k3s");
        assertEq("kubectl", K8sProbeEngine.parseKubectlDetectOutput("U39_KUBECTL=kubectl\n"), "detect kubectl");
        assertEq("", K8sProbeEngine.parseKubectlDetectOutput("U39_KUBECTL=NONE\n"), "detect none");
    }

    private static void testK8sSnapshotParsingAndSorting() {
        String raw = "===U39_K8S_CTX===\nkubernetes-admin@kubernetes\n"
                + "===U39_K8S_NODES===\n"
                + "{\"items\":["
                + "{\"metadata\":{\"name\":\"master-1\",\"labels\":{\"node-role.kubernetes.io/control-plane\":\"\"}},"
                + "\"spec\":{\"taints\":[{\"key\":\"node-role.kubernetes.io/control-plane\",\"effect\":\"NoSchedule\"}]},"
                + "\"status\":{\"conditions\":[{\"type\":\"Ready\",\"status\":\"True\"}],"
                + "\"addresses\":[{\"type\":\"InternalIP\",\"address\":\"192.168.122.11\"}],"
                + "\"nodeInfo\":{\"kubeletVersion\":\"v1.31.2\",\"containerRuntimeVersion\":\"containerd://1.7.20\"}}},"
                + "{\"metadata\":{\"name\":\"worker-1\",\"labels\":{}},"
                + "\"spec\":{},\"status\":{\"conditions\":[{\"type\":\"Ready\",\"status\":\"False\"}],"
                + "\"addresses\":[{\"type\":\"InternalIP\",\"address\":\"192.168.122.12\"}],"
                + "\"nodeInfo\":{\"kubeletVersion\":\"v1.31.2\",\"containerRuntimeVersion\":\"containerd://1.7.20\"}}}"
                + "]}\n"
                + "===U39_K8S_PODS===\n"
                + "{\"items\":["
                + "{\"metadata\":{\"namespace\":\"default\",\"name\":\"web-ok\",\"creationTimestamp\":\"2026-12-26T00:00:00Z\"},"
                + "\"spec\":{\"nodeName\":\"master-1\",\"containers\":[{\"name\":\"nginx\"}]},"
                + "\"status\":{\"phase\":\"Running\",\"podIP\":\"10.244.0.5\","
                + "\"containerStatuses\":[{\"name\":\"nginx\",\"ready\":true,\"restartCount\":0,\"state\":{\"running\":{}}}]}},"
                + "{\"metadata\":{\"namespace\":\"default\",\"name\":\"api-crash\",\"creationTimestamp\":\"2026-12-26T00:00:00Z\"},"
                + "\"spec\":{\"nodeName\":\"worker-1\",\"containers\":[{\"name\":\"api\"},{\"name\":\"sidecar\"}]},"
                + "\"status\":{\"phase\":\"Running\",\"podIP\":\"10.244.1.9\","
                + "\"containerStatuses\":["
                + "{\"name\":\"api\",\"ready\":false,\"restartCount\":7,\"state\":{\"waiting\":{\"reason\":\"CrashLoopBackOff\"}}},"
                + "{\"name\":\"sidecar\",\"ready\":true,\"restartCount\":0,\"state\":{\"running\":{}}}"
                + "]}},"
                + "{\"metadata\":{\"namespace\":\"kube-system\",\"name\":\"coredns-pend\",\"creationTimestamp\":\"2026-12-26T00:00:00Z\"},"
                + "\"spec\":{\"nodeName\":\"\",\"containers\":[{\"name\":\"coredns\"}]},"
                + "\"status\":{\"phase\":\"Pending\"}}"
                + "]}\n"
                + "===U39_K8S_DEPLOY===\n"
                + "{\"items\":["
                + "{\"metadata\":{\"namespace\":\"default\",\"name\":\"api\",\"creationTimestamp\":\"2026-12-26T00:00:00Z\"},"
                + "\"spec\":{\"replicas\":2},\"status\":{\"readyReplicas\":1,\"availableReplicas\":1}}"
                + "]}\n"
                + "===U39_K8S_SVC===\n"
                + "{\"items\":["
                + "{\"metadata\":{\"namespace\":\"default\",\"name\":\"api-svc\"},\"spec\":{\"type\":\"ClusterIP\",\"clusterIP\":\"10.96.0.10\",\"ports\":[{\"port\":8080,\"protocol\":\"TCP\"}]}},"
                + "{\"metadata\":{\"namespace\":\"default\",\"name\":\"web-svc\"},\"spec\":{\"type\":\"NodePort\",\"clusterIP\":\"10.96.0.11\",\"ports\":[{\"port\":80,\"nodePort\":30080,\"protocol\":\"TCP\"}]}}"
                + "]}\n"
                + "===U39_K8S_EP===\n"
                + "{\"items\":["
                + "{\"metadata\":{\"namespace\":\"default\",\"name\":\"api-svc\"},\"subsets\":[]},"
                + "{\"metadata\":{\"namespace\":\"default\",\"name\":\"web-svc\"},\"subsets\":[{\"addresses\":[{\"ip\":\"10.244.0.5\"},{\"ip\":\"10.244.0.6\"}]}]}"
                + "]}\n"
                + "===U39_K8S_EVENTS===\n"
                + "{\"items\":["
                + "{\"type\":\"Normal\",\"reason\":\"Scheduled\",\"message\":\"Assigned\",\"count\":1,\"lastTimestamp\":\"2026-12-26T01:00:00Z\",\"involvedObject\":{\"namespace\":\"default\",\"kind\":\"Pod\",\"name\":\"web-ok\"}},"
                + "{\"type\":\"Warning\",\"reason\":\"BackOff\",\"message\":\"Back-off restarting failed container\",\"count\":12,\"lastTimestamp\":\"2026-12-26T02:00:00Z\",\"involvedObject\":{\"namespace\":\"default\",\"kind\":\"Pod\",\"name\":\"api-crash\"}}"
                + "]}\n===U39_K8S_END===\n";

        K8sProbeEngine.K8sSnapshot snap = K8sProbeEngine.parseK8sSnapshot("kubectl", raw, 1000L);
        assertEq("", snap.error, "snapshot no error");
        assertEq("kubernetes-admin@kubernetes", snap.contextName, "contextName");
        assertEq(2, snap.nodes.size(), "nodes count");
        assertEq(1, snap.readyNodeCount(), "ready nodes");
        assertEq("control-plane", snap.nodes.get(0).roles, "node0 role");
        assertTrue(snap.nodes.get(0).taints.contains("NoSchedule"), "node0 taint");

        // Pods: CrashLoopBackOff first, then Pending, then Running
        assertEq(3, snap.pods.size(), "pods count");
        assertEq(2, snap.abnormalPodCount(), "abnormal pod count");
        assertEq("api-crash", snap.pods.get(0).name, "CrashLoopBackOff sorted first");
        assertEq("CrashLoopBackOff", snap.pods.get(0).phase, "waiting reason overrides Running");
        assertEq(2, snap.pods.get(0).containers.size(), "multi-container list parsed");
        assertEq("coredns-pend", snap.pods.get(1).name, "Pending sorted second");
        assertEq("web-ok", snap.pods.get(2).name, "Running sorted last");

        // Deployments
        assertEq(1, snap.deployments.size(), "deploy count");
        assertTrue(!snap.deployments.get(0).isHealthy(), "1/2 deploy unhealthy");

        // Services & Endpoints
        assertEq(2, snap.services.size(), "service count");
        assertEq(0, snap.services.get(0).endpointCount, "api-svc has 0 endpoints");
        assertEq(2, snap.services.get(1).endpointCount, "web-svc has 2 endpoints");

        // Events: Warning first
        assertEq(2, snap.events.size(), "events count");
        assertEq(1, snap.warningEventCount(), "warning event count");
        assertTrue(snap.events.get(0).isWarning(), "Warning event sorted first");
        assertEq("BackOff", snap.events.get(0).reason, "warning event reason");
    }

    private static void testPodCommandBuildersAndInjectionSafety() {
        String maliciousNs = "default; rm -rf /";
        String maliciousPod = "pod$(whoami)";
        String logsCmd = K8sProbeEngine.buildPodLogsCmd("k3s kubectl", maliciousNs, maliciousPod, "app'1", true, 120);
        assertTrue(logsCmd.startsWith("k3s kubectl logs -n 'default; rm -rf /' 'pod$(whoami)'"), "shQuoted logs cmd: " + logsCmd);
        assertTrue(logsCmd.contains(" --previous"), "previous flag present");
        assertTrue(logsCmd.contains(" --tail=120"), "tail flag present");

        String descCmd = K8sProbeEngine.buildPodDescribeCmd("kubectl", "kube-system", "coredns-1");
        assertTrue(descCmd.contains("kubectl describe pod -n 'kube-system' 'coredns-1'"), "describe cmd");

        String yamlCmd = K8sProbeEngine.buildPodYamlCmd("kubectl", "default", "nginx");
        assertTrue(yamlCmd.contains("kubectl get pod -n 'default' 'nginx' -o yaml"), "yaml cmd");

        String execCmd = K8sProbeEngine.buildPodExecCmd("kubectl", "default", "nginx", "web");
        assertTrue(execCmd.contains("kubectl exec -it -n 'default' 'nginx' -c 'web' -- sh -c"), "exec cmd");

        String delCmd = K8sProbeEngine.buildPodDeleteCmd("kubectl", "default", "nginx");
        assertTrue(delCmd.contains("kubectl delete pod -n 'default' 'nginx'"), "delete cmd");
    }

    private static void testWorkspaceNavAndIconRouting() {
        assertEq(8, WorkspaceNav.Workspace.values().length, "8 workspaces with LAB and NOTES");
        assertEq(22, VectorIcon.iconCount(), "22 vector icons with LAB and NOTES");
        assertEq(WorkspaceNav.Workspace.LAB, WorkspaceNav.resolveLegacyIndex(11).workspace, "index 11 -> LAB");
        assertEq(WorkspaceNav.Workspace.LAB, WorkspaceNav.resolveLegacy("lab").workspace, "lab -> LAB");
        assertEq(WorkspaceNav.Workspace.LAB, WorkspaceNav.resolveLegacy("k8s").workspace, "k8s -> LAB");
        assertEq(WorkspaceNav.Workspace.LAB, WorkspaceNav.resolveLegacy("playground").workspace, "playground -> LAB");
        assertTrue(ProductExperience.isNavVisible(11, ProductExperience.UiMode.BASIC), "NAV_LAB visible in BASIC");
        assertTrue(ProductExperience.isNavVisible(11, ProductExperience.UiMode.PRO), "NAV_LAB visible in PRO");
    }

    private static void testOpsAgentLabIntegration(File root) throws Exception {
        // Quick prompts for LAB workspace
        List<String> prompts = OpsPageContext.quickPromptsFor("LAB", "测试场", "", "local");
        assertEq(3, prompts.size(), "LAB quick prompts count");
        assertTrue(prompts.get(0).contains("K8s") || prompts.get(0).contains("测试场"), "LAB prompt 0 relevant");

        // Approval gate: lab_status & k8s_inspect must be L0_READ
        assertEq(OpsApprovalGate.RiskLevel.L0_READ,
                OpsApprovalGate.classifyTool("lab_status", "active", false, "", "", "").level,
                "lab_status L0_READ");
        assertEq(OpsApprovalGate.RiskLevel.L0_READ,
                OpsApprovalGate.classifyTool("k8s_inspect", "active", false, "", "", "").level,
                "k8s_inspect L0_READ");

        // OpsToolRegistry schemas & lab_status execution
        File home = new File(root, "home_ops");
        if (!home.mkdirs()) throw new AssertionError("mkdir home_ops failed");
        final LabStore store = new LabStore(home);
        LabStore.LabEnvironment env = new LabStore.LabEnvironment(
                "lab-demo", "K8s Demo", LabStore.LabKind.K8S, "", "", false, 0L, 0L);
        store.upsertEnvironment(env);
        LabStore.LabHost cp = new LabStore.LabHost(
                "lab:lab-demo:m1", env.id, "master-1", "192.168.122.11", 22, "root",
                SshKeyVault.AuthMode.PASSWORD, "", "", LabStore.HostRole.CONTROL_PLANE, "");
        store.upsertHost(cp);

        OpsToolRegistry reg = new OpsToolRegistry(new OpsToolRegistry.RuntimeBridge() {
            @Override public ClusterStateStore clusterStateStore() { return new ClusterStateStore(); }
            @Override public List<Arm64BuildWorkflow.BuildNode> allNodes() { return java.util.Collections.emptyList(); }
            @Override public Arm64BuildWorkflow.BuildNode activeNode() { return Arm64BuildWorkflow.BuildNode.localUml(); }
            @Override public boolean isUmlRunning() { return false; }
            @Override public String umlSessionToken() { return ""; }
            @Override public PortForwardStore portForwardStore() { return null; }
            @Override public SshTunnelStore sshTunnelStore() { return null; }
            @Override public String toggleUml(boolean wantRunning) { return ""; }
            @Override public String navigateApp(String target, String nodeId) { return "nav:" + target; }
            @Override public void onAfterMutation(String nodeId, String toolName) { }
            @Override public LabStore labStore() { return store; }
            @Override public String activeLabEnvId() { return env.id; }
            @Override public K8sProbeEngine.K8sSnapshot latestK8sSnapshot(String envId) { return null; }
        });

        String schemas = MiniJson.stringify(OpsToolRegistry.buildOpenAiToolsSchema());
        assertTrue(schemas.contains("\"name\":\"lab_status\""), "schema has lab_status");
        assertTrue(schemas.contains("\"name\":\"k8s_inspect\""), "schema has k8s_inspect");
        assertTrue(schemas.contains("lab"), "app_navigate schema includes lab");

        OpsToolRegistry.ToolExecResult r = reg.execute("lab_status", java.util.Collections.<String, Object>emptyMap());
        assertTrue(r.ok, "lab_status ok: " + r.output);
        assertTrue(r.output.contains("K8s Demo"), "lab_status contains env name");
        assertTrue(r.output.contains("master-1"), "lab_status contains host name");
    }

    private static void expectIllegalArg(Runnable r, String label) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException for: " + label);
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
