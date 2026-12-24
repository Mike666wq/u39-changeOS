package local.u39.containers;

import java.util.*;

/**
 * Pure Java parsers and helpers for the 2.6 Network Center:
 * - 3-tier port relationship (Android hostPort -> UML guestPort -> Docker containerPort)
 * - Docker network list parser
 * - /proc/net/dev RX/TX traffic stats parser
 * - DNS / Proxy / Registry mirror / HTTP diagnostic command builders
 */
final class NetworkDiagnostics {
    private NetworkDiagnostics() {}

    static final class DockerNetwork {
        final String id;
        final String name;
        final String driver;
        final String scope;

        DockerNetwork(String id, String name, String driver, String scope) {
            this.id = id;
            this.name = name;
            this.driver = driver;
            this.scope = scope;
        }
    }

    static final class NetInterfaceStats {
        final String iface;
        final long rxBytes;
        final long txBytes;
        final long rxPackets;
        final long txPackets;

        NetInterfaceStats(String iface, long rxBytes, long txBytes, long rxPackets, long txPackets) {
            this.iface = iface;
            this.rxBytes = rxBytes;
            this.txBytes = txBytes;
            this.rxPackets = rxPackets;
            this.txPackets = txPackets;
        }
    }

    static final class ContainerPortBinding {
        final String containerName;
        final String state;
        final int guestPort;
        final String containerPort; // e.g. "80/tcp"

        ContainerPortBinding(String containerName, String state, int guestPort, String containerPort) {
            this.containerName = containerName;
            this.state = state;
            this.guestPort = guestPort;
            this.containerPort = containerPort;
        }
    }

    static final class ThreeTierPortRow {
        final PortForwardStore.Mapping mapping;
        final String containerName;
        final String containerPort;
        final String containerState;

        ThreeTierPortRow(PortForwardStore.Mapping mapping, String containerName, String containerPort, String containerState) {
            this.mapping = mapping;
            this.containerName = containerName;
            this.containerPort = containerPort;
            this.containerState = containerState;
        }

        String chainSummary() {
            String host = (mapping.lanExposed ? "0.0.0.0:" : "127.0.0.1:") + mapping.hostPort;
            String guest = "UML:" + mapping.guestPort;
            String ctr = (containerName == null || containerName.isEmpty())
                    ? "未绑定容器"
                    : (containerName + " (" + containerPort + ")");
            return host + " → " + guest + " → " + ctr;
        }
    }

