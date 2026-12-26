package local.u39.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * v11.5.0 Pure-Java Lab (测试场) Persistence & Batch Import Engine.
 *
 * Strictly isolated from production cluster (build_nodes.tsv / RemoteClusterUi / ClusterTargetSwitcherDrawer):
 * - Environments are persisted in <home>/lab_environments.tsv
 * - Lab hosts are persisted in <home>/lab_hosts.tsv
 * - All LabHost IDs carry a mandatory "lab:" prefix so SshCredentialVault & NativeSshManager never collide.
 * - Zero android.* or org.json.* dependencies for direct host JVM unit testing.
 */
final class LabStore {

    static final String LAB_ID_PREFIX = "lab:";
    static final String ENV_FILE_NAME = "lab_environments.tsv";
    static final String HOST_FILE_NAME = "lab_hosts.tsv";
    static final int MAX_BATCH_IPS = 64;

    enum LabKind {
        K8S("Kubernetes"),
        K3S("K3s"),
        LINUX("Linux 实验"),
        MIXED("混合环境");

        final String label;
        LabKind(String label) { this.label = label; }

        static LabKind fromName(String raw) {
            if (raw == null || raw.trim().isEmpty()) return K8S;
            String k = raw.trim().toUpperCase(Locale.ROOT);
            for (LabKind v : values()) {
                if (v.name().equals(k)) return v;
            }
            return K8S;
        }
    }

    enum HostRole {
        CONTROL_PLANE("Control Plane"),
        WORKER("Worker"),
        ETCD("Etcd"),
        LB("LB / 代理"),
        HYPERVISOR("宿主机"),
        GENERIC("普通节点");

        final String label;
        HostRole(String label) { this.label = label; }

        static HostRole fromName(String raw) {
            if (raw == null || raw.trim().isEmpty()) return GENERIC;
            String k = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            if ("MASTER".equals(k) || "CP".equals(k) || "CONTROLPLANE".equals(k) || "CONTROL_PLANE".equals(k)) {
                return CONTROL_PLANE;
            }
            if ("NODE".equals(k) || "WORKER".equals(k)) return WORKER;
            if ("ETCD".equals(k)) return ETCD;
            if ("LB".equals(k) || "HAPROXY".equals(k) || "PROXY".equals(k) || "NGINX".equals(k)) return LB;
            if ("HYPERVISOR".equals(k) || "HOST".equals(k) || "KVM".equals(k) || "PVE".equals(k)) return HYPERVISOR;
            for (HostRole v : values()) {
                if (v.name().equals(k)) return v;
            }
            return GENERIC;
        }
    }

    static final class LabEnvironment {
        final String id;
        final String name;
        final LabKind kind;
        final String controlNodeId;
        final String notes;
        final boolean archived;
        final long createdAtMs;
        final long updatedAtMs;
        final String hypervisorNodeId;
        final LabHypervisorEngine.HypervisorType hypervisorType;

        LabEnvironment(String id, String name, LabKind kind, String controlNodeId,
                       String notes, boolean archived, long createdAtMs, long updatedAtMs) {
            this(id, name, kind, controlNodeId, notes, archived, createdAtMs, updatedAtMs,
                    "", LabHypervisorEngine.HypervisorType.NONE);
        }

        LabEnvironment(String id, String name, LabKind kind, String controlNodeId,
                       String notes, boolean archived, long createdAtMs, long updatedAtMs,
                       String hypervisorNodeId, LabHypervisorEngine.HypervisorType hypervisorType) {
            this.id = safeId(id, "env");
            this.name = (name == null || name.trim().isEmpty()) ? "未命名测试场" : name.trim();
            this.kind = kind == null ? LabKind.K8S : kind;
            this.controlNodeId = controlNodeId == null ? "" : controlNodeId.trim();
            this.notes = notes == null ? "" : notes;
            this.archived = archived;
            long now = System.currentTimeMillis();
            this.createdAtMs = createdAtMs > 0 ? createdAtMs : now;
            this.updatedAtMs = updatedAtMs > 0 ? updatedAtMs : this.createdAtMs;
            this.hypervisorNodeId = hypervisorNodeId == null ? "" : hypervisorNodeId.trim();
            this.hypervisorType = hypervisorType == null ? LabHypervisorEngine.HypervisorType.NONE : hypervisorType;
        }

        LabEnvironment withArchived(boolean arch) {
            return new LabEnvironment(id, name, kind, controlNodeId, notes, arch, createdAtMs, System.currentTimeMillis(),
                    hypervisorNodeId, hypervisorType);
        }

