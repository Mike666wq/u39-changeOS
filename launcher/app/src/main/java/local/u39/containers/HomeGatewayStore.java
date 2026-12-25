package local.u39.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * v11.0.0 Pure-Java Home Gateway Configuration Store, EasyTier CLI Parser & Command Builder.
 * Zero Android dependencies for host JVM unit testing.
 * NOTE: {@code networkSecret} is NEVER stored in {@code home_gateway.tsv} — it is encrypted separately
 * in SharedPreferences via AndroidKeyStore AES-256-GCM by HomeGatewayManager.
 */
final class HomeGatewayStore {
    static final String FILE_NAME = "home_gateway.tsv";
    static final String DEFAULT_RPC_PORTAL = "127.0.0.1:15889";
    static final String DEFAULT_RPC_BIND = "0.0.0.0:15889";
    static final String DEFAULT_RPC_WHITELIST = "127.0.0.1,::1";
    static final String VPN_TUN_IP = "198.19.0.2";
    static final int VPN_TUN_PREFIX = 30;
    static final String VPN_DNS_IP = "198.19.0.1";
    static final String VPN_MAPDNS_NET = "198.19.64.0";
    static final String VPN_MAPDNS_MASK = "255.255.192.0";
    static final int VPN_MTU = 1360;
    private static final Pattern SECRET_FLAG_PAT = Pattern.compile("(--network-secret[=\\s]+)([^\\s\"']+)");
    private static final Pattern SECRET_KV_PAT = Pattern.compile("(?i)(network_secret\\s*=\\s*[\"']?)([^\\s\"']+)");
    private static final Pattern SECRET_RUST_PAT = Pattern.compile("(?i)(network_secret\\s*:\\s*Some\\(\")([^\"]+)(\")");

    enum Mode {
        EASYTIER_VPN("整机透明 VPN", "免 Root 接管平板全部 App 与 DNS，按 Mint Mihomo 规则自动分流"),
        EASYTIER_NOTUN("仅本地代理", "不占系统 VPN 槽位，仅开本地 7897 / 8080 / 10808 供小 A、SSH、UML 或手动代理"),
        SSH_TUNNEL("SSH 跳板兜底", "EasyTier 端口被封时，经公网 cloud-shouer:22 转发 Mint 代理与 PAC");

        final String label;
        final String summary;

        Mode(String label, String summary) {
            this.label = label;
            this.summary = summary;
        }

        static Mode fromName(String raw) {
            if (raw == null) return EASYTIER_VPN;
            String s = raw.trim().toUpperCase(Locale.ROOT);
            if ("EASYTIER_ROOT_TUN".equals(s)) return EASYTIER_VPN;
            for (Mode m : values()) {
                if (m.name().equals(s)) return m;
            }
            return EASYTIER_VPN;
        }
    }

    static String buildHevTunnelConfig(int mtu, int socksPort) {
        int m = mtu > 0 ? mtu : VPN_MTU;
        int sp = clampPort(socksPort, 7897);
        return "misc:\n"
                + "  task-stack-size: 81920\n"
                + "tunnel:\n"
                + "  mtu: " + m + "\n"
                + "  icmp: 'reply'\n"
                + "socks5:\n"
                + "  port: " + sp + "\n"
                + "  address: '127.0.0.1'\n"
                + "  udp: 'udp'\n"
                + "mapdns:\n"
                + "  address: " + VPN_DNS_IP + "\n"
                + "  port: 53\n"
                + "  network: " + VPN_MAPDNS_NET + "\n"
                + "  netmask: " + VPN_MAPDNS_MASK + "\n"
                + "  cache-size: 10000\n";
    }

    static final class Config {
        final Mode mode;
        final String networkName;
        final String peers; // comma-separated URIs
        final String localVirtualIp;
        final String hostname;
        final String gatewayLanIp;
        final String gatewayEtIp;
        final int mihomoPort;
        final int pacPort;
        final int localSocksPort;
        final boolean enableExitNode;
        final String relayNodeId;
        final boolean autoProxyXiaoA;
        final boolean autoProxyUml;