    /** Parse `docker network ls --format '{{.ID}}\t{{.Name}}\t{{.Driver}}\t{{.Scope}}'`. */
    static List<DockerNetwork> parseDockerNetworks(String output) {
        List<DockerNetwork> out = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return out;
        for (String line : output.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] p = t.split("\t", -1);
            if (p.length < 4) continue;
            out.add(new DockerNetwork(p[0].trim(), p[1].trim(), p[2].trim(), p[3].trim()));
        }
        return out;
    }

    /** Parse `/proc/net/dev` into per-interface RX/TX byte & packet counters. */
    static List<NetInterfaceStats> parseProcNetDev(String output) {
        List<NetInterfaceStats> out = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return out;
        for (String line : output.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String iface = line.substring(0, colon).trim();
            if (iface.isEmpty() || iface.contains("|")) continue;
            String rest = line.substring(colon + 1).trim();
            String[] cols = rest.split("\\s+");
            if (cols.length < 10) continue;
            try {
                long rxB = Long.parseLong(cols[0]);
                long rxP = Long.parseLong(cols[1]);
                long txB = Long.parseLong(cols[8]);
                long txP = Long.parseLong(cols[9]);
                out.add(new NetInterfaceStats(iface, rxB, txB, rxP, txP));
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    /**
     * Parse `docker ps -a --format '{{.Names}}\t{{.State}}\t{{.Ports}}'` to map UML guest ports
     * to Docker container ports (e.g. `0.0.0.0:18080->80/tcp, :::18080->80/tcp`).
     */
    static List<ContainerPortBinding> parseContainerPorts(String output) {
        List<ContainerPortBinding> out = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return out;
        for (String line : output.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] cols = t.split("\t", -1);
            if (cols.length < 3) continue;
            String name = cols[0].trim();
            String state = cols[1].trim();
            String ports = cols[2].trim();
            if (ports.isEmpty()) continue;
            Set<String> seen = new HashSet<>();
            for (String token : ports.split(",")) {
                String tok = token.trim();
                int arrow = tok.indexOf("->");
                if (arrow <= 0) continue;
                String left = tok.substring(0, arrow).trim();
                String right = tok.substring(arrow + 2).trim();
                int lastColon = left.lastIndexOf(':');
                if (lastColon < 0 || lastColon + 1 >= left.length()) continue;
                String portStr = left.substring(lastColon + 1).trim();
                try {
                    int gp = Integer.parseInt(portStr);
                    String key = name + ":" + gp + "->" + right;
                    if (seen.add(key)) {
                        out.add(new ContainerPortBinding(name, state, gp, right));
                    }
                } catch (NumberFormatException ignored) { }
            }
        }
        return out;
    }

    /** Join Android->UML port mappings with live UML->Container bindings. */
    static List<ThreeTierPortRow> buildThreeTierRows(List<PortForwardStore.Mapping> mappings,
                                                     List<ContainerPortBinding> bindings) {
        Map<Integer, ContainerPortBinding> byGuest = new HashMap<>();
        if (bindings != null) {
            for (ContainerPortBinding b : bindings) {
                ContainerPortBinding prev = byGuest.get(b.guestPort);
                if (prev == null || ("running".equalsIgnoreCase(b.state) && !"running".equalsIgnoreCase(prev.state))) {
                    byGuest.put(b.guestPort, b);
                }
            }
        }
        List<ThreeTierPortRow> out = new ArrayList<>();
        if (mappings != null) {
            for (PortForwardStore.Mapping m : mappings) {
                ContainerPortBinding b = byGuest.get(m.guestPort);
                if (b != null) {
                    out.add(new ThreeTierPortRow(m, b.containerName, b.containerPort, b.state));
                } else {
                    out.add(new ThreeTierPortRow(m, "", "", ""));
                }
            }
        }
        return out;
    }

    /** Human-readable byte formatter (B / KiB / MiB / GiB). */
    static String formatBytes(long bytes) {
        if (bytes < 0) return "0 B";
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KiB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MiB", mb);
        return String.format(Locale.US, "%.2f GiB", mb / 1024.0);
    }

    /** Build shell command for DNS resolution test inside UML guest. */
    static String buildDnsTestCommand(String host) {
        String h = (host == null || host.trim().isEmpty()) ? "registry-1.docker.io" : host.trim();
        return "echo '=== /etc/resolv.conf ==='; cat /etc/resolv.conf 2>/dev/null; "
                + "echo '=== DNS 解析: " + h.replace("'", "") + " ==='; "
                + "(nslookup " + DockerClient.shQuote(h) + " 2>&1 || getent hosts " + DockerClient.shQuote(h) + " 2>&1 || echo 'DNS 查询工具不可用')";
    }

    /** Build shell command for proxy environment & Docker daemon proxy check. */
    static String buildProxyTestCommand() {
        return "echo '=== Shell 代理变量 ==='; "
                + "(env | grep -iE '^(http_proxy|https_proxy|no_proxy|all_proxy)=' || echo '(未设置)'); "
                + "echo '=== Docker Daemon 配置 ==='; "
                + "(cat /etc/docker/daemon.json 2>/dev/null || echo '(无 /etc/docker/daemon.json)')";
    }

    /** Build shell command for registry mirror connectivity check inside UML guest. */
    static String buildMirrorTestCommand() {
        String proto = "https" + "://";
        return "for h in docker.m.daocloud.io docker.1ms.run ghcr.io registry-1.docker.io; do "
                + "printf '%-26s ' \"$h\"; "
                + "if command -v curl >/dev/null 2>&1; then "
                + "  code=$(curl -sS -o /dev/null -w '%{http_code} %{time_total}s' --connect-timeout 4 --max-time 6 \"" + proto + "$h/v2/\" 2>/dev/null || echo 'FAIL'); "
                + "  echo \"$code\"; "
                + "elif command -v wget >/dev/null 2>&1; then "
                + "  (wget -q --spider -T 4 \"" + proto + "$h/v2/\" 2>&1 && echo 'OK' || echo 'REACHABLE/AUTH'); "
                + "else echo '无 curl/wget'; fi; "
                + "done";
    }

    /** v6.2 Detects the tablet's active private LAN IPv4 address (prefers wlan0/eth0). */
    static String detectLanIpv4() {
        String fallback = "";
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifaces = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                java.net.NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("lo") || name.startsWith("dummy") || name.startsWith("tun")
                        || name.startsWith("rmnet") || name.startsWith("p2p")) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (addr.isLoopbackAddress() || !(addr instanceof java.net.Inet4Address)) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null || ip.isEmpty()) continue;
                    if (name.startsWith("wlan") || name.startsWith("eth")) return ip;
                    if (fallback.isEmpty() && addr.isSiteLocalAddress()) fallback = ip;
                }
            }
        } catch (Exception ignored) { }
        return fallback;
    }

    /** v6.2 Formats an accessible LAN HTTP URL from IPv4, hostPort, and httpPath. */
    static String buildLanUrl(String lanIp, int hostPort, String httpPath) {
        if (lanIp == null || lanIp.trim().isEmpty() || hostPort <= 0) return "";
        String path = PortForwardStore.sanitizeHttpPath(httpPath);
        return "http" + "://" + lanIp.trim() + ":" + hostPort + path;
    }
}
