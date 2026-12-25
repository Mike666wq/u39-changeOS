package local.u39.containers;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/**
 * v7.2.0 Pure-Java LAN Remote Linux Cluster Manager.
 * - Host-side RFC1918 /24 SSH discovery & TCP latency probing (works even when UML is stopped).
 * - Persistent /persist/.ssh/id_ed25519 keypair & openssh-client bootstrap (handles ssh=MISSING in UML).
 * - Structured remote Linux telemetry, Docker container control, Compose deploy, interactive SSH & port tunnels.
 * - Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class LanClusterManager {
    static final String SSH_DIR = "/persist/.ssh";
    static final String DEFAULT_KEY_PATH = "/persist/.ssh/id_ed25519";
    static final String DEFAULT_PUB_PATH = "/persist/.ssh/id_ed25519.pub";
    static final int DEFAULT_SSH_PORT = 22;

    private static final Pattern SAFE_CONTAINER_REF = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    private static final Pattern SAFE_PROJECT_NAME = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,40}$");
    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.:-]{0,126}[A-Za-z0-9])?$");
    private static final Pattern SAFE_SSH_KEY = Pattern.compile("^[A-Za-z0-9._/~-]{1,160}$");
    private static final Pattern SAFE_PUBKEY = Pattern.compile("^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp256)[ \\t]+[A-Za-z0-9+/=]+([ \\t]+[^\\r\\n\\x00;`$<>|&'\"\\\\]*)?$");
    private static final Pattern SAFE_SYSTEMD_UNIT = Pattern.compile("^[A-Za-z0-9@._:-]{1,160}$");

    private LanClusterManager() { }

    static final class ServiceInfo {
        final String unit;
        final String loadState;
        final String activeState;
        final String subState;
        final String description;

        ServiceInfo(String unit, String loadState, String activeState, String subState, String description) {
            this.unit = unit == null ? "" : unit;
            this.loadState = loadState == null ? "" : loadState;
            this.activeState = activeState == null ? "" : activeState;
            this.subState = subState == null ? "" : subState;
            this.description = description == null ? "" : description;
        }

        boolean isRunning() {
            return "active".equalsIgnoreCase(activeState) && "running".equalsIgnoreCase(subState);
        }

        boolean isFailed() {
            return "failed".equalsIgnoreCase(activeState);
        }
    }

    static final class ProcessInfo {
        final String pid;
        final String cpuPct;
        final String memPct;
        final String user;
        final String command;

        ProcessInfo(String pid, String cpuPct, String memPct, String user, String command) {
            this.pid = pid == null ? "" : pid;
            this.cpuPct = cpuPct == null ? "" : cpuPct;
            this.memPct = memPct == null ? "" : memPct;
            this.user = user == null ? "" : user;
            this.command = command == null ? "" : command;
        }
    }

    static final class TcpProbe {
        final boolean reachable;
        final long latencyMs;

        TcpProbe(boolean reachable, long latencyMs) {
            this.reachable = reachable;
            this.latencyMs = latencyMs;
        }
    }

    static final class DiscoveredHost {
        final String ip;
        final int port;
        final long latencyMs;
        final String hostname;

        DiscoveredHost(String ip, int port, long latencyMs, String hostname) {
            this.ip = ip == null ? "" : ip;
            this.port = port;
            this.latencyMs = latencyMs;
            this.hostname = hostname == null ? "" : hostname;
        }
    }

    static final class RemoteTelemetry {
        final boolean reachable;
        final String hostname;
        final String arch;
        final int cpuCores;
        final String load1m;
        final int memUsedMb;
        final int memTotalMb;
        final String diskSummary;
        final String dockerVersion;
        final String buildxVersion;
        final int runningContainers;
        final int totalContainers;
        final boolean tabletRegistryReachable;
        final String error;
        final String rawOutput;

        RemoteTelemetry(boolean reachable, String hostname, String arch, int cpuCores, String load1m,
                        int memUsedMb, int memTotalMb, String diskSummary, String dockerVersion,
                        String buildxVersion, int runningContainers, int totalContainers,
                        boolean tabletRegistryReachable, String error, String rawOutput) {
            this.reachable = reachable;
            this.hostname = hostname == null ? "" : hostname;
            this.arch = arch == null ? "" : arch;
            this.cpuCores = cpuCores;
            this.load1m = load1m == null ? "" : load1m;
            this.memUsedMb = memUsedMb;
            this.memTotalMb = memTotalMb;
            this.diskSummary = diskSummary == null ? "" : diskSummary;
            this.dockerVersion = dockerVersion == null ? "" : dockerVersion;
            this.buildxVersion = buildxVersion == null ? "" : buildxVersion;
            this.runningContainers = runningContainers;
            this.totalContainers = totalContainers;
            this.tabletRegistryReachable = tabletRegistryReachable;
            this.error = error == null ? "" : error;
            this.rawOutput = rawOutput == null ? "" : rawOutput;
        }
    }

    static final class RemoteContainer {
        final String id;
        final String name;
        final String image;
        final String status;
        final String state;
        final String ports;

        RemoteContainer(String id, String name, String image, String status, String state, String ports) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.image = image == null ? "" : image;
            this.status = status == null ? "" : status;
            this.state = state == null ? "" : state;
            this.ports = ports == null ? "" : ports;
        }

        boolean isRunning() {
            return "running".equalsIgnoreCase(state);
        }
    }

    // =========================================================================
    // ANDROID HOST-SIDE LAN DISCOVERY & TCP PROBE
    // =========================================================================

    /**
     * Validates an RFC1918 private IPv4 address (10.*, 172.16-31.*, 192.168.*)
     * and returns its "/24" prefix ending with '.', e.g. "192.168.31.".
     * Returns "" for loopback, public, or invalid addresses.
     */
    static String deriveLanPrefix(String localIp) {
        if (localIp == null) return "";
        String s = localIp.trim();
        String[] parts = s.split("\\.");
        if (parts.length != 4) return "";
        int[] oct = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                if (parts[i].isEmpty() || !parts[i].matches("[0-9]{1,3}")) return "";
                oct[i] = Integer.parseInt(parts[i]);
                if (oct[i] < 0 || oct[i] > 255) return "";
            }
        } catch (NumberFormatException e) {
            return "";
        }
        boolean isRfc1918 = (oct[0] == 10)
                || (oct[0] == 192 && oct[1] == 168)
                || (oct[0] == 172 && oct[1] >= 16 && oct[1] <= 31);
        if (!isRfc1918) return "";
        return oct[0] + "." + oct[1] + "." + oct[2] + ".";
    }

    static TcpProbe probeTcp(String host, int port, int timeoutMs) {
        if (host == null || host.trim().isEmpty() || port < 1 || port > 65535) {
            return new TcpProbe(false, -1L);
        }
        int safeTimeout = Math.max(100, Math.min(5000, timeoutMs));
        long start = System.currentTimeMillis();
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host.trim(), port), safeTimeout);
            return new TcpProbe(true, Math.max(0L, System.currentTimeMillis() - start));
        } catch (Exception e) {
            return new TcpProbe(false, -1L);
        } finally {
            if (s != null) {
                try { s.close(); } catch (Exception ignored) { }
            }
        }
    }

    static List<DiscoveredHost> scanLanSshHosts(String localIp, int sshPort, int timeoutMs, ExecutorService pool) {
        final String prefix = deriveLanPrefix(localIp);
        if (prefix.isEmpty() || pool == null) return Collections.emptyList();
        final int port = (sshPort >= 1 && sshPort <= 65535) ? sshPort : DEFAULT_SSH_PORT;
        final int safeTimeout = Math.max(150, Math.min(2000, timeoutMs));
        final String selfIp = localIp.trim();
        final Semaphore sem = new Semaphore(32);
        List<Future<DiscoveredHost>> futures = new ArrayList<>();

        for (int i = 1; i <= 254; i++) {
            final String candidate = prefix + i;
            if (candidate.equals(selfIp)) continue;
            futures.add(pool.submit(new Callable<DiscoveredHost>() {
                @Override
                public DiscoveredHost call() throws Exception {
                    sem.acquire();
                    try {
                        TcpProbe pr = probeTcp(candidate, port, safeTimeout);
                        if (!pr.reachable) return null;
                        String hostName = "";
                        try {
                            String h = InetAddress.getByName(candidate).getHostName();
                            if (h != null && !h.equals(candidate)) hostName = h;
                        } catch (Exception ignored) { }
                        return new DiscoveredHost(candidate, port, pr.latencyMs, hostName);
                    } finally {
                        sem.release();
                    }
                }
            }));
        }

        List<DiscoveredHost> found = new ArrayList<>();
        for (Future<DiscoveredHost> f : futures) {
            try {
                DiscoveredHost dh = f.get();
                if (dh != null) found.add(dh);
            } catch (Exception ignored) { }
        }
        Collections.sort(found, new Comparator<DiscoveredHost>() {
            @Override
            public int compare(DiscoveredHost a, DiscoveredHost b) {
                return Integer.compare(lastOctet(a.ip), lastOctet(b.ip));
            }
        });
        return found;
    }

    private static int lastOctet(String ip) {
        if (ip == null) return 999;
        int idx = ip.lastIndexOf('.');
        if (idx < 0 || idx >= ip.length() - 1) return 999;
        try { return Integer.parseInt(ip.substring(idx + 1)); } catch (NumberFormatException e) { return 999; }
    }

    // =========================================================================
    // PERSISTENT SSH CLIENT & KEYPAIR BOOTSTRAP (UML GUEST)
    // =========================================================================

    /**
     * POSIX sh snippet defining u39_ssh() and u39_ssh_tty().
     * Handles real-device UML where native ssh is missing by falling back to
     * u39-arm64-builder (with /persist/.ssh mounted) or installing openssh-client via apk.
     */
    static String buildEnsureSshClientSnippet() {
        return "u39_ssh() { "
                + "if command -v ssh >/dev/null 2>&1; then ssh \"$@\"; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec -i " + Arm64BuildWorkflow.BUILDER_CONTAINER + " ssh \"$@\"; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1 || true; ssh \"$@\"; fi; }; "
                + "u39_ssh_tty() { "
                + "if command -v ssh >/dev/null 2>&1; then ssh -tt \"$@\"; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec -it " + Arm64BuildWorkflow.BUILDER_CONTAINER + " ssh -tt \"$@\"; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1 || true; ssh -tt \"$@\"; fi; }; ";
    }

    static String buildEnsureKeypairCommand() {
        return "set -e; mkdir -p " + SSH_DIR + "; chmod 700 " + SSH_DIR + "; "
                + "if [ ! -f " + DEFAULT_KEY_PATH + " ]; then "
                + "if command -v ssh-keygen >/dev/null 2>&1; then "
                + "ssh-keygen -t ed25519 -N '' -C 'u39-tablet' -f " + DEFAULT_KEY_PATH + " >/dev/null; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh-keygen >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'mkdir -p /root/.ssh && ssh-keygen -t ed25519 -N \"\" -C u39-tablet -f /root/.ssh/id_ed25519 >/dev/null && cp -f /root/.ssh/id_ed25519* /workspace/../.ssh/ 2>/dev/null || true'; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1; "
                + "ssh-keygen -t ed25519 -N '' -C 'u39-tablet' -f " + DEFAULT_KEY_PATH + " >/dev/null; fi; "
                + "fi; "
                + "chmod 600 " + DEFAULT_KEY_PATH + " 2>/dev/null || true; "
                + "chmod 644 " + DEFAULT_PUB_PATH + " 2>/dev/null || true; "
                + "if [ -f " + DEFAULT_PUB_PATH + " ]; then printf 'PUBKEY:%s\\n' \"$(cat " + DEFAULT_PUB_PATH + ")\"; "
                + "else echo 'PUBKEY_MISSING'; exit 1; fi";
    }

    static String parsePubKeyOutput(String output) {
        if (output == null || output.isEmpty()) return "";
        String normalized = output.replace("\r\n", "\n").replace('\r', '\n');
        for (String line : normalized.split("\n")) {
            String t = line.trim();
            if (t.startsWith("PUBKEY:")) {
                String k = t.substring("PUBKEY:".length()).trim();
                if (SAFE_PUBKEY.matcher(k).matches()) return k;
            }
        }
        return "";
    }

    static String buildAuthorizeKeyOneLiner(String pubKey) {
        if (pubKey == null) return "";
        String k = pubKey.trim();
        if (k.isEmpty() || !SAFE_PUBKEY.matcher(k).matches()) return "";
        return "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo "
                + FileGuard.shQuote(k)
                + " >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys";
    }

    /** Returns explicitly configured SSH key path only; returns "" for default PASSWORD auth mode. */
    static String resolveEffectiveKeyPath(Arm64BuildWorkflow.BuildNode node) {
        if (node != null && node.sshKeyPath != null && !node.sshKeyPath.trim().isEmpty()) {
            String k = node.sshKeyPath.trim();
            if (SAFE_SSH_KEY.matcher(k).matches()) return k;
        }
        return "";
    }

    // =========================================================================
    // REMOTE TELEMETRY, DOCKER, COMPOSE, INTERACTIVE SSH & TUNNELS
    // =========================================================================

    private static String buildKeyArgSnippet(Arm64BuildWorkflow.BuildNode node) {
        return SshKeyVault.buildKeyArgSnippet(node, false);
    }

    static String buildRemoteTelemetryCommand(Arm64BuildWorkflow.BuildNode node, String tabletLanIp, int regHostPort) {
        if (node == null || node.isLocal()) return Arm64BuildWorkflow.buildLocalNodeProbeCommand();
        String ip = (tabletLanIp == null || tabletLanIp.trim().isEmpty()) ? "127.0.0.1" : tabletLanIp.trim();
        int port = (regHostPort >= 1 && regHostPort <= 65535) ? regHostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        String regUrl = "http://" + ip + ":" + port + "/v2/";

        String remoteScript = "echo U39_TEL_OK=1; "
                + "echo U39_TEL_HOST=$(hostname 2>/dev/null || echo unknown); "
                + "echo U39_TEL_ARCH=$(uname -m 2>/dev/null || echo unknown); "
                + "echo U39_TEL_CORES=$(nproc 2>/dev/null || echo 0); "
                + "echo U39_TEL_LOAD=$(awk '{print $1}' /proc/loadavg 2>/dev/null || echo -); "
                + "echo U39_TEL_MEM=$(free -m 2>/dev/null | awk 'NR==2{print $3\"/\"$2}' || echo 0/0); "
                + "echo U39_TEL_DISK=$(df -h / 2>/dev/null | awk 'NR==2{print $3\"/\"$2\" (余 \"$4\")\"}' || echo unknown); "
                + "echo U39_TEL_DOCKER=$(docker --version 2>/dev/null | awk '{print $3}' | tr -d ',' || echo MISSING); "
                + "echo U39_TEL_BUILDX=$(docker buildx version 2>/dev/null | awk '{print $2}' || echo MISSING); "
                + "rc=$(docker ps -q 2>/dev/null | wc -l | tr -d ' ' || echo 0); "
                + "tc=$(docker ps -aq 2>/dev/null | wc -l | tr -d ' ' || echo 0); "
                + "echo U39_TEL_CONTS=${rc}/${tc}; "
                + "if curl -fsS --max-time 3 " + FileGuard.shQuote(regUrl) + " >/dev/null 2>&1 "
                + "|| wget -qO- -T 3 " + FileGuard.shQuote(regUrl) + " >/dev/null 2>&1; then "
                + "echo U39_TEL_REG=OK; else echo U39_TEL_REG=UNREACHABLE; fi";

        return ClusterContext.buildMultiplexedSshSnippet()
                + buildKeyArgSnippet(node)
                + "u39_ssh -o BatchMode=yes -o ConnectTimeout=6 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node) + "-p "
                + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " " + FileGuard.shQuote(remoteScript) + " 2>&1";
    }

    static RemoteTelemetry parseRemoteTelemetry(String output) {
        if (output == null || output.trim().isEmpty()) {
            return new RemoteTelemetry(false, "", "", 0, "", 0, 0, "", "", "", 0, 0, false,
                    "无响应（请确认 Linux 虚拟机已启动且远端 SSH 可达）", "");
        }
        String norm = output.replace("\r\n", "\n").replace('\r', '\n');
        boolean ok = false;
        String host = "", arch = "", load = "", disk = "", dockerVer = "", buildxVer = "";
        int cores = 0, memUsed = 0, memTotal = 0, running = 0, total = 0;
        boolean regOk = false;

        for (String raw : norm.split("\n")) {
            String ln = raw.trim();
            if ("U39_TEL_OK=1".equals(ln)) ok = true;
            else if (ln.startsWith("U39_TEL_HOST=")) host = ln.substring("U39_TEL_HOST=".length()).trim();
            else if (ln.startsWith("U39_TEL_ARCH=")) arch = ln.substring("U39_TEL_ARCH=".length()).trim();
            else if (ln.startsWith("U39_TEL_CORES=")) cores = parseIntSafe(ln.substring("U39_TEL_CORES=".length()).trim());
            else if (ln.startsWith("U39_TEL_LOAD=")) load = ln.substring("U39_TEL_LOAD=".length()).trim();
            else if (ln.startsWith("U39_TEL_MEM=")) {
                String[] mp = ln.substring("U39_TEL_MEM=".length()).trim().split("/");
                if (mp.length >= 2) { memUsed = parseIntSafe(mp[0]); memTotal = parseIntSafe(mp[1]); }
            } else if (ln.startsWith("U39_TEL_DISK=")) disk = ln.substring("U39_TEL_DISK=".length()).trim();
            else if (ln.startsWith("U39_TEL_DOCKER=")) dockerVer = ln.substring("U39_TEL_DOCKER=".length()).trim();
            else if (ln.startsWith("U39_TEL_BUILDX=")) buildxVer = ln.substring("U39_TEL_BUILDX=".length()).trim();
            else if (ln.startsWith("U39_TEL_CONTS=")) {
                String[] cp = ln.substring("U39_TEL_CONTS=".length()).trim().split("/");
                if (cp.length >= 2) { running = parseIntSafe(cp[0]); total = parseIntSafe(cp[1]); }
            } else if (ln.startsWith("U39_TEL_REG=")) {
                regOk = "OK".equalsIgnoreCase(ln.substring("U39_TEL_REG=".length()).trim());
            }
        }
        if (!ok) {
            String lower = norm.toLowerCase(Locale.ROOT);
            String hint;
            if (lower.contains("permission denied") || lower.contains("publickey")) {
                hint = "认证未就绪：密码模式请先点「SSH 终端」输入一次密码建立会话；或前往「SSH 密钥库」可选配置免密授权";
            } else if (lower.contains("connection refused")) {
                hint = "远端拒绝连接：请检查目标主机 SSH 服务 (sshd) 与端口";
            } else if (lower.contains("timed out") || lower.contains("no route")) {
                hint = "连接超时或路由不可达：请检查主机地址、端口与防火墙策略";
            } else {
                hint = norm.length() > 160 ? norm.substring(0, 160) : norm;
            }
            return new RemoteTelemetry(false, "", "", 0, "", 0, 0, "", "", "", 0, 0, false, hint, norm);
        }
        return new RemoteTelemetry(true, host, arch, cores, load, memUsed, memTotal,
                disk, dockerVer, buildxVer, running, total, regOk, "", norm);
    }

    static String rawDockerPsScript() {
        return "docker ps -a --format '{{.ID}}|{{.Names}}|{{.Image}}|{{.Status}}|{{.State}}|{{.Ports}}'";
    }

    static String buildRemoteDockerPsCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String remote = rawDockerPsScript();
        return ClusterContext.buildMultiplexedSshSnippet()
                + buildKeyArgSnippet(node)
                + "u39_ssh -o BatchMode=yes -o ConnectTimeout=6 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node) + "-p "
                + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " " + FileGuard.shQuote(remote) + " 2>&1";
    }

    static List<RemoteContainer> parseRemoteContainers(String output) {
        List<RemoteContainer> list = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return list;
        for (String line : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length >= 6 && !p[0].trim().isEmpty()) {
                list.add(new RemoteContainer(p[0].trim(), p[1].trim(), p[2].trim(),
                        p[3].trim(), p[4].trim(), p[5].trim()));
            }
        }
        return list;
    }

    static String rawDockerActionScript(String action, String containerId) {
        if (containerId == null || !SAFE_CONTAINER_REF.matcher(containerId.trim()).matches()) {
            throw new IllegalArgumentException("非法容器 ID/名称: " + containerId);
        }
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        String cid = FileGuard.shQuote(containerId.trim());
        if ("start".equals(act)) return "docker start " + cid;
        if ("stop".equals(act)) return "docker stop " + cid;
        if ("restart".equals(act)) return "docker restart " + cid;
        if ("logs".equals(act)) return "docker logs --tail 150 " + cid + " 2>&1";
        if ("rm".equals(act)) return "docker rm -f " + cid;
        throw new IllegalArgumentException("不支持的远端容器操作: " + action);
    }

    static String buildRemoteDockerActionCommand(Arm64BuildWorkflow.BuildNode node, String action, String containerId) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String dockerCmd = rawDockerActionScript(action, containerId);

        return ClusterContext.buildMultiplexedSshSnippet()
                + buildKeyArgSnippet(node)
                + "u39_ssh -o BatchMode=yes -o ConnectTimeout=6 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node) + "-p "
                + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " " + FileGuard.shQuote(dockerCmd) + " 2>&1";
    }

    static String rawComposeDeployScript(Arm64BuildWorkflow.BuildNode node, String projectName, String composeYaml) {
        String proj = projectName == null ? "" : projectName.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_PROJECT_NAME.matcher(proj).matches()) {
            throw new IllegalArgumentException("项目名仅允许小写字母/数字/-/_，且以字母或数字开头");
        }
        if (composeYaml == null || composeYaml.trim().isEmpty()) {
            throw new IllegalArgumentException("Compose YAML 不能为空");
        }
        String workDir = (node == null || node.remoteWorkDir == null || node.remoteWorkDir.trim().isEmpty())
                ? "~/u39-builds" : node.remoteWorkDir.trim();
        String b64 = Base64.getEncoder().encodeToString(composeYaml.getBytes(StandardCharsets.UTF_8));
        return "set -e; dir=" + workDir + "/stacks/" + proj
                + "; mkdir -p \"$dir\"; printf '%s' '" + b64 + "' | base64 -d > \"$dir/compose.yml\"; "
                + "docker compose -p " + FileGuard.shQuote(proj) + " -f \"$dir/compose.yml\" up -d 2>&1; "
                + "docker compose -p " + FileGuard.shQuote(proj) + " -f \"$dir/compose.yml\" ps 2>&1";
    }

    static String buildRemoteComposeDeployCommand(Arm64BuildWorkflow.BuildNode node, String projectName, String composeYaml) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String remoteScript = rawComposeDeployScript(node, projectName, composeYaml);
        return ClusterContext.buildMultiplexedSshSnippet()
                + buildKeyArgSnippet(node)
                + "u39_ssh -o BatchMode=yes -o ConnectTimeout=8 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node) + "-p "
                + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " " + FileGuard.shQuote(remoteScript) + " 2>&1";
    }

    static String buildRemoteSshShellCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.buildMultiplexedSshSnippet()
                + SshKeyVault.buildKeyArgSnippet(node, true)
                + "u39_ssh_tty -o ServerAliveInterval=30 -o ServerAliveCountMax=3 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node) + "-p "
                + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host);
    }

    static String buildRemotePortTunnelCommand(Arm64BuildWorkflow.BuildNode node, int localGuestPort,
                                               String remoteHost, int remotePort) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        if (localGuestPort < 1024 || localGuestPort > 65535 || localGuestPort == PortForwardStore.RESERVED_GUEST_PTY) {
            throw new IllegalArgumentException("本机监听端口无效（需 1024-65535 且不可占用 18089）");
        }
        if (remotePort < 1 || remotePort > 65535) {
            throw new IllegalArgumentException("远端端口无效（需 1-65535）");
        }
        String rHost = (remoteHost == null || remoteHost.trim().isEmpty()) ? "127.0.0.1" : remoteHost.trim();
        if (!SAFE_HOST.matcher(rHost).matches()) {
            throw new IllegalArgumentException("远端目标地址格式无效: " + rHost);
        }
        String forwardSpec = "0.0.0.0:" + localGuestPort + ":" + rHost + ":" + remotePort;
        return ClusterContext.buildMultiplexedSshSnippet()
                + SshKeyVault.buildKeyArgSnippet(node, true)
                + "echo " + FileGuard.shQuote("[U39-TUNNEL] 正在映射 客体:" + localGuestPort + " -> " + node.host + "(" + rHost + ":" + remotePort + ")，按 Ctrl+C 关闭隧道") + "; "
                + "u39_ssh_tty -N -o ExitOnForwardFailure=yes -o ServerAliveInterval=30 -o ServerAliveCountMax=3 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node) + "-L "
                + FileGuard.shQuote(forwardSpec) + " -p " + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host);
    }

    // =========================================================================
    // v7.3.0 HOST-LEVEL CLUSTER OPERATIONS (COPY-ID, SYSTEMD, TOP, FILES, BATCH)
    // =========================================================================

    /**
     * Authorizes an existing managed keypair onto the remote host (never auto-generates keys).
     * Uses the key alias from node.sshKeyPath, or falls back to "id_ed25519" only if already present.
     */
    static String buildInteractiveAuthorizeKeyCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String alias = SshKeyVault.keyAliasFromPath(node.sshKeyPath);
        if (alias.isEmpty()) alias = "id_ed25519";
        return SshKeyVault.buildAuthorizeExistingKeyCommand(node, alias);
    }

    static String rawServicesListScript() {
        return "if command -v systemctl >/dev/null 2>&1; then "
                + "LC_ALL=C systemctl list-units --type=service,socket,timer,mount,path --all --no-pager --no-legend --plain 2>/dev/null | head -n 500 | "
                + "awk 'NF>=4 {u=$1; l=$2; a=$3; s=$4; $1=$2=$3=$4=\"\"; sub(/^[ \\t]+/,\"\"); printf \"%s|%s|%s|%s|%s\\n\", u, l, a, s, $0}'; "
                + "else echo 'U39_NO_SYSTEMD'; fi";
    }

    static String buildRemoteServicesListCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawServicesListScript());
    }

    private static String stripLeadingUnitBullet(String s) {
        if (s == null) return "";
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '●' || ch == '*' || ch == '•' || ch == ' ' || ch == '\t') i++;
            else break;
        }
        return s.substring(i).trim();
    }

    private static boolean isBulletToken(String s) {
        if (s == null) return false;
        String t = s.trim();
        return "●".equals(t) || "*".equals(t) || "•".equals(t);
    }

    static List<ServiceInfo> parseRemoteServices(String output) {
        List<ServiceInfo> out = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return out;
        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String ln = raw.trim();
            if (ln.isEmpty() || "U39_NO_SYSTEMD".equals(ln)) continue;
            String[] p = ln.split("\\|", 5);
            if (p.length < 4) continue;
            String unit, load, active, sub, desc;
            if (isBulletToken(p[0]) && p.length >= 5) {
                unit = stripLeadingUnitBullet(p[1]);
                load = p[2].trim();
                active = p[3].trim();
                String rest = p[4].trim();
                int sp = -1;
                for (int i = 0; i < rest.length(); i++) {
                    char c = rest.charAt(i);
                    if (c == ' ' || c == '\t') { sp = i; break; }
                }
                if (sp >= 0) {
                    sub = rest.substring(0, sp).trim();
                    desc = rest.substring(sp).trim();
                } else {
                    sub = rest;
                    desc = "";
                }
            } else {
                unit = stripLeadingUnitBullet(p[0]);
                load = p[1].trim();
                active = p[2].trim();
                sub = p[3].trim();
                desc = p.length >= 5 ? p[4].trim() : "";
            }
            if (SAFE_SYSTEMD_UNIT.matcher(unit).matches()) {
                out.add(new ServiceInfo(unit, load, active, sub, desc));
            }
        }
        return out;
    }

    static List<ServiceInfo> sortServicesFailedFirst(List<ServiceInfo> list) {
        List<ServiceInfo> copy = list == null ? new ArrayList<ServiceInfo>() : new ArrayList<>(list);
        Collections.sort(copy, (a, b) -> {
            int pa = a.isFailed() ? 0 : (a.isRunning() ? 1 : 2);
            int pb = b.isFailed() ? 0 : (b.isRunning() ? 1 : 2);
            if (pa != pb) return Integer.compare(pa, pb);
            return a.unit.compareToIgnoreCase(b.unit);
        });
        return copy;
    }

    static String rawServiceActionScript(String action, String unit) {
        String u = unit == null ? "" : unit.trim();
        if (!SAFE_SYSTEMD_UNIT.matcher(u).matches()) {
            throw new IllegalArgumentException("非法 systemd 服务名: " + unit);
        }
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        String qu = FileGuard.shQuote(u);
        if ("status".equals(act)) {
            return "systemctl status --no-pager -n 30 " + qu + " 2>&1";
        } else if ("start".equals(act) || "stop".equals(act) || "restart".equals(act)) {
            return "(systemctl " + act + " " + qu + " 2>&1 || sudo -n systemctl " + act + " " + qu + " 2>&1)";
        }
        throw new IllegalArgumentException("不支持的服务操作: " + action);
    }

    static String buildRemoteServiceActionCommand(Arm64BuildWorkflow.BuildNode node, String action, String unit) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawServiceActionScript(action, unit));
    }

    static String rawListDirScript(String dirPath) {
        if (!isSafeRemotePath(dirPath)) throw new IllegalArgumentException("非法远端路径: " + dirPath);
        String q = FileGuard.shQuote(dirPath);
        return "d=" + q + "; [ -d \"$d\" ] || { echo 'U39_NOT_DIR'; exit 1; }; "
                + "for f in \"$d\"/*; do [ -e \"$f\" ] || continue; "
                + "n=$(basename \"$f\"); if [ -d \"$f\" ]; then printf 'D|0|%s\\n' \"$n\"; "
                + "else sz=$(wc -c < \"$f\" 2>/dev/null || echo 0); printf 'F|%s|%s\\n' \"$sz\" \"$n\"; fi; done";
    }

    static String rawReadFileScript(String filePath) {
        if (!isSafeRemotePath(filePath)) throw new IllegalArgumentException("非法远端路径: " + filePath);
        String q = FileGuard.shQuote(filePath);
        return "p=" + q + "; "
                + "if [ ! -e \"$p\" ]; then echo 'U39F:NOT_FOUND'; exit 0; fi; "
                + "if [ -d \"$p\" ]; then echo 'U39F:PERM:is_dir'; exit 0; fi; "
                + "if [ ! -r \"$p\" ]; then echo 'U39F:PERM:unreadable'; exit 0; fi; "
                + "sz=$(stat -c '%s' \"$p\" 2>/dev/null || wc -c < \"$p\"); "
                + "mt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); "
                + "sha=$(sha256sum \"$p\" 2>/dev/null | cut -d' ' -f1 || echo ''); "
                + "echo \"U39F:META:$sz|$mt|$sha\"; "
                + "if [ \"$sz\" -gt " + FileGuard.MAX_EDIT_BYTES + " ]; then echo 'U39F:TOO_LARGE'; "
                + "printf 'U39F:B64:%s\\n' \"$(head -c " + FileGuard.MAX_EDIT_BYTES + " \"$p\" | base64 | tr -d '\\n\\r')\"; "
                + "else printf 'U39F:B64:%s\\n' \"$(base64 < \"$p\" | tr -d '\\n\\r')\"; fi";
    }

    static String rawWriteFileScript(String filePath, byte[] utf8Bytes,
                                     long expectedSize, long expectedMtime, boolean forceOverwrite) {
        if (!isWritableRemotePath(filePath)) throw new IllegalArgumentException("不允许写入系统虚拟目录或非法路径: " + filePath);
        if (utf8Bytes == null || utf8Bytes.length > FileGuard.MAX_EDIT_BYTES) {
            throw new IllegalArgumentException("文件内容超过 64 KiB 安全编辑上限");
        }
        FileGuard.decodeStrictUtf8(utf8Bytes);
        String q = FileGuard.shQuote(filePath);
        String b64 = Base64.getEncoder().encodeToString(utf8Bytes);
        String expectedSha = FileGuard.sha256Hex(utf8Bytes);
        StringBuilder sb = new StringBuilder();
        sb.append("set -e; p=").append(q).append("; ");
        sb.append("d=$(dirname \"$p\"); mkdir -p \"$d\"; ");
        if (!forceOverwrite && expectedSize >= 0) {
            sb.append("if [ -e \"$p\" ]; then ")
                    .append("csz=$(stat -c '%s' \"$p\" 2>/dev/null || wc -c < \"$p\"); ")
                    .append("cmt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); ")
                    .append("if [ \"$csz\" != '").append(expectedSize).append("' ] || [ \"$cmt\" != '").append(expectedMtime).append("' ]; then ")
                    .append("echo \"U39F:CONFLICT:$csz|$cmt\"; exit 42; fi; fi; ");
        }
        sb.append("tmp=\"$p.u39tmp.$$\"; trap 'rm -f \"$tmp\"' EXIT; ");
        sb.append("printf '%s' ").append(FileGuard.shQuote(b64)).append(" | base64 -d > \"$tmp\"; ");
        sb.append("got=$(sha256sum \"$tmp\" | cut -d' ' -f1); ");
        sb.append("if [ \"$got\" != '").append(expectedSha).append("' ]; then echo 'U39F:CHECKSUM_FAIL'; exit 1; fi; ");
        sb.append("if [ -f \"$p\" ]; then chmod --reference=\"$p\" \"$tmp\" 2>/dev/null || true; chown --reference=\"$p\" \"$tmp\" 2>/dev/null || true; fi; ");
        sb.append("mv -f \"$tmp\" \"$p\"; trap - EXIT; sync; ");
        sb.append("nsz=$(stat -c '%s' \"$p\" 2>/dev/null || echo 0); nmt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); ");
        sb.append("echo \"U39F:SAVED:$nsz|$nmt\"");
        return sb.toString();
    }

    static String buildRemoteTopProcessesCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String remote = "(ps -eo pid,pcpu,pmem,user,comm --sort=-%cpu 2>/dev/null || ps -eo pid,pcpu,pmem,user,comm) | head -n 26";
        return ClusterContext.wrapExec(node, remote);
    }

    static List<ProcessInfo> parseRemoteTopProcesses(String output) {
        List<ProcessInfo> out = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return out;
        boolean skippedHeader = false;
        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String ln = raw.trim();
            if (ln.isEmpty()) continue;
            if (!skippedHeader && ln.toUpperCase(Locale.ROOT).startsWith("PID")) {
                skippedHeader = true;
                continue;
            }
            String[] p = ln.split("[ \\t]+", 5);
            if (p.length >= 5 && p[0].matches("[0-9]+")) {
                out.add(new ProcessInfo(p[0], p[1], p[2], p[3], p[4]));
            }
        }
        return out;
    }

    static boolean isSafeRemotePath(String path) {
        if (path == null) return false;
        if (path.isEmpty() || path.length() > 512) return false;
        if (!path.startsWith("/")) return false;
        if (path.indexOf('\0') >= 0 || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) return false;
        for (String seg : path.split("/")) {
            if ("..".equals(seg)) return false;
        }
        return true;
    }

    static boolean isWritableRemotePath(String path) {
        if (!isSafeRemotePath(path)) return false;
        if ("/".equals(path)) return false;
        return !path.equals("/proc") && !path.startsWith("/proc/")
                && !path.equals("/sys") && !path.startsWith("/sys/")
                && !path.equals("/dev") && !path.startsWith("/dev/");
    }

    static String buildRemoteListDirCommand(Arm64BuildWorkflow.BuildNode node, String dirPath) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        if (!isSafeRemotePath(dirPath)) throw new IllegalArgumentException("非法远端路径: " + dirPath);
        String q = FileGuard.shQuote(dirPath);
        String remote = "d=" + q + "; [ -d \"$d\" ] || { echo 'U39_NOT_DIR'; exit 1; }; "
                + "for f in \"$d\"/*; do [ -e \"$f\" ] || continue; "
                + "n=$(basename \"$f\"); if [ -d \"$f\" ]; then printf 'D|0|%s\\n' \"$n\"; "
                + "else sz=$(wc -c < \"$f\" 2>/dev/null || echo 0); printf 'F|%s|%s\\n' \"$sz\" \"$n\"; fi; done";
        return ClusterContext.wrapExec(node, remote);
    }

    static String buildRemoteReadFileCommand(Arm64BuildWorkflow.BuildNode node, String filePath) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        if (!isSafeRemotePath(filePath)) throw new IllegalArgumentException("非法远端路径: " + filePath);
        String q = FileGuard.shQuote(filePath);
        String remote = "p=" + q + "; "
                + "if [ ! -e \"$p\" ]; then echo 'U39F:NOT_FOUND'; exit 0; fi; "
                + "if [ -d \"$p\" ]; then echo 'U39F:PERM:is_dir'; exit 0; fi; "
                + "if [ ! -r \"$p\" ]; then echo 'U39F:PERM:unreadable'; exit 0; fi; "
                + "sz=$(stat -c '%s' \"$p\" 2>/dev/null || wc -c < \"$p\"); "
                + "mt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); "
                + "sha=$(sha256sum \"$p\" 2>/dev/null | cut -d' ' -f1 || echo ''); "
                + "echo \"U39F:META:$sz|$mt|$sha\"; "
                + "if [ \"$sz\" -gt " + FileGuard.MAX_EDIT_BYTES + " ]; then echo 'U39F:TOO_LARGE'; "
                + "printf 'U39F:B64:%s\\n' \"$(head -c " + FileGuard.MAX_EDIT_BYTES + " \"$p\" | base64 | tr -d '\\n\\r')\"; "
                + "else printf 'U39F:B64:%s\\n' \"$(base64 < \"$p\" | tr -d '\\n\\r')\"; fi";
        return ClusterContext.wrapExec(node, remote);
    }

    static String buildRemoteWriteFileCommand(Arm64BuildWorkflow.BuildNode node, String filePath,
                                              byte[] utf8Bytes, long expectedSize, long expectedMtime,
                                              boolean forceOverwrite) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        if (!isWritableRemotePath(filePath)) throw new IllegalArgumentException("不允许写入系统虚拟目录或非法路径: " + filePath);
        if (utf8Bytes == null || utf8Bytes.length > FileGuard.MAX_EDIT_BYTES) {
            throw new IllegalArgumentException("文件内容超过 64 KiB 安全编辑上限");
        }
        FileGuard.decodeStrictUtf8(utf8Bytes);
        String q = FileGuard.shQuote(filePath);
        String b64 = Base64.getEncoder().encodeToString(utf8Bytes);
        String expectedSha = FileGuard.sha256Hex(utf8Bytes);
        StringBuilder sb = new StringBuilder();
        sb.append("set -e; p=").append(q).append("; ");
        sb.append("d=$(dirname \"$p\"); mkdir -p \"$d\"; ");
        if (!forceOverwrite && expectedSize >= 0) {
            sb.append("if [ -e \"$p\" ]; then ")
                    .append("csz=$(stat -c '%s' \"$p\" 2>/dev/null || wc -c < \"$p\"); ")
                    .append("cmt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); ")
                    .append("if [ \"$csz\" != '").append(expectedSize).append("' ] || [ \"$cmt\" != '").append(expectedMtime).append("' ]; then ")
                    .append("echo \"U39F:CONFLICT:$csz|$cmt\"; exit 42; fi; fi; ");
        }
        sb.append("tmp=\"$p.u39tmp.$$\"; trap 'rm -f \"$tmp\"' EXIT; ");
        sb.append("printf '%s' ").append(FileGuard.shQuote(b64)).append(" | base64 -d > \"$tmp\"; ");
        sb.append("got=$(sha256sum \"$tmp\" | cut -d' ' -f1); ");
        sb.append("if [ \"$got\" != '").append(expectedSha).append("' ]; then echo 'U39F:CHECKSUM_FAIL'; exit 1; fi; ");
        sb.append("if [ -f \"$p\" ]; then chmod --reference=\"$p\" \"$tmp\" 2>/dev/null || true; chown --reference=\"$p\" \"$tmp\" 2>/dev/null || true; fi; ");
        sb.append("mv -f \"$tmp\" \"$p\"; trap - EXIT; sync; ");
        sb.append("nsz=$(stat -c '%s' \"$p\" 2>/dev/null || echo 0); nmt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); ");
        sb.append("echo \"U39F:SAVED:$nsz|$nmt\"");
        return ClusterContext.wrapExec(node, sb.toString());
    }

    static String rawComposeActionScript(Arm64BuildWorkflow.BuildNode node, String projectName,
                                         String composeYaml, String envContent, String composeArgs) {
        String proj = projectName == null ? "" : projectName.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_PROJECT_NAME.matcher(proj).matches()) {
            throw new IllegalArgumentException("项目名仅允许小写字母/数字/-/_，且以字母或数字开头");
        }
        String args = composeArgs == null ? "" : composeArgs.trim();
        boolean allowed = "up -d".equals(args) || "stop".equals(args) || "down".equals(args)
                || "config -q".equals(args) || "ps".equals(args)
                || "logs -f --tail 50".equals(args) || "logs --tail 100".equals(args);
        if (!allowed) {
            throw new IllegalArgumentException("不支持的远端 Compose 操作: " + composeArgs);
        }
        String workDir = (node == null || node.remoteWorkDir == null || node.remoteWorkDir.trim().isEmpty())
                ? "~/u39-builds" : node.remoteWorkDir.trim();
        StringBuilder remote = new StringBuilder();
        remote.append("set -e; dir=").append(workDir).append("/stacks/").append(proj)
                .append("; mkdir -p \"$dir\"; ");
        if (composeYaml != null && !composeYaml.trim().isEmpty()) {
            String yB64 = Base64.getEncoder().encodeToString(composeYaml.getBytes(StandardCharsets.UTF_8));
            remote.append("printf '%s' '").append(yB64).append("' | base64 -d > \"$dir/compose.yml\"; ");
        }
        if (envContent != null && !envContent.trim().isEmpty()) {
            String eB64 = Base64.getEncoder().encodeToString(envContent.getBytes(StandardCharsets.UTF_8));
            remote.append("printf '%s' '").append(eB64).append("' | base64 -d > \"$dir/.env\"; chmod 600 \"$dir/.env\"; ");
        }
        remote.append("docker compose -p ").append(FileGuard.shQuote(proj))
                .append(" -f \"$dir/compose.yml\" ").append(args).append(" 2>&1");
        return remote.toString();
    }

    static String buildRemoteComposeActionCommand(Arm64BuildWorkflow.BuildNode node, String projectName,
                                                  String composeYaml, String envContent, String composeArgs) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String remote = rawComposeActionScript(node, projectName, composeYaml, envContent, composeArgs);
        if (composeArgs != null && composeArgs.trim().startsWith("logs -f")) {
            return ClusterContext.wrapInteractive(node, remote);
        }
        return ClusterContext.wrapExec(node, remote);
    }

    static String buildBatchExecCommand(Arm64BuildWorkflow.BuildNode node, String rawCmd) {
        if (rawCmd == null || rawCmd.trim().isEmpty()) {
            throw new IllegalArgumentException("巡检命令不能为空");
        }
        String cmd = rawCmd.trim();
        if (cmd.length() > 1024 || cmd.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("巡检命令过长或包含非法字符");
        }
        return ClusterContext.wrapExec(node, cmd);
    }

    private static int parseIntSafe(String s) {
        if (s == null || s.isEmpty()) return 0;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return 0; }
    }
}
