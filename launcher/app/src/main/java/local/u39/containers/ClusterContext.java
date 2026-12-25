package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * v7.3.0 Pure-Java Global Cluster Target Context & SSH Multiplexing Layer.
 * Unifies local UML and managed LAN Linux hosts as peer cluster nodes so
 * Containers, Compose, Images, Storage/Files, and Terminal operate on the
 * active target node transparently.
 * Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class ClusterContext {
    static final String PREF_ACTIVE_NODE_ID = "active_cluster_node_id";
    static final String SSH_CTL_DIR = "/tmp/u39-ssh-ctl";

    private static final java.util.regex.Pattern SAFE_JUMP_SPEC =
            java.util.regex.Pattern.compile("^[A-Za-z0-9._@:-]{1,180}$");
    private static volatile java.util.function.Function<String, Arm64BuildWorkflow.BuildNode> jumpNodeResolver;

    private ClusterContext() { }

    static void setJumpNodeResolver(java.util.function.Function<String, Arm64BuildWorkflow.BuildNode> resolver) {
        jumpNodeResolver = resolver;
    }

    static Arm64BuildWorkflow.BuildNode resolveJumpNode(Arm64BuildWorkflow.BuildNode target) {
        if (!isRemote(target)) return null;
        java.util.function.Function<String, Arm64BuildWorkflow.BuildNode> r = jumpNodeResolver;
        if (r == null) return null;
        Arm64BuildWorkflow.BuildNode j = r.apply(target.id);
        if (j == null || j.isLocal() || target.id.equals(j.id)) return null;
        return j;
    }

    static String buildProxyJumpOption(Arm64BuildWorkflow.BuildNode jumpNode) {
        if (!isRemote(jumpNode)) return "";
        String user = jumpNode.sshUser == null ? "" : jumpNode.sshUser.trim();
        String host = jumpNode.host == null ? "" : jumpNode.host.trim();
        int port = (jumpNode.sshPort >= 1 && jumpNode.sshPort <= 65535) ? jumpNode.sshPort : 22;
        if (user.isEmpty() || host.isEmpty()) return "";
        String spec = user + "@" + host + ":" + port;
        if (!SAFE_JUMP_SPEC.matcher(spec).matches()) return "";
        return "-J " + FileGuard.shQuote(spec) + " ";
    }

    static String resolveJumpOpt(Arm64BuildWorkflow.BuildNode target) {
        return buildProxyJumpOption(resolveJumpNode(target));
    }

    /** Safe unquoted -J spec for splicing inside single-quoted sh -c '...' snippets (already regex-validated). */
    static String resolveJumpOptUnquoted(Arm64BuildWorkflow.BuildNode target) {
        Arm64BuildWorkflow.BuildNode jumpNode = resolveJumpNode(target);
        if (!isRemote(jumpNode)) return "";
        String user = jumpNode.sshUser == null ? "" : jumpNode.sshUser.trim();
        String host = jumpNode.host == null ? "" : jumpNode.host.trim();
        int port = (jumpNode.sshPort >= 1 && jumpNode.sshPort <= 65535) ? jumpNode.sshPort : 22;
        if (user.isEmpty() || host.isEmpty()) return "";
        String spec = user + "@" + host + ":" + port;
        if (!SAFE_JUMP_SPEC.matcher(spec).matches()) return "";
        return "-J " + spec + " ";
    }

    static final class RemotePortSpec {
        final int publishedPort;
        final int containerPort;
        final String proto;
        final boolean lanAccessible;
        final String remoteHost;

        RemotePortSpec(int publishedPort, int containerPort, String proto, boolean lanAccessible, String remoteHost) {
            this.publishedPort = publishedPort;
            this.containerPort = containerPort;
            this.proto = (proto == null || proto.isEmpty()) ? "tcp" : proto;
            this.lanAccessible = lanAccessible;
            this.remoteHost = remoteHost == null ? "" : remoteHost;
        }

        boolean isBrowserAccessible() {
            return publishedPort > 0 && lanAccessible && !remoteHost.isEmpty() && "tcp".equalsIgnoreCase(proto);
        }

        String browserUrl() {
            return isBrowserAccessible() ? ("http://" + remoteHost + ":" + publishedPort) : "";
        }

        String humanLabel() {
            if (publishedPort > 0) {
                if (lanAccessible) {
                    return "远端 " + remoteHost + ":" + publishedPort + " → 容器 :" + containerPort + " [局域网]";
                }
                return "远端 127.0.0.1:" + publishedPort + " → 容器 :" + containerPort + " [仅远端本机]";
            }
            return "容器内 :" + containerPort + "/" + proto + "（未映射）";
        }
    }

    static Arm64BuildWorkflow.BuildNode resolveActiveNode(String savedNodeId, List<Arm64BuildWorkflow.BuildNode> nodes) {
        if (savedNodeId == null || savedNodeId.trim().isEmpty()
                || Arm64BuildWorkflow.LOCAL_NODE_ID.equals(savedNodeId.trim())) {
            return Arm64BuildWorkflow.BuildNode.localUml();
        }
        String want = savedNodeId.trim();
        if (nodes != null) {
            for (Arm64BuildWorkflow.BuildNode n : nodes) {
                if (n != null && !n.isLocal() && want.equals(n.id)) {
                    return n;
                }
            }
        }
        return Arm64BuildWorkflow.BuildNode.localUml();
    }

    static boolean isRemote(Arm64BuildWorkflow.BuildNode node) {
        return node != null && !node.isLocal();
    }

    /**
     * POSIX sh snippet defining multiplexed u39_ssh() and u39_ssh_tty()
     * (ControlMaster=auto, ControlPersist=600). Logging in once with a password
     * in SSH 终端 establishes a live RAM session reused by background cluster RPCs
     * without storing any plaintext password.
     */
    static String buildMultiplexedSshSnippet() {
        String ctlOpts = "-o ControlMaster=auto -o ControlPath=" + SSH_CTL_DIR + "/%r@%h-%p -o ControlPersist=600 ";
        return "u39_ssh() { "
                + "if command -v ssh >/dev/null 2>&1; then "
                + "mkdir -p " + SSH_CTL_DIR + " && chmod 700 " + SSH_CTL_DIR + " 2>/dev/null || true; "
                + "ssh " + ctlOpts + "\"$@\"; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec -i " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'mkdir -p " + SSH_CTL_DIR + " && chmod 700 " + SSH_CTL_DIR + " 2>/dev/null || true; exec ssh " + ctlOpts + "\"$@\"' sh \"$@\"; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1 || true; "
                + "mkdir -p " + SSH_CTL_DIR + " && chmod 700 " + SSH_CTL_DIR + " 2>/dev/null || true; "
                + "ssh " + ctlOpts + "\"$@\"; fi; }; "
                + "u39_ssh_tty() { "
                + "if command -v ssh >/dev/null 2>&1; then "
                + "mkdir -p " + SSH_CTL_DIR + " && chmod 700 " + SSH_CTL_DIR + " 2>/dev/null || true; "
                + "ssh -tt " + ctlOpts + "\"$@\"; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec -it " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'mkdir -p " + SSH_CTL_DIR + " && chmod 700 " + SSH_CTL_DIR + " 2>/dev/null || true; exec ssh -tt " + ctlOpts + "\"$@\"' sh \"$@\"; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1 || true; "
                + "mkdir -p " + SSH_CTL_DIR + " && chmod 700 " + SSH_CTL_DIR + " 2>/dev/null || true; "
                + "ssh -tt " + ctlOpts + "\"$@\"; fi; }; ";
    }

    /** Wraps a non-interactive command for execution on the target node (local passthrough or multiplexed SSH). */
    static String wrapExec(Arm64BuildWorkflow.BuildNode target, String rawCmd) {
        return wrapExecWithJump(target, rawCmd, resolveJumpNode(target));
    }

    /** Deterministic helper for wrapping a command with an explicit SSH ProxyJump node. */
    static String wrapExecWithJump(Arm64BuildWorkflow.BuildNode target, String rawCmd, Arm64BuildWorkflow.BuildNode jumpNode) {
        String cmd = rawCmd == null ? "" : rawCmd;
        if (!isRemote(target)) return cmd;
        String jumpOpt = (jumpNode != null && !target.id.equals(jumpNode.id)) ? buildProxyJumpOption(jumpNode) : "";
        return buildMultiplexedSshSnippet()
                + SshKeyVault.buildKeyArgSnippet(target, false)
                + "u39_ssh -o BatchMode=yes -o ConnectTimeout=6 -o StrictHostKeyChecking=accept-new "
                + jumpOpt + "-p "
                + target.sshPort + " $KEYOPT "
                + FileGuard.shQuote(target.sshUser + "@" + target.host)
                + " " + FileGuard.shQuote(cmd) + " 2>&1";
    }

    /** Wraps an interactive TTY command (e.g. docker exec -it, logs -f) for the target node. */
    static String wrapInteractive(Arm64BuildWorkflow.BuildNode target, String rawCmd) {
        String cmd = rawCmd == null ? "" : rawCmd;
        if (!isRemote(target)) return cmd;
        return buildMultiplexedSshSnippet()
                + SshKeyVault.buildKeyArgSnippet(target, true)
                + "u39_ssh_tty -o ServerAliveInterval=30 -o ServerAliveCountMax=3 -o StrictHostKeyChecking=accept-new "
                + resolveJumpOpt(target) + "-p "
                + target.sshPort + " $KEYOPT "
                + FileGuard.shQuote(target.sshUser + "@" + target.host)
                + " " + FileGuard.shQuote(cmd);
    }

    static String defaultBrowseDir(Arm64BuildWorkflow.BuildNode target) {
        if (!isRemote(target)) return "/persist";
        String user = target.sshUser == null ? "" : target.sshUser.trim();
        if (user.isEmpty()) return "/";
        if ("root".equals(user)) return "/root";
        return "/home/" + user;
    }

    static String resolveContainerWebHost(Arm64BuildWorkflow.BuildNode target, String tabletLanIp) {
        if (isRemote(target)) return target.host;
        String ip = tabletLanIp == null ? "" : tabletLanIp.trim();
        if (!ip.isEmpty() && !"127.0.0.1".equals(ip) && !ip.startsWith("未连接")) {
            return ip;
        }
        return "127.0.0.1";
    }

    static String shortTargetLabel(Arm64BuildWorkflow.BuildNode target) {
        if (!isRemote(target)) return "本机 UML";
        String name = target.name == null || target.name.trim().isEmpty() ? target.host : target.name.trim();
        if (name.length() > 14) name = name.substring(0, 14) + "…";
        return "远端: " + name;
    }

    static List<RemotePortSpec> parseRemotePortSpecs(String rawPorts, String remoteHost) {
        if (rawPorts == null || rawPorts.trim().isEmpty()) return Collections.emptyList();
        String host = remoteHost == null ? "" : remoteHost.trim();
        List<RemotePortSpec> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        for (String seg : rawPorts.split(",")) {
            String s = seg.trim();
            if (s.isEmpty()) continue;
            int arrow = s.indexOf("->");
            if (arrow > 0) {
                String left = s.substring(0, arrow).trim();
                String right = s.substring(arrow + 2).trim();
                int lastColon = left.lastIndexOf(':');
                String bindAddr = lastColon >= 0 ? left.substring(0, lastColon).trim() : "0.0.0.0";
                String pubStr = lastColon >= 0 ? left.substring(lastColon + 1).trim() : left;
                String[] rp = right.split("/");
                String cpStr = rp[0].trim();
                String proto = rp.length > 1 ? rp[1].trim().toLowerCase(Locale.ROOT) : "tcp";
                int pubPort = parsePortInt(pubStr);
                int cPort = parsePortInt(cpStr);
                if (pubPort <= 0 || cPort <= 0) continue;

                String cleanBind = bindAddr.replace("[", "").replace("]", "").trim();
                boolean lanOk = cleanBind.isEmpty()
                        || "0.0.0.0".equals(cleanBind)
                        || "::".equals(cleanBind)
                        || cleanBind.equals(host);
                String dedupKey = pubPort + "->" + cPort + "/" + proto + "@" + (lanOk ? "L" : "LO");
                if (!seen.add(dedupKey)) continue;
                out.add(new RemotePortSpec(pubPort, cPort, proto, lanOk, host));
            } else {
                String[] rp = s.split("/");
                int cPort = parsePortInt(rp[0].trim());
                String proto = rp.length > 1 ? rp[1].trim().toLowerCase(Locale.ROOT) : "tcp";
                if (cPort > 0 && seen.add("expose:" + cPort + "/" + proto)) {
                    out.add(new RemotePortSpec(0, cPort, proto, false, host));
                }
            }
        }
        return out;
    }

    private static int parsePortInt(String s) {
        if (s == null || s.isEmpty()) return 0;
        String clean = s.contains("-") ? s.substring(0, s.indexOf('-')) : s;
        try {
            int v = Integer.parseInt(clean.trim());
            return (v > 0 && v <= 65535) ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
