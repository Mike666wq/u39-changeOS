package local.u39.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/**
 * v11.4.0 Pure-Java Remote Wireless ADB Configuration Store & Command Builder.
 * Zero Android dependencies so host JVM tests can verify every contract directly.
 */
final class RemoteAdbStore {
    static final String FILE_NAME = "remote_adb.tsv";
    static final int DEFAULT_ADB_PORT = 5555;
    static final int DEFAULT_REMOTE_BIND_PORT = 15555;

    static final class Config {
        final int adbPort;
        final String relayNodeId;
        final int remoteBindPort;
        final boolean autoEnableAdbd;

        Config(int adbPort, String relayNodeId, int remoteBindPort, boolean autoEnableAdbd) {
            this.adbPort = clampPort(adbPort, DEFAULT_ADB_PORT);
            this.relayNodeId = relayNodeId == null ? "" : relayNodeId.trim();
            this.remoteBindPort = clampPort(remoteBindPort, DEFAULT_REMOTE_BIND_PORT);
            this.autoEnableAdbd = autoEnableAdbd;
        }

        static Config defaults() {
            return new Config(DEFAULT_ADB_PORT, "", DEFAULT_REMOTE_BIND_PORT, true);
        }
    }

    private final File file;

    RemoteAdbStore(File homeDir) {
        this.file = new File(homeDir, FILE_NAME);
    }

    synchronized Config load() {
        if (!file.isFile()) return Config.defaults();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String tr = line.trim();
                if (tr.isEmpty() || tr.startsWith("#")) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 4) continue;
                int adbPort = parseInt(p[0], DEFAULT_ADB_PORT);
                String relayNodeId = p[1];
                int remotePort = parseInt(p[2], DEFAULT_REMOTE_BIND_PORT);
                boolean autoEnable = "1".equals(p[3].trim()) || "true".equalsIgnoreCase(p[3].trim());
                return new Config(adbPort, relayNodeId, remotePort, autoEnable);
            }
        } catch (IOException ignored) { }
        return Config.defaults();
    }

    synchronized void save(Config c) throws IOException {
        if (c == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建配置目录: " + parent.getAbsolutePath());
        }
        String row = c.adbPort + "\t"
                + cleanField(c.relayNodeId) + "\t"
                + c.remoteBindPort + "\t"
                + (c.autoEnableAdbd ? "1" : "0") + "\n";
        try (Writer w = new OutputStreamWriter(new FileOutputStream(file, false), StandardCharsets.UTF_8)) {
            w.write("# u39 remote_adb.tsv v1\n");
            w.write(row);
        }
    }

    static int parseAdbTcpPortProp(String raw) {
        if (raw == null) return -1;
        String t = raw.trim();
        if (t.isEmpty()) return -1;
        try {
            int p = Integer.parseInt(t);
            return p > 0 && p <= 65535 ? p : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String buildSshLocalForwardCmd(Arm64BuildWorkflow.BuildNode relay, int remoteBindPort) {
        int port = clampPort(remoteBindPort, DEFAULT_REMOTE_BIND_PORT);
        if (relay == null || relay.host == null || relay.host.trim().isEmpty()) {
            return "ssh -N -L " + port + ":127.0.0.1:" + port + " root@<relay-host>";
        }
        String user = (relay.sshUser == null || relay.sshUser.trim().isEmpty()) ? "root" : relay.sshUser.trim();
        String host = relay.host.trim();
        String portOpt = relay.sshPort > 0 && relay.sshPort != 22 ? (" -p " + relay.sshPort) : "";
        return "ssh -N -L " + port + ":127.0.0.1:" + port + portOpt + " " + user + "@" + host;
    }

    static String buildAdbConnectRemoteCmd(int remoteBindPort) {
        int port = clampPort(remoteBindPort, DEFAULT_REMOTE_BIND_PORT);
        return "adb connect 127.0.0.1:" + port;
    }

    static String buildCombinedRemoteCmd(Arm64BuildWorkflow.BuildNode relay, int remoteBindPort) {
        int port = clampPort(remoteBindPort, DEFAULT_REMOTE_BIND_PORT);
        String fwd = buildSshLocalForwardCmd(relay, port).replaceFirst("^ssh -N ", "ssh -fN ");
        return fwd + " && " + buildAdbConnectRemoteCmd(port);
    }

    static String buildAdbConnectLanCmd(String lanIp, int adbPort) {
        if (lanIp == null || lanIp.trim().isEmpty()) return "";
        int port = clampPort(adbPort, DEFAULT_ADB_PORT);
        return "adb connect " + lanIp.trim() + ":" + port;
    }

    static String buildEnableAdbdShellCmd(int adbPort) {
        int port = clampPort(adbPort, DEFAULT_ADB_PORT);
        return "setprop service.adb.tcp.port " + port + " && stop adbd && start adbd";
    }

    static String buildDisableAdbdShellCmd() {
        return "setprop service.adb.tcp.port -1 && stop adbd && start adbd";
    }

    private static int clampPort(int v, int def) {
        return (v >= 1024 && v <= 65535 && v != PortForwardStore.RESERVED_GUEST_PTY) ? v : def;
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static String cleanField(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }
}
