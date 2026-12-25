package local.u39.containers;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * v7.3.0 Regression Test Suite for Full-Featured Cluster Console:
 * - ClusterContext active target resolution, SSH ControlMaster multiplexing, interactive wrapping,
 *   default browse dirs, container web host & remote port parsing.
 * - LanClusterManager v7.3 host-level ops: interactive authorize key, systemd services list/action,
 *   top processes, remote safe file list/read/write, .env-aware remote Compose actions, batch exec.
 * - WorkspaceNav "remote"/"cluster"/"lan" legacy routing.
 */
final class V73ClusterConsoleRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) {
            throw new AssertionError("FAIL: " + name);
        }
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

    public static void main(String[] args) {
        Arm64BuildWorkflow.BuildNode local = Arm64BuildWorkflow.BuildNode.localUml();
        Arm64BuildWorkflow.BuildNode mint = new Arm64BuildWorkflow.BuildNode(
                "node-mint", "mint", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.60", 22, "dev", "", "x86_64", true, "~/u39-builds", "主工作站");
        Arm64BuildWorkflow.BuildNode rootNas = new Arm64BuildWorkflow.BuildNode(
                "node-nas", "nas", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.200", 2222, "root", "/persist/.ssh/nas_ed25519", "arm64", true, "/opt/u39", "NAS");
        List<Arm64BuildWorkflow.BuildNode> allNodes = Arrays.asList(local, mint, rootNas);

        // 1. ClusterContext.resolveActiveNode
        check("resolveActiveNode null -> local", ClusterContext.resolveActiveNode(null, allNodes).isLocal());
        check("resolveActiveNode empty -> local", ClusterContext.resolveActiveNode("", allNodes).isLocal());
        check("resolveActiveNode local-uml -> local", ClusterContext.resolveActiveNode("local-uml", allNodes).isLocal());
        check("resolveActiveNode unknown -> local", ClusterContext.resolveActiveNode("missing-id", allNodes).isLocal());
        check("resolveActiveNode matches mint", "node-mint".equals(ClusterContext.resolveActiveNode("node-mint", allNodes).id));
        check("isRemote false for null/local", !ClusterContext.isRemote(null) && !ClusterContext.isRemote(local));
        check("isRemote true for mint", ClusterContext.isRemote(mint));

        // 2. ClusterContext.wrapExec & wrapInteractive (SSH ControlMaster multiplexing)
        check("wrapExec local passthrough", "docker ps".equals(ClusterContext.wrapExec(local, "docker ps")));
        check("wrapExec null passthrough", "docker ps".equals(ClusterContext.wrapExec(null, "docker ps")));
        String wrappedExec = ClusterContext.wrapExec(mint, "docker ps -a");
        check("wrapExec uses ControlMaster=auto", wrappedExec.contains("ControlMaster=auto"));
        check("wrapExec uses ControlPersist=600", wrappedExec.contains("ControlPersist=600"));
        check("wrapExec uses BatchMode=yes", wrappedExec.contains("BatchMode=yes"));
        check("wrapExec targets dev@192.168.31.60", wrappedExec.contains("'dev@192.168.31.60'"));
        check("wrapExec quotes remote command", wrappedExec.contains("'docker ps -a'"));
        check("wrapExec custom key path", ClusterContext.wrapExec(rootNas, "uptime").contains("/persist/.ssh/nas_ed25519"));
        check("wrapExec custom port", ClusterContext.wrapExec(rootNas, "uptime").contains("-p 2222"));

        check("wrapInteractive local passthrough", "sh".equals(ClusterContext.wrapInteractive(local, "sh")));
        String wrappedTty = ClusterContext.wrapInteractive(mint, "docker exec -it nginx sh");
        check("wrapInteractive uses u39_ssh_tty", wrappedTty.contains("u39_ssh_tty"));
        check("wrapInteractive quotes cmd", wrappedTty.contains("'docker exec -it nginx sh'"));

        // 3. Default browse dirs & web host
        check("defaultBrowseDir local -> /persist", "/persist".equals(ClusterContext.defaultBrowseDir(local)));
        check("defaultBrowseDir root -> /root", "/root".equals(ClusterContext.defaultBrowseDir(rootNas)));
        check("defaultBrowseDir dev -> /home/dev", "/home/dev".equals(ClusterContext.defaultBrowseDir(mint)));
        check("resolveContainerWebHost remote -> host", "192.168.31.60".equals(ClusterContext.resolveContainerWebHost(mint, "192.168.31.31")));
        check("resolveContainerWebHost local -> tabletLanIp", "192.168.31.31".equals(ClusterContext.resolveContainerWebHost(local, "192.168.31.31")));
        check("resolveContainerWebHost local empty -> 127.0.0.1", "127.0.0.1".equals(ClusterContext.resolveContainerWebHost(local, "")));

        // 4. Remote port specs parsing
        List<ClusterContext.RemotePortSpec> specs = ClusterContext.parseRemotePortSpecs(
                "0.0.0.0:8080->80/tcp, :::8080->80/tcp, 127.0.0.1:5432->5432/tcp, 6379/tcp",
                "192.168.31.60");
        check("parseRemotePortSpecs deduplicates 0.0.0.0 & :::", specs.size() == 3);
        check("port 8080 is browser accessible", specs.get(0).isBrowserAccessible());
        check("port 8080 url", "http://192.168.31.60:8080".equals(specs.get(0).browserUrl()));
        check("port 5432 loopback not LAN accessible", !specs.get(1).lanAccessible && !specs.get(1).isBrowserAccessible());
        check("port 6379 unmapped", specs.get(2).publishedPort == 0 && !specs.get(2).isBrowserAccessible());

        // 5. DockerClient node-aware port bindings
        List<DockerClient.PortBinding> rBindings = DockerClient.parsePortBindingsForNode(
                "0.0.0.0:9000->9000/tcp, 127.0.0.1:5432->5432/tcp", Collections.emptyList(), 39488, mint);
        check("docker node port binding count", rBindings.size() == 2);
        check("docker remote browserUrl uses node host", "http://192.168.31.60:9000".equals(rBindings.get(0).browserUrl()));
        check("docker remote loopback not browser accessible", !rBindings.get(1).isBrowserAccessible());
        check("docker remote label mentions 远端", rBindings.get(0).humanLabel().contains("远端 192.168.31.60:9000"));

        // 6. Interactive authorize key command (v7.3.1: NEVER auto-generates keys)
        String authCmd = LanClusterManager.buildInteractiveAuthorizeKeyCommand(mint);
        check("authCmd does NOT auto-generate keys", !authCmd.contains("ssh-keygen -t"));
        check("authCmd uses u39_ssh_tty", authCmd.contains("u39_ssh_tty"));
        check("authCmd forces password auth", authCmd.contains("PubkeyAuthentication=no"));
        check("authCmd updates authorized_keys", authCmd.contains("authorized_keys"));
        check("authCmd chmod 600", authCmd.contains("chmod 600"));
        checkThrows("authCmd rejects local node", () -> LanClusterManager.buildInteractiveAuthorizeKeyCommand(local));

        // 7. Remote systemd services list, parse & actions
        String svcListCmd = LanClusterManager.buildRemoteServicesListCommand(mint);
        check("svcListCmd uses systemctl", svcListCmd.contains("systemctl list-units"));
        check("svcListCmd multiplexed", svcListCmd.contains("ControlMaster=auto"));
        List<LanClusterManager.ServiceInfo> svcs = LanClusterManager.parseRemoteServices(
                "docker.service|loaded|active|running|Docker Application Container Engine\n"
                        + "nginx.service|loaded|failed|failed|A high performance web server\n"
                        + "U39_NO_SYSTEMD\n");
        check("parseRemoteServices count", svcs.size() == 2);
        check("docker.service running", svcs.get(0).isRunning() && !svcs.get(0).isFailed());
        check("nginx.service failed", svcs.get(1).isFailed() && !svcs.get(1).isRunning());

        String restartCmd = LanClusterManager.buildRemoteServiceActionCommand(mint, "restart", "docker.service");
        check("restartCmd contains systemctl restart", restartCmd.contains("systemctl restart"));
        check("restartCmd sudo fallback", restartCmd.contains("sudo -n systemctl restart"));
        String statusCmd = LanClusterManager.buildRemoteServiceActionCommand(mint, "status", "ssh.service");
        check("statusCmd contains systemctl status", statusCmd.contains("systemctl status"));
        checkThrows("service action rejects injection unit", () -> LanClusterManager.buildRemoteServiceActionCommand(mint, "restart", "docker;rm -rf /"));
        checkThrows("service action rejects bad action", () -> LanClusterManager.buildRemoteServiceActionCommand(mint, "mask", "docker.service"));

        // 8. Remote top processes
        String topCmd = LanClusterManager.buildRemoteTopProcessesCommand(mint);
        check("topCmd uses ps", topCmd.contains("ps -eo pid,pcpu,pmem,user,comm"));
        List<LanClusterManager.ProcessInfo> procs = LanClusterManager.parseRemoteTopProcesses(
                "  PID %CPU %MEM USER     COMMAND\n"
                        + " 1234 45.2 12.1 root     dockerd\n"
                        + " 5678  3.0  1.4 dev      node\n");
        check("parseRemoteTopProcesses count", procs.size() == 2);
        check("parseRemoteTopProcesses first pid/cmd", "1234".equals(procs.get(0).pid) && "dockerd".equals(procs.get(0).command));

        // 9. Remote safe file paths & operations
        check("isSafeRemotePath allows /etc/hosts", LanClusterManager.isSafeRemotePath("/etc/hosts"));
        check("isSafeRemotePath rejects relative", !LanClusterManager.isSafeRemotePath("etc/hosts"));
        check("isSafeRemotePath rejects ..", !LanClusterManager.isSafeRemotePath("/etc/../shadow"));
        check("isSafeRemotePath rejects newline", !LanClusterManager.isSafeRemotePath("/etc/a\nb"));
        check("isWritableRemotePath allows /opt/app.yml", LanClusterManager.isWritableRemotePath("/opt/app.yml"));
        check("isWritableRemotePath rejects /", !LanClusterManager.isWritableRemotePath("/"));
        check("isWritableRemotePath rejects /proc", !LanClusterManager.isWritableRemotePath("/proc/sys/kernel"));
        check("isWritableRemotePath rejects /sys", !LanClusterManager.isWritableRemotePath("/sys/class"));
        check("isWritableRemotePath rejects /dev", !LanClusterManager.isWritableRemotePath("/dev/sda"));

        check("remote list dir valid", LanClusterManager.buildRemoteListDirCommand(mint, "/opt").contains("'/opt'"));
        checkThrows("remote list dir rejects ..", () -> LanClusterManager.buildRemoteListDirCommand(mint, "/opt/../etc"));
        check("remote read file valid", LanClusterManager.buildRemoteReadFileCommand(mint, "/etc/hostname").contains("ControlMaster=auto"));
        byte[] okBytes = "hello: world\n".getBytes(StandardCharsets.UTF_8);
        check("remote write file valid", LanClusterManager.buildRemoteWriteFileCommand(mint, "/opt/test.yml", okBytes, -1, -1, false).contains("ControlMaster=auto"));
        checkThrows("remote write rejects /proc", () -> LanClusterManager.buildRemoteWriteFileCommand(mint, "/proc/x", okBytes, -1, -1, false));
        byte[] tooBig = new byte[FileGuard.MAX_EDIT_BYTES + 1];
        checkThrows("remote write rejects >64KiB", () -> LanClusterManager.buildRemoteWriteFileCommand(mint, "/opt/big", tooBig, -1, -1, false));

        // 10. Remote Compose action (.env aware + allowlist)
        String rcUp = LanClusterManager.buildRemoteComposeActionCommand(mint, "my-app", "services:\n  a:\n    image: alpine\n", "FOO=bar\n", "up -d");
        check("remote compose up syncs .env", rcUp.contains(".env") && rcUp.contains("chmod 600"));
        check("remote compose up uses ControlMaster", rcUp.contains("ControlMaster=auto"));
        String rcLogs = LanClusterManager.buildRemoteComposeActionCommand(mint, "my-app", "", "", "logs -f --tail 50");
        check("remote compose logs -f uses interactive tty", rcLogs.contains("u39_ssh_tty"));
        checkThrows("remote compose rejects arbitrary args", () -> LanClusterManager.buildRemoteComposeActionCommand(mint, "my-app", "", "", "exec web sh"));
        checkThrows("remote compose rejects bad project", () -> LanClusterManager.buildRemoteComposeActionCommand(mint, "../bad", "", "", "ps"));

        // 11. Batch exec & WorkspaceNav routing
        check("batch local passthrough", "uptime".equals(LanClusterManager.buildBatchExecCommand(local, "uptime")));
        check("batch remote wrapped", LanClusterManager.buildBatchExecCommand(mint, "uptime").contains("ControlMaster=auto"));
        checkThrows("batch rejects empty", () -> LanClusterManager.buildBatchExecCommand(mint, "   "));

        WorkspaceNav.Route rRemote = WorkspaceNav.resolveLegacy("remote");
        check("WorkspaceNav remote -> CLUSTER subTab 0", rRemote.workspace == WorkspaceNav.Workspace.CLUSTER && rRemote.subTab == 0);
        WorkspaceNav.Route rCluster = WorkspaceNav.resolveLegacy("cluster");
        check("WorkspaceNav cluster -> CLUSTER subTab 0", rCluster.workspace == WorkspaceNav.Workspace.CLUSTER && rCluster.subTab == 0);

        System.out.println("PASS: V73ClusterConsoleRegressionTest (" + passed + " checks)");
    }
}