        Config(Mode mode, String networkName, String peers, String localVirtualIp, String hostname,
               String gatewayLanIp, String gatewayEtIp, int mihomoPort, int pacPort, int localSocksPort,
               boolean enableExitNode, String relayNodeId, boolean autoProxyXiaoA, boolean autoProxyUml) {
            this.mode = mode == null ? Mode.EASYTIER_NOTUN : mode;
            this.networkName = nonBlank(networkName, "bbben.xyz-62444");
            this.peers = nonBlank(peers, "tcp://bbben.xyz:11010,udp://bbben.xyz:11010");
            this.localVirtualIp = nonBlank(localVirtualIp, "10.144.144.14/24");
            this.hostname = nonBlank(hostname, "u39-tablet");
            this.gatewayLanIp = nonBlank(gatewayLanIp, "192.168.31.60");
            this.gatewayEtIp = nonBlank(gatewayEtIp, "10.144.144.13");
            this.mihomoPort = clampPort(mihomoPort, 7897);
            this.pacPort = clampPort(pacPort, 8080);
            this.localSocksPort = clampPort(localSocksPort, 10808);
            this.enableExitNode = enableExitNode;
            this.relayNodeId = relayNodeId == null ? "" : relayNodeId.trim();
            this.autoProxyXiaoA = autoProxyXiaoA;
            this.autoProxyUml = autoProxyUml;
        }

        static Config defaults() {
            return new Config(
                    Mode.EASYTIER_VPN,
                    "bbben.xyz-62444",
                    "tcp://bbben.xyz:11010,udp://bbben.xyz:11010",
                    "10.144.144.14/24",
                    "u39-tablet",
                    "192.168.31.60",
                    "10.144.144.13",
                    7897,
                    8080,
                    10808,
                    true,
                    "",
                    true,
                    true);
        }

        List<String> peerList() {
            List<String> out = new ArrayList<>();
            for (String p : peers.split("[,\\s]+")) {
                String t = p.trim();
                if (!t.isEmpty()) out.add(t);
            }
            return out;
        }

        String bareVirtualIp() {
            int idx = localVirtualIp.indexOf('/');
            return idx > 0 ? localVirtualIp.substring(0, idx).trim() : localVirtualIp.trim();
        }
    }

    static final class MeshPeer {
        final String ipv4;
        final String hostname;
        final String cost;   // Local | p2p | relay
        final String latencyMs;
        final String loss;
        final String rx;
        final String tx;
        final String tunnel;
        final String nat;
        final String version;

        MeshPeer(String ipv4, String hostname, String cost, String latencyMs, String loss,
                 String rx, String tx, String tunnel, String nat, String version) {
            this.ipv4 = safe(ipv4);
            this.hostname = safe(hostname);
            this.cost = safe(cost);
            this.latencyMs = safe(latencyMs);
            this.loss = safe(loss);
            this.rx = safe(rx);
            this.tx = safe(tx);
            this.tunnel = safe(tunnel);
            this.nat = safe(nat);
            this.version = safe(version);
        }

        boolean isLocal() { return "Local".equalsIgnoreCase(cost); }
        boolean isP2p() { return "p2p".equalsIgnoreCase(cost); }
    }

    static final class MeshNode {
        final String virtualIp;
        final String hostname;
        final String proxyCidrs;
        final String stunType;

        MeshNode(String virtualIp, String hostname, String proxyCidrs, String stunType) {
            this.virtualIp = safe(virtualIp);
            this.hostname = safe(hostname);
            this.proxyCidrs = safe(proxyCidrs);
            this.stunType = safe(stunType);
        }
    }

    private final File file;

    HomeGatewayStore(File homeDir) {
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
                if (p.length < 13) continue;
                return new Config(
                        Mode.fromName(p[0]),
                        p[1], p[2], p[3], p[4], p[5], p[6],
                        parseInt(p[7], 7897),
                        parseInt(p[8], 8080),
                        parseInt(p[9], 10808),
                        "1".equals(p[10].trim()) || "true".equalsIgnoreCase(p[10].trim()),
                        p[11],
                        "1".equals(p[12].trim()) || "true".equalsIgnoreCase(p[12].trim()),
                        p.length >= 14 ? ("1".equals(p[13].trim()) || "true".equalsIgnoreCase(p[13].trim())) : true
                );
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
        String row = c.mode.name() + "\t"
                + cleanField(c.networkName) + "\t"
                + cleanField(c.peers) + "\t"
                + cleanField(c.localVirtualIp) + "\t"
                + cleanField(c.hostname) + "\t"
                + cleanField(c.gatewayLanIp) + "\t"
                + cleanField(c.gatewayEtIp) + "\t"
                + c.mihomoPort + "\t"
                + c.pacPort + "\t"
                + c.localSocksPort + "\t"
                + (c.enableExitNode ? "1" : "0") + "\t"
                + cleanField(c.relayNodeId) + "\t"
                + (c.autoProxyXiaoA ? "1" : "0") + "\t"
                + (c.autoProxyUml ? "1" : "0") + "\n";
        try (Writer w = new OutputStreamWriter(new FileOutputStream(file, false), StandardCharsets.UTF_8)) {
            w.write("# u39 home_gateway.tsv v1 (secret stored in AndroidKeyStore)\n");
            w.write(row);
        }
    }

