package local.u39.containers;

import java.io.File;
import java.nio.file.Files;

/**
 * v11.4.0 Regression Tests for Remote Wireless ADB Store/Commands & Terminal Picker helpers.
 */
public final class V114RemoteAdbAndTerminalRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        File tmpDir = Files.createTempDirectory("test-v114-radb").toFile();
        try {
            RemoteAdbStore store = new RemoteAdbStore(tmpDir);
            RemoteAdbStore.Config def = store.load();
            check("defaults loaded",
                    def.adbPort == 5555 && def.relayNodeId.isEmpty()
                            && def.remoteBindPort == 15555 && def.autoEnableAdbd);

            RemoteAdbStore.Config custom = new RemoteAdbStore.Config(5556, "node-relay", 25555, false);
            store.save(custom);
            RemoteAdbStore.Config loaded = store.load();
            check("config TSV round-trip",
                    loaded.adbPort == 5556 && "node-relay".equals(loaded.relayNodeId)
                            && loaded.remoteBindPort == 25555 && !loaded.autoEnableAdbd);

            RemoteAdbStore.Config clamped = new RemoteAdbStore.Config(80, "r", 99999, true);
            check("port clamping protects invalid/low ports",
                    clamped.adbPort == 5555 && clamped.remoteBindPort == 15555);

            check("parseAdbTcpPortProp",
                    RemoteAdbStore.parseAdbTcpPortProp("5555\n") == 5555
                            && RemoteAdbStore.parseAdbTcpPortProp("-1") == -1
                            && RemoteAdbStore.parseAdbTcpPortProp("") == -1
                            && RemoteAdbStore.parseAdbTcpPortProp("bad") == -1);

            Arm64BuildWorkflow.BuildNode relay22 = new Arm64BuildWorkflow.BuildNode(
                    "r1", "relay", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                    "relay.example.com", 22, "root", "", "x86_64", false, "~/u39-builds", "");
            Arm64BuildWorkflow.BuildNode relay2222 = new Arm64BuildWorkflow.BuildNode(
                    "r2", "relay2", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                    "relay.example.com", 2222, "ops", "", "x86_64", false, "~/u39-builds", "");

            check("ssh forward cmd port 22",
                    "ssh -N -L 15555:127.0.0.1:15555 root@relay.example.com"
                            .equals(RemoteAdbStore.buildSshLocalForwardCmd(relay22, 15555)));
            check("ssh forward cmd custom port 2222",
                    "ssh -N -L 15555:127.0.0.1:15555 -p 2222 ops@relay.example.com"
                            .equals(RemoteAdbStore.buildSshLocalForwardCmd(relay2222, 15555)));
            check("adb connect remote cmd",
                    "adb connect 127.0.0.1:15555".equals(RemoteAdbStore.buildAdbConnectRemoteCmd(15555)));
            check("combined remote cmd",
                    "ssh -fN -L 15555:127.0.0.1:15555 root@relay.example.com && adb connect 127.0.0.1:15555"
                            .equals(RemoteAdbStore.buildCombinedRemoteCmd(relay22, 15555)));
            check("adb connect LAN cmd",
                    "adb connect 192.168.31.31:5555".equals(RemoteAdbStore.buildAdbConnectLanCmd("192.168.31.31", 5555))
                            && RemoteAdbStore.buildAdbConnectLanCmd("", 5555).isEmpty());
            check("enable/disable adbd shell commands",
                    "setprop service.adb.tcp.port 5555 && stop adbd && start adbd"
                            .equals(RemoteAdbStore.buildEnableAdbdShellCmd(5555))
                            && "setprop service.adb.tcp.port -1 && stop adbd && start adbd"
                            .equals(RemoteAdbStore.buildDisableAdbdShellCmd()));

            check("TerminalTabsUi env dot colors and drawer tabs intact",
                    TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.HOST) == TerminalTabsUi.ENV_DOT_UML
                            && TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.EXEC) == TerminalTabsUi.ENV_DOT_DOCKER
                            && TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.DEBIAN_CHROOT) == TerminalTabsUi.ENV_DOT_DEBIAN
                            && TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.ANDROID_ROOT) == TerminalTabsUi.ENV_DOT_ROOT
                            && TerminalTabsUi.opsDrawerTabs().length == 3);

            System.out.println("PASS: V114RemoteAdbAndTerminalRegressionTest (" + passed + " checks)");
        } finally {
            deleteRec(tmpDir);
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteRec(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