        LabEnvironment withControlNodeId(String ctrlId) {
            return new LabEnvironment(id, name, kind, ctrlId == null ? "" : ctrlId.trim(), notes, archived, createdAtMs, System.currentTimeMillis(),
                    hypervisorNodeId, hypervisorType);
        }

        LabEnvironment withNotes(String newNotes) {
            return new LabEnvironment(id, name, kind, controlNodeId, newNotes == null ? "" : newNotes, archived, createdAtMs, System.currentTimeMillis(),
                    hypervisorNodeId, hypervisorType);
        }

        LabEnvironment withHypervisor(String nodeId, LabHypervisorEngine.HypervisorType type) {
            return new LabEnvironment(id, name, kind, controlNodeId, notes, archived, createdAtMs, System.currentTimeMillis(),
                    nodeId == null ? "" : nodeId.trim(),
                    type == null ? LabHypervisorEngine.HypervisorType.NONE : type);
        }
    }

    static final class LabHost {
        final String id;
        final String envId;
        final String name;
        final String host;
        final int port;
        final String sshUser;
        final SshKeyVault.AuthMode authMode;
        final String keyId;
        final String jumpNodeId;
        final HostRole role;
        final String notes;

        LabHost(String id, String envId, String name, String host, int port, String sshUser,
                SshKeyVault.AuthMode authMode, String keyId, String jumpNodeId, HostRole role, String notes) {
            this.envId = safeId(envId, "env");
            this.host = host == null ? "" : host.trim();
            this.port = (port >= 1 && port <= 65535) ? port : 22;
            this.sshUser = (sshUser == null || sshUser.trim().isEmpty()) ? "root" : sshUser.trim();
            this.authMode = authMode == null ? SshKeyVault.AuthMode.PASSWORD : authMode;
            this.keyId = keyId == null ? "" : keyId.trim();
            this.jumpNodeId = jumpNodeId == null ? "" : jumpNodeId.trim();
            this.role = role == null ? HostRole.GENERIC : role;
            this.notes = notes == null ? "" : notes;
            this.name = (name == null || name.trim().isEmpty()) ? this.host : name.trim();
            this.id = ensureLabHostId(id, this.envId, this.name);
        }

        /** Dynamically creates a transient BuildNode for NativeSshManager / TerminalTabsUi (never persisted to build_nodes.tsv). */
        Arm64BuildWorkflow.BuildNode toBuildNode() {
            String keyPath = (authMode == SshKeyVault.AuthMode.KEYPAIR && !keyId.isEmpty()) ? keyId : "";
            return new Arm64BuildWorkflow.BuildNode(
                    id,
                    name,
                    Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                    host,
                    port,
                    sshUser,
                    keyPath,
                    "",
                    false,
                    "",
                    notes
            );
        }
    }

    private final File homeDir;
    private final File envFile;
    private final File hostFile;

    LabStore(File homeDir) {
        this.homeDir = homeDir;
        this.envFile = new File(homeDir, ENV_FILE_NAME);
        this.hostFile = new File(homeDir, HOST_FILE_NAME);
    }

    File envFile() { return envFile; }
    File hostFile() { return hostFile; }

    static String ensureLabHostId(String rawId, String envId, String hint) {
        String id = rawId == null ? "" : rawId.trim();
        if (id.startsWith(LAB_ID_PREFIX) && id.length() > LAB_ID_PREFIX.length()) {
            return id;
        }
        String e = safeId(envId, "env");
        String h = sanitizeSlug(id.isEmpty() ? hint : id);
        if (h.isEmpty()) {
            h = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        }
        return LAB_ID_PREFIX + e + ":" + h;
    }

    static String generateEnvId(String name) {
        String slug = sanitizeSlug(name);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        return slug.isEmpty() ? ("env-" + suffix) : (slug + "-" + suffix);
    }