    private static final Pattern IPV4_LITERAL_PAT = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    static boolean isIpLiteral(String host) {
        if (host == null) return false;
        String h = host.trim();
        return h.isEmpty() || IPV4_LITERAL_PAT.matcher(h).matches() || (h.startsWith("[") && h.endsWith("]"));
    }

    static String extractUriHost(String uri) {
        if (uri == null || uri.trim().isEmpty()) return "";
        try {
            URI u = URI.create(uri.trim());
            String h = u.getHost();
            return h == null ? "" : h.trim();
        } catch (Exception e) {
            return "";
        }
    }

    static String replaceUriHost(String uri, String ip) {
        if (uri == null || uri.trim().isEmpty() || ip == null || ip.trim().isEmpty()) return uri == null ? "" : uri.trim();
        String trimmed = uri.trim();
        try {
            URI u = URI.create(trimmed);
            String scheme = u.getScheme();
            String host = u.getHost();
            if (scheme == null || host == null || isIpLiteral(host)) return trimmed;
            int port = u.getPort();
            String path = u.getRawPath();
            StringBuilder sb = new StringBuilder();
            sb.append(scheme).append("://").append(ip.trim());
            if (port > 0) sb.append(':').append(port);
            if (path != null && !path.isEmpty()) sb.append(path);
            return sb.toString();
        } catch (Exception e) {
            return trimmed;
        }
    }

