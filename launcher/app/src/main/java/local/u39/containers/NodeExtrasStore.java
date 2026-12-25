package local.u39.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * v7.6.0 Pure-Java sidecar store for per-node optional metadata (WoL MAC/broadcast,
 * SSH ProxyJump target node, alternate host/port) kept in {@code <home>/node_extras.tsv}
 * so {@code build_nodes.tsv} remains 100% backwards-compatible.
 * Also includes a pure-Java UDP Wake-on-LAN Magic Packet sender that runs on the
 * Android host even when the UML guest VM is stopped.
 */
final class NodeExtrasStore {
    static final String FILE_NAME = "node_extras.tsv";
    static final int DEFAULT_WOL_PORT = 9;
    static final int DEFAULT_WOL_REPEATS = 3;

    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.:-]{0,126}[A-Za-z0-9])?$");
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    private final File file;

    NodeExtrasStore(File homeDir) {
        this.file = new File(homeDir, FILE_NAME);
    }

    static final class NodeExtras {
        final String nodeId;
        final String wolMac;
        final String wolBroadcastIp;
        final String jumpNodeId;
        final String alterHost;
        final int alterPort;
        final boolean autoPoll;

        NodeExtras(String nodeId, String wolMac, String wolBroadcastIp,
                   String jumpNodeId, String alterHost, int alterPort) {
            this(nodeId, wolMac, wolBroadcastIp, jumpNodeId, alterHost, alterPort, true);
        }

        NodeExtras(String nodeId, String wolMac, String wolBroadcastIp,
                   String jumpNodeId, String alterHost, int alterPort, boolean autoPoll) {
            this.nodeId = nodeId == null ? "" : nodeId;
            this.wolMac = wolMac == null ? "" : wolMac;
            this.wolBroadcastIp = wolBroadcastIp == null ? "" : wolBroadcastIp;
            this.jumpNodeId = jumpNodeId == null ? "" : jumpNodeId;
            this.alterHost = alterHost == null ? "" : alterHost;
            this.alterPort = alterPort;
            this.autoPoll = autoPoll;
        }

        static NodeExtras empty(String nodeId) {
            return new NodeExtras(nodeId, "", "", "", "", 0, true);
        }

        boolean hasWol() {
            return !wolMac.isEmpty();
        }

        boolean hasJump() {
            return !jumpNodeId.isEmpty();
        }

        boolean hasAlter() {
            return !alterHost.isEmpty();
        }

        int effectiveAlterPort(int fallbackPort) {
            return (alterPort >= 1 && alterPort <= 65535) ? alterPort : fallbackPort;
        }
    }

    synchronized Map<String, NodeExtras> loadAll() {
        if (!file.isFile()) return Collections.emptyMap();
        Map<String, NodeExtras> out = new LinkedHashMap<>();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 4) continue;
                String id = p[0].trim();
                if (id.isEmpty()) continue;
                String mac = p[1].trim();
                String bcast = p[2].trim();
                String jumpId = p[3].trim();
                String altHost = p.length >= 5 ? p[4].trim() : "";
                int altPort = 0;
                if (p.length >= 6 && !p[5].trim().isEmpty()) {
                    try { altPort = Integer.parseInt(p[5].trim()); } catch (NumberFormatException ignored) { }
                }
                boolean autoPoll = true;
                if (p.length >= 7 && !p[6].trim().isEmpty()) {
                    String ap = p[6].trim();
                    autoPoll = !"0".equals(ap) && !"false".equalsIgnoreCase(ap);
                }
                if (jumpId.equals(id)) jumpId = "";
                out.put(id, new NodeExtras(id, mac, bcast, jumpId, altHost, altPort, autoPoll));
            }
        } catch (IOException ignored) {
            return Collections.emptyMap();
        }
        return out;
    }

    synchronized NodeExtras get(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return NodeExtras.empty("");
        String id = nodeId.trim();
        NodeExtras found = loadAll().get(id);
        return found != null ? found : NodeExtras.empty(id);
    }

    synchronized NodeExtras save(String nodeId, String wolMac, String wolBroadcastIp,
                                 String jumpNodeId, String alterHost, int alterPort) throws IOException {
        return save(nodeId, wolMac, wolBroadcastIp, jumpNodeId, alterHost, alterPort, true);
    }

    synchronized NodeExtras save(String nodeId, String wolMac, String wolBroadcastIp,
                                 String jumpNodeId, String alterHost, int alterPort,
                                 boolean autoPoll) throws IOException {
        if (nodeId == null || !SAFE_ID.matcher(nodeId.trim()).matches()) {
            throw new IllegalArgumentException("节点 ID 无效");
        }
        String id = nodeId.trim();
        String normMac = "";
        if (wolMac != null && !wolMac.trim().isEmpty()) {
            normMac = normalizeMac(wolMac);
        }
        String bcast = wolBroadcastIp == null ? "" : wolBroadcastIp.trim();
        if (!bcast.isEmpty() && !isValidIpv4(bcast)) {
            throw new IllegalArgumentException("WoL 广播地址必须是合法 IPv4（例如 192.168.31.255）");
        }
        String jump = jumpNodeId == null ? "" : jumpNodeId.trim();
        if (!jump.isEmpty()) {
            if (jump.equals(id)) {
                throw new IllegalArgumentException("跳板机不能指向节点自身");
            }
            if (!SAFE_ID.matcher(jump).matches()) {
                throw new IllegalArgumentException("跳板机节点 ID 无效");
            }
        }
        String aHost = alterHost == null ? "" : alterHost.trim();
        if (!aHost.isEmpty() && !SAFE_HOST.matcher(aHost).matches()) {
            throw new IllegalArgumentException("备用主机地址格式无效");
        }
        int aPort = (alterPort >= 1 && alterPort <= 65535) ? alterPort : 0;

        Map<String, NodeExtras> map = new LinkedHashMap<>(loadAll());
        NodeExtras entry = new NodeExtras(id, normMac, bcast, jump, aHost, aPort, autoPoll);
        if (normMac.isEmpty() && bcast.isEmpty() && jump.isEmpty() && aHost.isEmpty() && aPort == 0 && autoPoll) {
            map.remove(id);
        } else {
            map.put(id, entry);
        }
        persist(map);
        return entry;
    }

    synchronized NodeExtras setAutoPoll(String nodeId, boolean enabled) throws IOException {
        NodeExtras cur = get(nodeId);
        return save(nodeId, cur.wolMac, cur.wolBroadcastIp, cur.jumpNodeId,
                cur.alterHost, cur.alterPort, enabled);
    }

    synchronized void delete(String nodeId) throws IOException {
        if (nodeId == null || nodeId.trim().isEmpty()) return;
        Map<String, NodeExtras> map = new LinkedHashMap<>(loadAll());
        if (map.remove(nodeId.trim()) != null) {
            persist(map);
        }
    }

    synchronized void clearJumpReferencesTo(String deletedNodeId) throws IOException {
        if (deletedNodeId == null || deletedNodeId.trim().isEmpty()) return;
        String target = deletedNodeId.trim();
        Map<String, NodeExtras> map = new LinkedHashMap<>(loadAll());
        boolean changed = false;
        for (Map.Entry<String, NodeExtras> en : new LinkedHashMap<>(map).entrySet()) {
            NodeExtras ex = en.getValue();
            if (target.equals(ex.jumpNodeId)) {
                changed = true;
                if (ex.wolMac.isEmpty() && ex.wolBroadcastIp.isEmpty() && ex.alterHost.isEmpty() && ex.alterPort == 0 && ex.autoPoll) {
                    map.remove(en.getKey());
                } else {
                    map.put(en.getKey(), new NodeExtras(ex.nodeId, ex.wolMac, ex.wolBroadcastIp, "", ex.alterHost, ex.alterPort, ex.autoPoll));
                }
            }
        }
        if (changed) persist(map);
    }

    private void persist(Map<String, NodeExtras> map) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建目录: " + parent);
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write("# nodeId\twolMac\twolBroadcastIp\tjumpNodeId\talterHost\talterPort\tautoPoll\n");
            for (NodeExtras e : map.values()) {
                w.write(cleanField(e.nodeId));
                w.write('\t');
                w.write(cleanField(e.wolMac));
                w.write('\t');
                w.write(cleanField(e.wolBroadcastIp));
                w.write('\t');
                w.write(cleanField(e.jumpNodeId));
                w.write('\t');
                w.write(cleanField(e.alterHost));
                w.write('\t');
                w.write(String.valueOf(e.alterPort));
                w.write('\t');
                w.write(e.autoPoll ? "1" : "0");
                w.write('\n');
            }
        }
        if (!tmp.renameTo(file)) {
            if (file.exists() && !file.delete()) {
                // fall through and try rename again
            }
            if (!tmp.renameTo(file)) {
                tmp.delete();
                throw new IOException("原子写入 node_extras.tsv 失败");
            }
        }
    }

    private static String cleanField(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    // =========================================================================
    // WAKE-ON-LAN (PURE JAVA UDP MAGIC PACKET)
    // =========================================================================

    static String normalizeMac(String raw) {
        if (raw == null) throw new IllegalArgumentException("MAC 地址不能为空");
        String cleaned = raw.trim().replace(":", "").replace("-", "").replace(".", "");
        if (!cleaned.matches("[0-9A-Fa-f]{12}")) {
            throw new IllegalArgumentException("MAC 地址格式无效（需 12 位十六进制，如 AA:BB:CC:DD:EE:FF）");
        }
        String upper = cleaned.toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            sb.append(upper, i, i + 2);
        }
        return sb.toString();
    }

    static boolean isValidMac(String raw) {
        try {
            normalizeMac(raw);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static byte[] buildMagicPacket(String mac) {
        String norm = normalizeMac(mac);
        String hex = norm.replace(":", "");
        byte[] macBytes = new byte[6];
        for (int i = 0; i < 6; i++) {
            macBytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        byte[] packet = new byte[102]; // 6 x 0xFF + 16 x 6-byte MAC
        for (int i = 0; i < 6; i++) {
            packet[i] = (byte) 0xFF;
        }
        for (int rep = 0; rep < 16; rep++) {
            System.arraycopy(macBytes, 0, packet, 6 + rep * 6, 6);
        }
        return packet;
    }

    static String deriveBroadcastIp(String hostOrLanIp) {
        if (hostOrLanIp == null || hostOrLanIp.trim().isEmpty()) return "255.255.255.255";
        String prefix = LanClusterManager.deriveLanPrefix(hostOrLanIp.trim());
        return prefix.isEmpty() ? "255.255.255.255" : (prefix + "255");
    }

    static boolean isValidIpv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) return false;
        try {
            for (String pt : parts) {
                if (!pt.matches("[0-9]{1,3}")) return false;
                int v = Integer.parseInt(pt);
                if (v < 0 || v > 255) return false;
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static void sendWakeOnLan(String mac, String broadcastIp, int port, int repeats) throws IOException {
        byte[] payload = buildMagicPacket(mac);
        String bcast = (broadcastIp == null || broadcastIp.trim().isEmpty())
                ? "255.255.255.255" : broadcastIp.trim();
        if (!isValidIpv4(bcast)) {
            throw new IllegalArgumentException("无效广播 IP: " + bcast);
        }
        int safePort = (port >= 1 && port <= 65535) ? port : DEFAULT_WOL_PORT;
        int safeRepeats = Math.max(1, Math.min(5, repeats));
        InetAddress addr = InetAddress.getByName(bcast);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            DatagramPacket pkt = new DatagramPacket(payload, payload.length, addr, safePort);
            for (int i = 0; i < safeRepeats; i++) {
                socket.send(pkt);
            }
        }
    }
}