    private static String safeId(String raw, String fallbackPrefix) {
        String s = raw == null ? "" : raw.trim();
        if (!s.isEmpty()) return s;
        return fallbackPrefix + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 6);
    }

    private static String sanitizeSlug(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length() && sb.length() < 24; i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else if (c == '.' || c == ' ') {
                sb.append('-');
            }
        }
        String res = sb.toString().replaceAll("-+", "-").replaceAll("^-|-$", "");
        return res;
    }

    // =========================================================================
    // ENVIRONMENT CRUD
    // =========================================================================

    synchronized List<LabEnvironment> listEnvironments(boolean includeArchived) {
        List<LabEnvironment> all = readEnvironments();
        if (includeArchived) return all;
        List<LabEnvironment> active = new ArrayList<>();
        for (LabEnvironment e : all) {
            if (!e.archived) active.add(e);
        }
        return active;
    }

    synchronized LabEnvironment getEnvironment(String envId) {
        if (envId == null || envId.trim().isEmpty()) return null;
        for (LabEnvironment e : readEnvironments()) {
            if (envId.equals(e.id)) return e;
        }
        return null;
    }

    synchronized LabEnvironment upsertEnvironment(LabEnvironment env) throws IOException {
        if (env == null) throw new IllegalArgumentException("测试场对象不能为空");
        List<LabEnvironment> list = readEnvironments();
        long now = System.currentTimeMillis();
        boolean replaced = false;
        LabEnvironment saved = env;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(env.id)) {
                LabEnvironment old = list.get(i);
                saved = new LabEnvironment(env.id, env.name, env.kind, env.controlNodeId,
                        env.notes, env.archived, old.createdAtMs, now,
                        env.hypervisorNodeId, env.hypervisorType);
                list.set(i, saved);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            saved = new LabEnvironment(env.id, env.name, env.kind, env.controlNodeId,
                    env.notes, env.archived, env.createdAtMs > 0 ? env.createdAtMs : now, now,
                    env.hypervisorNodeId, env.hypervisorType);
            list.add(saved);
        }
        writeEnvironments(list);
        return saved;
    }

    synchronized boolean setArchived(String envId, boolean archived) throws IOException {
        if (envId == null || envId.trim().isEmpty()) return false;
        List<LabEnvironment> list = readEnvironments();
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (envId.equals(list.get(i).id)) {
                list.set(i, list.get(i).withArchived(archived));
                found = true;
                break;
            }
        }
        if (found) writeEnvironments(list);
        return found;
    }

    /** Deletes an environment and cascades to delete all LabHosts belonging to it. */
    synchronized boolean deleteEnvironment(String envId) throws IOException {
        if (envId == null || envId.trim().isEmpty()) return false;
        List<LabEnvironment> envs = readEnvironments();
        boolean removed = false;
        for (int i = envs.size() - 1; i >= 0; i--) {
            if (envId.equals(envs.get(i).id)) {
                envs.remove(i);
                removed = true;
            }
        }
        if (removed) {
            writeEnvironments(envs);
            List<LabHost> hosts = readHosts();
            boolean hostsChanged = false;
            for (int i = hosts.size() - 1; i >= 0; i--) {
                if (envId.equals(hosts.get(i).envId)) {
                    hosts.remove(i);
                    hostsChanged = true;
                }
            }
            if (hostsChanged) writeHosts(hosts);
        }
        return removed;
    }

    // =========================================================================
    // HOST CRUD
    // =========================================================================

    synchronized List<LabHost> listHosts(String envId) {
        if (envId == null || envId.trim().isEmpty()) return Collections.emptyList();
        List<LabHost> out = new ArrayList<>();
        for (LabHost h : readHosts()) {
            if (envId.equals(h.envId)) out.add(h);
        }
        return out;
    }

    synchronized List<LabHost> listAllHosts() {
        return readHosts();
    }

    synchronized LabHost getHost(String hostId) {
        if (hostId == null || hostId.trim().isEmpty()) return null;
        for (LabHost h : readHosts()) {
            if (hostId.equals(h.id)) return h;
        }
        return null;
    }

    synchronized LabHost upsertHost(LabHost host) throws IOException {
        if (host == null) throw new IllegalArgumentException("节点对象不能为空");
        if (host.host.isEmpty()) throw new IllegalArgumentException("主机 IP / 域名不能为空");
        List<LabHost> list = readHosts();
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(host.id)) {
                list.set(i, host);
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(host);
        writeHosts(list);
        return host;
    }

    synchronized boolean deleteHost(String hostId) throws IOException {
        if (hostId == null || hostId.trim().isEmpty()) return false;
        List<LabHost> list = readHosts();
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (hostId.equals(list.get(i).id)) {
                list.remove(i);
                removed = true;
            }
        }
        if (removed) {
            writeHosts(list);
            // Clear controlNodeId if it pointed to the deleted host
            List<LabEnvironment> envs = readEnvironments();
            boolean envChanged = false;
            for (int i = 0; i < envs.size(); i++) {
                if (hostId.equals(envs.get(i).controlNodeId)) {
                    envs.set(i, envs.get(i).withControlNodeId(""));
                    envChanged = true;
                }
            }
            if (envChanged) writeEnvironments(envs);
        }
        return removed;
    }

    // =========================================================================
    // BATCH IMPORT PARSERS (PURE JAVA)
    // =========================================================================

    static boolean isValidIpv4(String ip) {
        if (ip == null) return false;
        String s = ip.trim();
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return false;
            for (int i = 0; i < p.length(); i++) {
                if (!Character.isDigit(p.charAt(i))) return false;
            }
            int v = Integer.parseInt(p);
            if (v < 0 || v > 255) return false;
        }
        return true;
    }

    /**
     * Parses IP range specs such as:
     * - "192.168.122.11-14"
     * - "192.168.122.11,12,13"
     * - "192.168.122.11, 192.168.122.15-17"
     * - "10.0.0.5"
     * Validates every generated IPv4 address and returns an ordered deduplicated list.
     */
    static List<String> parseIpRangeSpec(String ipSpec) {
        if (ipSpec == null || ipSpec.trim().isEmpty()) {
            throw new IllegalArgumentException("IP 地址或网段不能为空");
        }
        String[] rawTokens = ipSpec.replace('，', ',').replace(';', ',').split(",");
        Set<String> result = new LinkedHashSet<>();
        String currentPrefix = null; // e.g. "192.168.122."

        for (String rawTok : rawTokens) {
            String tok = rawTok.trim();
            if (tok.isEmpty()) continue;

            if (tok.contains("-")) {
                String[] rangeParts = tok.split("-", -1);
                if (rangeParts.length != 2) {
                    throw new IllegalArgumentException("非法 IP 范围格式: " + tok);
                }
                String left = rangeParts[0].trim();
                String right = rangeParts[1].trim();
                String prefix;
                int startOctet;
                int endOctet;

                if (isValidIpv4(left)) {
                    int lastDot = left.lastIndexOf('.');
                    prefix = left.substring(0, lastDot + 1);
                    startOctet = Integer.parseInt(left.substring(lastDot + 1));
                    currentPrefix = prefix;
                } else if (currentPrefix != null && isOctetNumber(left)) {
                    prefix = currentPrefix;
                    startOctet = Integer.parseInt(left);
                } else {
                    throw new IllegalArgumentException("起始 IP 非法: " + left);
                }

                if (isValidIpv4(right)) {
                    int lastDot = right.lastIndexOf('.');
                    String rightPrefix = right.substring(0, lastDot + 1);
                    if (!rightPrefix.equals(prefix)) {
                        throw new IllegalArgumentException("范围起止 IP 必须在同一 /24 网段内: " + tok);
                    }
                    endOctet = Integer.parseInt(right.substring(lastDot + 1));
                } else if (isOctetNumber(right)) {
                    endOctet = Integer.parseInt(right);
                } else {
                    throw new IllegalArgumentException("结束 IP 段非法: " + right);
                }

                if (startOctet > endOctet) {
                    throw new IllegalArgumentException("IP 范围起始值不能大于结束值: " + tok);
                }
                for (int o = startOctet; o <= endOctet; o++) {
                    String ip = prefix + o;
                    if (!isValidIpv4(ip)) throw new IllegalArgumentException("非法 IPv4: " + ip);
                    result.add(ip);
                    if (result.size() > MAX_BATCH_IPS) {
                        throw new IllegalArgumentException("单次批量导入最多支持 " + MAX_BATCH_IPS + " 台节点");
                    }
                }
            } else if (isValidIpv4(tok)) {
                int lastDot = tok.lastIndexOf('.');
                currentPrefix = tok.substring(0, lastDot + 1);
                result.add(tok);
            } else if (currentPrefix != null && isOctetNumber(tok)) {
                String ip = currentPrefix + Integer.parseInt(tok);
                if (!isValidIpv4(ip)) throw new IllegalArgumentException("非法 IPv4: " + ip);
                result.add(ip);
            } else {
                throw new IllegalArgumentException("非法 IPv4 地址: " + tok);
            }

            if (result.size() > MAX_BATCH_IPS) {
                throw new IllegalArgumentException("单次批量导入最多支持 " + MAX_BATCH_IPS + " 台节点");
            }
        }

        if (result.isEmpty()) {
            throw new IllegalArgumentException("未解析到有效的 IPv4 地址");
        }
        return new ArrayList<>(result);
    }

    private static boolean isOctetNumber(String s) {
        if (s == null || s.isEmpty() || s.length() > 3) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        int v = Integer.parseInt(s);
        return v >= 0 && v <= 255;
    }

    static List<LabHost> buildBatchHosts(String envId,
                                         String namePrefix,
                                         String ipSpec,
                                         int port,
                                         String sshUser,
                                         SshKeyVault.AuthMode authMode,
                                         String keyId,
                                         String jumpNodeId,
                                         boolean firstAsControlPlane) {
        List<String> ips = parseIpRangeSpec(ipSpec);
        String prefix = namePrefix == null ? "" : namePrefix.trim();
        List<LabHost> out = new ArrayList<>(ips.size());
        int workerIdx = 1;
        for (int i = 0; i < ips.size(); i++) {
            String ip = ips.get(i);
            boolean isCp = firstAsControlPlane && i == 0;
            HostRole role = isCp ? HostRole.CONTROL_PLANE : HostRole.WORKER;
            String hostName;
            if (!prefix.isEmpty()) {
                hostName = prefix + "-" + (i + 1);
            } else if (isCp) {
                hostName = "master-1";
            } else {
                hostName = "worker-" + (workerIdx++);
            }
            String hostId = LAB_ID_PREFIX + safeId(envId, "env") + ":" + sanitizeSlug(hostName) + "-" + ip.replace('.', '_');
            out.add(new LabHost(hostId, envId, hostName, ip, port, sshUser, authMode, keyId, jumpNodeId, role, ""));
        }
        return out;
    }

    /**
     * Parses pasted /etc/hosts or "ip hostname [role]" text blocks into LabHosts.
     * Ignores empty lines and '#' comment lines.
     */
    static List<LabHost> parseHostsBlock(String envId,
                                         String text,
                                         int defaultPort,
                                         String defaultUser,
                                         SshKeyVault.AuthMode authMode,
                                         String keyId,
                                         String jumpNodeId) {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("hosts 文本不能为空");
        }
        List<LabHost> out = new ArrayList<>();
        Set<String> seenIps = new LinkedHashSet<>();
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int hashIdx = line.indexOf('#');
            if (hashIdx >= 0) line = line.substring(0, hashIdx).trim();
            if (line.isEmpty()) continue;

            String[] cols = line.split("\\s+");
            if (cols.length < 1) continue;
            String ip = cols[0].trim();
            if (!isValidIpv4(ip)) continue;
            if (!seenIps.add(ip)) continue;

            String name = cols.length >= 2 ? cols[1].trim() : ip;
            HostRole role;
            if (cols.length >= 3) {
                role = HostRole.fromName(cols[2].trim());
            } else {
                role = inferRoleFromHostname(name);
            }
            String hostId = LAB_ID_PREFIX + safeId(envId, "env") + ":" + sanitizeSlug(name) + "-" + ip.replace('.', '_');
            out.add(new LabHost(hostId, envId, name, ip, defaultPort, defaultUser, authMode, keyId, jumpNodeId, role, ""));
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("未在文本中识别到有效的 IPv4 hosts 记录");
        }
        return out;
    }

    private static HostRole inferRoleFromHostname(String name) {
        if (name == null) return HostRole.GENERIC;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("master") || lower.contains("control") || lower.startsWith("cp-") || lower.startsWith("cp0")) {
            return HostRole.CONTROL_PLANE;
        }
        if (lower.contains("worker") || lower.startsWith("node") || lower.startsWith("wk")) {
            return HostRole.WORKER;
        }
        if (lower.contains("etcd")) return HostRole.ETCD;
        if (lower.contains("haproxy") || lower.contains("nginx") || lower.startsWith("lb-") || lower.equals("lb")) {
            return HostRole.LB;
        }
        if (lower.contains("pve") || lower.contains("kvm") || lower.contains("hypervisor")) {
            return HostRole.HYPERVISOR;
        }
        return HostRole.GENERIC;
    }

    // =========================================================================
    // ATOMIC TSV PERSISTENCE
    // =========================================================================

    private List<LabEnvironment> readEnvironments() {
        List<LabEnvironment> out = new ArrayList<>();
        if (!envFile.isFile()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(envFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 8) continue;
                String id = unescapeTsv(p[0]);
                String name = unescapeTsv(p[1]);
                LabKind kind = LabKind.fromName(unescapeTsv(p[2]));
                String ctrlId = unescapeTsv(p[3]);
                String notes = unescapeTsv(p[4]);
                boolean archived = "1".equals(p[5].trim()) || "true".equalsIgnoreCase(p[5].trim());
                long created = parseLong(p[6], 0L);
                long updated = parseLong(p[7], created);
                String hvNodeId = p.length >= 9 ? unescapeTsv(p[8]) : "";
                LabHypervisorEngine.HypervisorType hvType = p.length >= 10
                        ? LabHypervisorEngine.HypervisorType.fromName(unescapeTsv(p[9]))
                        : LabHypervisorEngine.HypervisorType.NONE;
                out.add(new LabEnvironment(id, name, kind, ctrlId, notes, archived, created, updated, hvNodeId, hvType));
            }
        } catch (IOException ignored) { }
        return out;
    }

    private void writeEnvironments(List<LabEnvironment> list) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# id\tname\tkind\tcontrolNodeId\tnotes\tarchived\tcreatedAtMs\tupdatedAtMs\thypervisorNodeId\thypervisorType\n");
        for (LabEnvironment e : list) {
            sb.append(escapeTsv(e.id)).append('\t')
                    .append(escapeTsv(e.name)).append('\t')
                    .append(escapeTsv(e.kind.name())).append('\t')
                    .append(escapeTsv(e.controlNodeId)).append('\t')
                    .append(escapeTsv(e.notes)).append('\t')
                    .append(e.archived ? "1" : "0").append('\t')
                    .append(e.createdAtMs).append('\t')
                    .append(e.updatedAtMs).append('\t')
                    .append(escapeTsv(e.hypervisorNodeId)).append('\t')
                    .append(escapeTsv(e.hypervisorType.name())).append('\n');
        }
        atomicWrite(envFile, sb.toString());
    }

    private List<LabHost> readHosts() {
        List<LabHost> out = new ArrayList<>();
        if (!hostFile.isFile()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(hostFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 11) continue;
                String id = unescapeTsv(p[0]);
                String envId = unescapeTsv(p[1]);
                String name = unescapeTsv(p[2]);
                String host = unescapeTsv(p[3]);
                int port = (int) parseLong(p[4], 22);
                String user = unescapeTsv(p[5]);
                SshKeyVault.AuthMode authMode = "KEYPAIR".equalsIgnoreCase(unescapeTsv(p[6]))
                        ? SshKeyVault.AuthMode.KEYPAIR : SshKeyVault.AuthMode.PASSWORD;
                String keyId = unescapeTsv(p[7]);
                String jumpNodeId = unescapeTsv(p[8]);
                HostRole role = HostRole.fromName(unescapeTsv(p[9]));
                String notes = unescapeTsv(p[10]);
                out.add(new LabHost(id, envId, name, host, port, user, authMode, keyId, jumpNodeId, role, notes));
            }
        } catch (IOException ignored) { }
        return out;
    }

    private void writeHosts(List<LabHost> list) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# id\tenvId\tname\thost\tport\tsshUser\tauthMode\tkeyId\tjumpNodeId\trole\tnotes\n");
        for (LabHost h : list) {
            sb.append(escapeTsv(h.id)).append('\t')
                    .append(escapeTsv(h.envId)).append('\t')
                    .append(escapeTsv(h.name)).append('\t')
                    .append(escapeTsv(h.host)).append('\t')
                    .append(h.port).append('\t')
                    .append(escapeTsv(h.sshUser)).append('\t')
                    .append(escapeTsv(h.authMode.name())).append('\t')
                    .append(escapeTsv(h.keyId)).append('\t')
                    .append(escapeTsv(h.jumpNodeId)).append('\t')
                    .append(escapeTsv(h.role.name())).append('\t')
                    .append(escapeTsv(h.notes)).append('\n');
        }
        atomicWrite(hostFile, sb.toString());
    }

    private void atomicWrite(File target, String content) throws IOException {
        if (homeDir != null && !homeDir.exists() && !homeDir.mkdirs()) {
            throw new IOException("无法创建目录: " + homeDir);
        }
        File tmp = new File(homeDir, target.getName() + ".u39tmp." + (System.nanoTime() & 0xfffff));
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(bytes);
            }
            tmp.delete();
        }
    }

    static String escapeTsv(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '\t': sb.append("\\t"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    static String unescapeTsv(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case '\\': sb.append('\\'); break;
                    case 't': sb.append('\t'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    default: sb.append('\\').append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static long parseLong(String s, long def) {
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return def; }
    }
}