    static List<String> buildEffectivePeers(Config cfg, boolean isHomeLan, Map<String, String> resolvedHosts) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (isHomeLan && cfg.gatewayLanIp != null && !cfg.gatewayLanIp.trim().isEmpty()) {
            String gw = cfg.gatewayLanIp.trim();
            out.add("tcp://" + gw + ":11010");
            out.add("udp://" + gw + ":11010");
        }
        for (String peer : cfg.peerList()) {
            String host = extractUriHost(peer);
            String ip = (resolvedHosts != null && !host.isEmpty()) ? resolvedHosts.get(host) : null;
            if (ip != null && !ip.trim().isEmpty()) {
                out.add(replaceUriHost(peer, ip));
            } else {
                out.add(peer);
            }
        }
        return new ArrayList<>(out);
    }

    static List<String> buildNotunArgs(String binPath, Config cfg, String secret, String rpcBind) {
        return buildNotunArgs(binPath, cfg, secret, rpcBind, cfg.peerList(), Collections.emptyList(), "");
    }

    static List<String> buildNotunArgs(String binPath, Config cfg, String secret, String rpcBind,
                                       List<String> effectivePeers, List<String> stunServers) {
        return buildNotunArgs(binPath, cfg, secret, rpcBind, effectivePeers, stunServers, "");
    }

    static List<String> buildNotunArgs(String binPath, Config cfg, String secret, String rpcBind,
                                       List<String> effectivePeers, List<String> stunServers,
                                       String machineId) {
        List<String> cmd = new ArrayList<>();
        cmd.add(binPath);
        cmd.add("--console-log-level");
        cmd.add("warn");
        cmd.add("--no-tun");
        cmd.add("--bind-device");
        cmd.add("false");
        cmd.add("--ipv4");
        cmd.add(cfg.localVirtualIp);
        cmd.add("--hostname");
        cmd.add(cfg.hostname);
        if (machineId != null && !machineId.trim().isEmpty()) {
            cmd.add("--machine-id");
            cmd.add(machineId.trim());
        }
        cmd.add("--network-name");
        cmd.add(cfg.networkName);
        if (secret != null && !secret.isEmpty()) {
            cmd.add("--network-secret");
            cmd.add(secret);
        }
        List<String> peers = (effectivePeers != null && !effectivePeers.isEmpty()) ? effectivePeers : cfg.peerList();
        for (String peer : peers) {
            cmd.add("-p");
            cmd.add(peer);
        }
        if (stunServers != null && !stunServers.isEmpty()) {
            cmd.add("--stun-servers");
            for (String s : stunServers) {
                if (s != null && !s.trim().isEmpty()) cmd.add(s.trim());
            }
        }
        cmd.add("--port-forward");
        cmd.add("tcp://0.0.0.0:" + cfg.mihomoPort + "/" + cfg.gatewayEtIp + ":" + cfg.mihomoPort);
        cmd.add("--port-forward");
        cmd.add("tcp://0.0.0.0:" + cfg.pacPort + "/" + cfg.gatewayEtIp + ":" + cfg.pacPort);
        cmd.add("--socks5");
        cmd.add(String.valueOf(cfg.localSocksPort));
        cmd.add("--rpc-portal");
        cmd.add(nonBlank(rpcBind, DEFAULT_RPC_BIND));
        cmd.add("--rpc-portal-whitelist");
        cmd.add(DEFAULT_RPC_WHITELIST);
        return cmd;
    }

    static List<MeshPeer> parseEasyTierPeerTable(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        List<MeshPeer> out = new ArrayList<>();
        for (String ln : raw.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String t = ln.trim();
            if (!t.startsWith("|")) continue;
            String[] cols = splitMarkdownRow(t);
            if (cols.length < 4) continue;
            String c0 = cols[0];
            if (c0.isEmpty() || c0.startsWith("-") || "ipv4".equalsIgnoreCase(c0)) continue;
            out.add(new MeshPeer(
                    col(cols, 0), col(cols, 1), col(cols, 2), col(cols, 3), col(cols, 4),
                    col(cols, 5), col(cols, 6), col(cols, 7), col(cols, 8), col(cols, 9)));
        }
        return out;
    }

    static MeshNode parseEasyTierNodeTable(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String vip = "", host = "", cidrs = "", stun = "";
        for (String ln : raw.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String t = ln.trim();
            if (!t.startsWith("|")) continue;
            String[] cols = splitMarkdownRow(t);
            if (cols.length < 2) continue;
            String k = cols[0].toLowerCase(Locale.ROOT);
            String v = cols[1];
            if (k.startsWith("virtual ip")) vip = v;
            else if ("hostname".equals(k)) host = v;
            else if (k.startsWith("proxy cidr")) cidrs = v;
            else if (k.contains("stun type")) stun = v;
        }
        if (vip.isEmpty() && host.isEmpty()) return null;
        return new MeshNode(vip, host, cidrs, stun);
    }

    static String redactSecrets(String line) {
        if (line == null || line.isEmpty()) return "";
        String s = SECRET_FLAG_PAT.matcher(line).replaceAll("$1<REDACTED>");
        s = SECRET_KV_PAT.matcher(s).replaceAll("$1<REDACTED>");
        s = SECRET_RUST_PAT.matcher(s).replaceAll("$1<REDACTED>$3");
        return s;
    }

    static boolean isSameIpv4Slash24(String a, String b) {
        String[] pa = parseIpv4Octets(a);
        String[] pb = parseIpv4Octets(b);
        if (pa == null || pb == null) return false;
        return pa[0].equals(pb[0]) && pa[1].equals(pb[1]) && pa[2].equals(pb[2]);
    }

    private static String[] parseIpv4Octets(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash).trim();
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        String[] norm = new String[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i].trim();
            if (p.isEmpty() || p.length() > 3) return null;
            int v;
            try {
                v = Integer.parseInt(p);
            } catch (NumberFormatException e) {
                return null;
            }
            if (v < 0 || v > 255) return null;
            norm[i] = String.valueOf(v);
        }
        return norm;
    }

    static boolean isLoopbackOrEmulatorHost(String host) {
        if (host == null) return true;
        String h = host.trim().toLowerCase(Locale.ROOT);
        return h.isEmpty()
                || "127.0.0.1".equals(h)
                || "localhost".equals(h)
                || "::1".equals(h)
                || "[::1]".equals(h)
                || "10.0.2.2".equals(h)
                || "0.0.0.0".equals(h);
    }

    static boolean shouldProxyUrl(String url, String gatewayLanIp, boolean isAway, boolean proxyActive) {
        if (!proxyActive || !isAway || url == null || url.trim().isEmpty()) return false;
        try {
            URI u = URI.create(url.trim());
            String host = u.getHost();
            if (host == null || host.trim().isEmpty()) return false;
            return !isLoopbackOrEmulatorHost(host);
        } catch (Exception e) {
            return false;
        }
    }

    private static String[] splitMarkdownRow(String row) {
        String s = row;
        if (s.startsWith("|")) s = s.substring(1);
        if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
        String[] parts = s.split("\\|", -1);
        for (int i = 0; i < parts.length; i++) parts[i] = parts[i].trim();
        return parts;
    }

    private static String col(String[] arr, int i) {
        return (i >= 0 && i < arr.length) ? arr[i] : "";
    }

    private static String shQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    private static String cleanField(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    private static String nonBlank(String s, String def) {
        return (s == null || s.trim().isEmpty()) ? def : s.trim();
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static int clampPort(int v, int def) {
        return (v >= 1024 && v <= 65535 && v != PortForwardStore.RESERVED_GUEST_PTY) ? v : def;
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
