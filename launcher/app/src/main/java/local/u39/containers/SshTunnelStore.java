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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * v7.6.0 Pure-Java Persistent SSH Port Forwarding Manager (ported from ServerBox port_forward.dart).
 * Supports named Local (-L), Remote (-R), and Dynamic SOCKS5 (-D) forwarding rules stored in
 * {@code <home>/ssh_tunnels.tsv}. Zero Android dependencies for host JVM unit testing.
 */
final class SshTunnelStore {
    static final String FILE_NAME = "ssh_tunnels.tsv";
    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.:-]{0,126}[A-Za-z0-9])?$");
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    private final File file;

    SshTunnelStore(File homeDir) {
        this.file = new File(homeDir, FILE_NAME);
    }

    enum TunnelType {
        LOCAL("-L", "本地转发"),
        REMOTE("-R", "远端转发"),
        DYNAMIC("-D", "SOCKS5 代理");

        final String flag;
        final String label;

        TunnelType(String flag, String label) {
            this.flag = flag;
            this.label = label;
        }

        static TunnelType fromName(String raw) {
            if (raw == null) return LOCAL;
            String s = raw.trim().toUpperCase();
            for (TunnelType t : values()) {
                if (t.name().equals(s) || t.flag.equalsIgnoreCase(s)) return t;
            }
            return LOCAL;
        }
    }

    static final class TunnelRule {
        final String id;
        final String nodeId;
        final String name;
        final TunnelType type;
        final int bindPort;
        final String targetHost;
        final int targetPort;
        final String note;

        TunnelRule(String id, String nodeId, String name, TunnelType type,
                   int bindPort, String targetHost, int targetPort, String note) {
            this.id = id == null ? "" : id;
            this.nodeId = nodeId == null ? "" : nodeId;
            this.name = name == null ? "" : name;
            this.type = type == null ? TunnelType.LOCAL : type;
            this.bindPort = bindPort;
            this.targetHost = targetHost == null ? "" : targetHost;
            this.targetPort = targetPort;
            this.note = note == null ? "" : note;
        }

        String summarySpec() {
            if (type == TunnelType.DYNAMIC) {
                return "-D SOCKS5 :" + bindPort;
            }
            return type.flag + " :" + bindPort + " → " + targetHost + ":" + targetPort;
        }
    }

    synchronized List<TunnelRule> listAll() {
        if (!file.isFile()) return Collections.emptyList();
        List<TunnelRule> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 7) continue;
                String id = p[0].trim();
                String nodeId = p[1].trim();
                if (id.isEmpty() || nodeId.isEmpty()) continue;
                String name = p[2].trim();
                TunnelType type = TunnelType.fromName(p[3]);
                int bindPort;
                int targetPort;
                try {
                    bindPort = Integer.parseInt(p[4].trim());
                    targetPort = Integer.parseInt(p[6].trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                String targetHost = p[5].trim();
                String note = p.length >= 8 ? p[7].trim() : "";
                out.add(new TunnelRule(id, nodeId, name, type, bindPort, targetHost, targetPort, note));
            }
        } catch (IOException ignored) {
            return Collections.emptyList();
        }
        return out;
    }

    synchronized List<TunnelRule> listForNode(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return Collections.emptyList();
        String want = nodeId.trim();
        List<TunnelRule> out = new ArrayList<>();
        for (TunnelRule r : listAll()) {
            if (want.equals(r.nodeId)) out.add(r);
        }
        return out;
    }

    synchronized TunnelRule save(String existingId, String nodeId, String name, TunnelType type,
                                 int bindPort, String targetHost, int targetPort, String note) throws IOException {
        if (nodeId == null || !SAFE_ID.matcher(nodeId.trim()).matches()) {
            throw new IllegalArgumentException("目标节点 ID 无效");
        }
        TunnelType t = type == null ? TunnelType.LOCAL : type;
        if (t == TunnelType.LOCAL || t == TunnelType.DYNAMIC) {
            if (bindPort < 1024 || bindPort > 65535 || bindPort == PortForwardStore.RESERVED_GUEST_PTY) {
                throw new IllegalArgumentException("监听端口无效（需 1024-65535 且不可占用保留端口 18089）");
            }
        } else {
            if (bindPort < 1 || bindPort > 65535) {
                throw new IllegalArgumentException("远端监听端口无效（需 1-65535）");
            }
        }

        String safeTargetHost;
        int safeTargetPort;
        if (t == TunnelType.DYNAMIC) {
            safeTargetHost = "";
            safeTargetPort = 0;
        } else {
            safeTargetHost = (targetHost == null || targetHost.trim().isEmpty()) ? "127.0.0.1" : targetHost.trim();
            if (!SAFE_HOST.matcher(safeTargetHost).matches()) {
                throw new IllegalArgumentException("目标地址格式无效: " + safeTargetHost);
            }
            if (targetPort < 1 || targetPort > 65535) {
                throw new IllegalArgumentException("目标端口无效（需 1-65535）");
            }
            safeTargetPort = targetPort;
        }

        String id = (existingId != null && !existingId.trim().isEmpty())
                ? existingId.trim()
                : ("tun-" + UUID.randomUUID().toString().substring(0, 8));
        String cleanName = cleanField(name);
        if (cleanName.isEmpty()) {
            cleanName = t == TunnelType.DYNAMIC
                    ? ("SOCKS5-" + bindPort)
                    : (t.flag + "-" + bindPort + "-" + safeTargetPort);
        }
        TunnelRule rule = new TunnelRule(id, nodeId.trim(), cleanName, t,
                bindPort, safeTargetHost, safeTargetPort, cleanField(note));

        List<TunnelRule> all = new ArrayList<>(listAll());
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(id)) {
                all.set(i, rule);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(rule);
        persist(all);
        return rule;
    }

    synchronized void delete(String ruleId) throws IOException {
        if (ruleId == null || ruleId.trim().isEmpty()) return;
        String want = ruleId.trim();
        List<TunnelRule> all = new ArrayList<>(listAll());
        List<TunnelRule> kept = new ArrayList<>();
        boolean removed = false;
        for (TunnelRule r : all) {
            if (want.equals(r.id)) removed = true;
            else kept.add(r);
        }
        if (removed) persist(kept);
    }

    synchronized void deleteForNode(String nodeId) throws IOException {
        if (nodeId == null || nodeId.trim().isEmpty()) return;
        String want = nodeId.trim();
        List<TunnelRule> all = new ArrayList<>(listAll());
        List<TunnelRule> kept = new ArrayList<>();
        boolean removed = false;
        for (TunnelRule r : all) {
            if (want.equals(r.nodeId)) removed = true;
            else kept.add(r);
        }
        if (removed) persist(kept);
    }

    private void persist(List<TunnelRule> rules) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建目录: " + parent);
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write("# id\tnodeId\tname\ttype\tbindPort\ttargetHost\ttargetPort\tnote\n");
            for (TunnelRule r : rules) {
                w.write(cleanField(r.id));
                w.write('\t');
                w.write(cleanField(r.nodeId));
                w.write('\t');
                w.write(cleanField(r.name));
                w.write('\t');
                w.write(r.type.name());
                w.write('\t');
                w.write(String.valueOf(r.bindPort));
                w.write('\t');
                w.write(cleanField(r.targetHost));
                w.write('\t');
                w.write(String.valueOf(r.targetPort));
                w.write('\t');
                w.write(cleanField(r.note));
                w.write('\n');
            }
        }
        if (!tmp.renameTo(file)) {
            if (file.exists()) file.delete();
            if (!tmp.renameTo(file)) {
                tmp.delete();
                throw new IOException("原子写入 ssh_tunnels.tsv 失败");
            }
        }
    }

    private static String cleanField(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    static String buildTunnelLaunchCommand(Arm64BuildWorkflow.BuildNode node, TunnelRule rule) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        if (rule == null) throw new IllegalArgumentException("转发规则不能为空");

        String flagArg;
        String banner;
        if (rule.type == TunnelType.DYNAMIC) {
            if (rule.bindPort < 1024 || rule.bindPort > 65535 || rule.bindPort == PortForwardStore.RESERVED_GUEST_PTY) {
                throw new IllegalArgumentException("SOCKS5 监听端口无效: " + rule.bindPort);
            }
            flagArg = "-D " + FileGuard.shQuote("0.0.0.0:" + rule.bindPort);
            banner = "[U39-TUNNEL] SOCKS5 代理已启动 客体 0.0.0.0:" + rule.bindPort + " -> " + node.name + "（按 Ctrl+C 关闭）";
        } else if (rule.type == TunnelType.REMOTE) {
            if (rule.bindPort < 1 || rule.bindPort > 65535 || rule.targetPort < 1 || rule.targetPort > 65535) {
                throw new IllegalArgumentException("远端转发端口范围无效");
            }
            String th = rule.targetHost.isEmpty() ? "127.0.0.1" : rule.targetHost;
            if (!SAFE_HOST.matcher(th).matches()) throw new IllegalArgumentException("目标主机格式无效: " + th);
            flagArg = "-R " + FileGuard.shQuote("0.0.0.0:" + rule.bindPort + ":" + th + ":" + rule.targetPort);
            banner = "[U39-TUNNEL] 远端转发 " + node.host + ":" + rule.bindPort + " -> 客体(" + th + ":" + rule.targetPort + ")（按 Ctrl+C 关闭）";
        } else {
            if (rule.bindPort < 1024 || rule.bindPort > 65535 || rule.bindPort == PortForwardStore.RESERVED_GUEST_PTY) {
                throw new IllegalArgumentException("本地监听端口无效: " + rule.bindPort);
            }
            if (rule.targetPort < 1 || rule.targetPort > 65535) {
                throw new IllegalArgumentException("远端目标端口无效: " + rule.targetPort);
            }
            String th = rule.targetHost.isEmpty() ? "127.0.0.1" : rule.targetHost;
            if (!SAFE_HOST.matcher(th).matches()) throw new IllegalArgumentException("目标主机格式无效: " + th);
            flagArg = "-L " + FileGuard.shQuote("0.0.0.0:" + rule.bindPort + ":" + th + ":" + rule.targetPort);
            banner = "[U39-TUNNEL] 本地转发 客体:" + rule.bindPort + " -> " + node.host + "(" + th + ":" + rule.targetPort + ")（按 Ctrl+C 关闭）";
        }

        return ClusterContext.buildMultiplexedSshSnippet()
                + SshKeyVault.buildKeyArgSnippet(node, true)
                + "echo " + FileGuard.shQuote(banner) + "; "
                + "u39_ssh_tty -N -o ExitOnForwardFailure=yes -o ServerAliveInterval=30 -o ServerAliveCountMax=3 "
                + "-o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node)
                + flagArg + " -p " + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host);
    }
}
