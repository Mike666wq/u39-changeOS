package local.u39.containers;

import java.util.List;

/**
 * Pure-Java regression tests for v7.2.0 LAN Remote Linux Cluster:
 * - LanClusterManager: RFC1918 prefix validation, SSH client/keypair bootstrap, pubkey parsing & one-liner,
 *   remote telemetry parsing (online & auth/refused/timeout errors), remote Docker ps/actions,
 *   remote Compose deploy, SSH shell & port tunnel command builders
 * - WorkspaceNav & ProductExperience: NAV_REMOTE (10) routing under COMPUTE
 * - Arm64BuildWorkflow: builder template includes openssh-client & /persist/.ssh mount
 * - XshellStore: remote quick commands present
 */
public final class V72LanClusterRegressionTest {
    private static int pass = 0;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        System.out.println("PASS: " + name);
        pass++;
    }

    public static void main(String[] args) {
        testLanPrefixAndKeypair();
        testRemoteTelemetryAndErrors();
        testRemoteDockerAndCompose();
        testSshShellAndTunnel();
        testRoutingAndTerminalIntegration();
        System.out.println("ALL V72 LAN CLUSTER REGRESSION TESTS PASSED (" + pass + " checks)");
    }

    private static void testLanPrefixAndKeypair() {
        check("deriveLanPrefix accepts RFC1918 192.168", "192.168.31.".equals(LanClusterManager.deriveLanPrefix("192.168.31.31")));
        check("deriveLanPrefix accepts 10.x and 172.16-31.x",
                "10.0.5.".equals(LanClusterManager.deriveLanPrefix("10.0.5.9"))
                        && "172.16.8.".equals(LanClusterManager.deriveLanPrefix("172.16.8.2")));
        check("deriveLanPrefix rejects loopback, public, invalid",
                LanClusterManager.deriveLanPrefix("127.0.0.1").isEmpty()
                        && LanClusterManager.deriveLanPrefix("8.8.8.8").isEmpty()
                        && LanClusterManager.deriveLanPrefix("172.15.1.1").isEmpty()
                        && LanClusterManager.deriveLanPrefix("not-an-ip").isEmpty());

        String sshSnippet = LanClusterManager.buildEnsureSshClientSnippet();
        check("SSH snippet defines u39_ssh and u39_ssh_tty with builder & apk fallback",
                sshSnippet.contains("u39_ssh()") && sshSnippet.contains("u39_ssh_tty()")
                        && sshSnippet.contains("u39-arm64-builder") && sshSnippet.contains("openssh-client"));

        String kpCmd = LanClusterManager.buildEnsureKeypairCommand();
        check("keypair command uses /persist/.ssh/id_ed25519",
                kpCmd.contains("/persist/.ssh/id_ed25519") && kpCmd.contains("ssh-keygen -t ed25519"));

        String samplePub = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMockKeyData12345 u39-tablet";
        check("parsePubKeyOutput extracts valid ed25519 pubkey",
                samplePub.equals(LanClusterManager.parsePubKeyOutput("noise\nPUBKEY:" + samplePub + "\n")));
        check("parsePubKeyOutput rejects malformed output",
                LanClusterManager.parsePubKeyOutput("PUBKEY:not-a-key;rm -rf /").isEmpty());

        String oneLiner = LanClusterManager.buildAuthorizeKeyOneLiner(samplePub);
        check("authorize one-liner targets ~/.ssh/authorized_keys with chmod 600",
                oneLiner.contains("authorized_keys") && oneLiner.contains("chmod 600") && oneLiner.contains(samplePub));
        check("authorize one-liner rejects injection",
                LanClusterManager.buildAuthorizeKeyOneLiner("ssh-ed25519 AAAA\nrm -rf /").isEmpty());
    }

    private static void testRemoteTelemetryAndErrors() {
        Arm64BuildWorkflow.BuildNode node = new Arm64BuildWorkflow.BuildNode(
                "node_1", "Homelab", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.50", 22, "ubuntu", "", "x86_64", true, "~/u39-builds", "");
        String telCmd = LanClusterManager.buildRemoteTelemetryCommand(node, "192.168.31.31", 39505);
        check("telemetry command uses BatchMode=yes and tablet registry probe",
                telCmd.contains("BatchMode=yes") && telCmd.contains("192.168.31.31:39505/v2/") && telCmd.contains("u39_ssh"));

        String okOut = "U39_TEL_OK=1\n"
                + "U39_TEL_HOST=ubuntu-srv\n"
                + "U39_TEL_ARCH=x86_64\n"
                + "U39_TEL_CORES=8\n"
                + "U39_TEL_LOAD=0.42\n"
                + "U39_TEL_MEM=2048/16384\n"
                + "U39_TEL_DISK=50G/200G (余 150G)\n"
                + "U39_TEL_DOCKER=27.3.1\n"
                + "U39_TEL_BUILDX=v0.17.1\n"
                + "U39_TEL_CONTS=3/7\n"
                + "U39_TEL_REG=OK\n";
        LanClusterManager.RemoteTelemetry tel = LanClusterManager.parseRemoteTelemetry(okOut);
        check("parseRemoteTelemetry parses full telemetry payload",
                tel.reachable && "ubuntu-srv".equals(tel.hostname) && "x86_64".equals(tel.arch)
                        && tel.cpuCores == 8 && tel.memUsedMb == 2048 && tel.memTotalMb == 16384
                        && tel.runningContainers == 3 && tel.totalContainers == 7 && tel.tabletRegistryReachable);

        LanClusterManager.RemoteTelemetry authErr = LanClusterManager.parseRemoteTelemetry(
                "ubuntu@192.168.31.50: Permission denied (publickey).");
        check("parseRemoteTelemetry surfaces friendly key auth hint",
                !authErr.reachable && authErr.error.contains("SSH 密钥"));
    }

    private static void testRemoteDockerAndCompose() {
        Arm64BuildWorkflow.BuildNode node = new Arm64BuildWorkflow.BuildNode(
                "node_2", "NAS", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.88", 2222, "admin", "~/.ssh/custom_key", "aarch64", true, "~/work", "");
        String psCmd = LanClusterManager.buildRemoteDockerPsCommand(node);
        check("remote docker ps command includes port, custom key, and format",
                psCmd.contains("-p 2222") && psCmd.contains("~/.ssh/custom_key") && psCmd.contains("docker ps -a"));

        List<LanClusterManager.RemoteContainer> list = LanClusterManager.parseRemoteContainers(
                "abc123|nginx|nginx:alpine|Up 3h|running|0.0.0.0:80->80/tcp\n"
                        + "def456|redis|redis:7|Exited (0)|exited|\n");
        check("parseRemoteContainers parses running and stopped containers",
                list.size() == 2 && list.get(0).isRunning() && !list.get(1).isRunning());

        String restartCmd = LanClusterManager.buildRemoteDockerActionCommand(node, "restart", "abc123");
        check("remote docker action allows restart on valid id", restartCmd.contains("docker restart") && restartCmd.contains("abc123"));

        boolean badAct = false;
        try {
            LanClusterManager.buildRemoteDockerActionCommand(node, "exec;id", "abc123");
        } catch (IllegalArgumentException expected) {
            badAct = true;
        }
        check("remote docker action rejects unallowlisted action", badAct);

        boolean badCid = false;
        try {
            LanClusterManager.buildRemoteDockerActionCommand(node, "stop", "abc;rm -rf /");
        } catch (IllegalArgumentException expected) {
            badCid = true;
        }
        check("remote docker action rejects injectable container id", badCid);

        String compCmd = LanClusterManager.buildRemoteComposeDeployCommand(node, "my-stack", "services:\n  web:\n    image: nginx:alpine\n");
        check("remote compose deploy base64-encodes yaml and runs compose up -d",
                compCmd.contains("base64 -d") && compCmd.contains("docker compose -p") && compCmd.contains("my-stack"));
    }

    private static void testSshShellAndTunnel() {
        Arm64BuildWorkflow.BuildNode node = new Arm64BuildWorkflow.BuildNode(
                "node_3", "DevBox", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.60", 22, "dev", "", "x86_64", true, "~/u39-builds", "");
        String shCmd = LanClusterManager.buildRemoteSshShellCommand(node);
        check("remote SSH shell enables ServerAliveInterval keepalive",
                shCmd.contains("u39_ssh_tty") && shCmd.contains("ServerAliveInterval=30") && shCmd.contains("'dev@192.168.31.60'"));

        String tunCmd = LanClusterManager.buildRemotePortTunnelCommand(node, 18095, "127.0.0.1", 3000);
        check("remote port tunnel maps 0.0.0.0:18095:127.0.0.1:3000",
                tunCmd.contains("0.0.0.0:18095:127.0.0.1:3000") && tunCmd.contains("ExitOnForwardFailure=yes"));

        boolean badPort = false;
        try {
            LanClusterManager.buildRemotePortTunnelCommand(node, PortForwardStore.RESERVED_GUEST_PTY, "127.0.0.1", 80);
        } catch (IllegalArgumentException expected) {
            badPort = true;
        }
        check("port tunnel blocks reserved guest PTY port 18089", badPort);
    }

    private static void testRoutingAndTerminalIntegration() {
        WorkspaceNav.Route r10 = WorkspaceNav.resolveLegacyIndex(10);
        check("NAV_REMOTE(10) routes to CLUSTER subTab 0",
                r10.workspace == WorkspaceNav.Workspace.CLUSTER && r10.subTab == 0 && r10.legacyNavIndex() == 10);
        check("string route 'cluster' and 'remote' resolve to CLUSTER subTab 0",
                WorkspaceNav.resolveLegacy("cluster").legacyNavIndex() == 10
                        && WorkspaceNav.resolveLegacy("remote").legacyNavIndex() == 10);
        check("COMPUTE has 3 sub-tabs and CLUSTER is top-level",
                WorkspaceNav.Workspace.COMPUTE.subTabLabels.length == 3
                        && WorkspaceNav.Workspace.CLUSTER.subTabLabels.length == 1
                        && "服务器集群".equals(WorkspaceNav.Workspace.CLUSTER.subTabLabels[0]));
        check("NAV_REMOTE(10) visible in both BASIC and PRO modes",
                ProductExperience.isNavVisible(10, ProductExperience.UiMode.BASIC)
                        && ProductExperience.isNavVisible(10, ProductExperience.UiMode.PRO));

        String builderYaml = Arm64BuildWorkflow.buildBuilderComposeYaml();
        check("builder compose template includes openssh-client and /persist/.ssh mount",
                builderYaml.contains("openssh-client") && builderYaml.contains("/persist/.ssh:/root/.ssh"));

        List<String> groups = XshellStore.listQuickCommandGroups(XshellStore.defaultQuickCommands());
        check("XshellStore includes 远程 quick command group", groups.contains("远程"));
    }
}
