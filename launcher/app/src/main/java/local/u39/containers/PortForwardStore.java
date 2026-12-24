package local.u39.containers;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 1.3 Dynamic Port Forwarding Table & Endpoint Health Prober.
 * Manages Android localhost (127.0.0.1) <-> Guest UML <-> Container TCP mappings.
 * - Always reserves 39489 -> 18089 (PTY control channel).
 * - Preserves 39488 -> 18080 as default Web entry.
 * - Tracks boot-time active snapshot vs pending-restart edits (since QEMU SLIRP uses static -netdev).
 */
final class PortForwardStore {
    static final int RESERVED_HOST_PTY = 39489;
    static final int RESERVED_GUEST_PTY = 18089;
    static final int DEFAULT_HOST_WEB = 39488;
    static final int DEFAULT_GUEST_WEB = 18080;
    static final int MAX_MAPPINGS = 16;

    static final class Mapping {
        final int hostPort;
        final int guestPort;
        final String label;
        final String projectId;
        final String httpPath;
        final boolean lanExposed;
        final boolean enabled;

        Mapping(int hostPort, int guestPort, String label, String projectId,
                String httpPath, boolean lanExposed, boolean enabled) {
            this.hostPort = hostPort;
            this.guestPort = guestPort;
            this.label = sanitizeField(label, "服务 " + hostPort);
            this.projectId = sanitizeField(projectId, "");
            this.httpPath = sanitizeHttpPath(httpPath);
            this.lanExposed = lanExposed;
            this.enabled = enabled;
        }

        String bindAddress() { return lanExposed ? "0.0.0.0" : "127.0.0.1"; }
        String routerSpec() { return bindAddress() + ":" + hostPort + "-:" + guestPort; }
        String accessDisplay() { return "127.0.0.1:" + hostPort + httpPath; }
    }

    static final class ProbeResult {
        final int hostPort;
        final int guestPort;
        final boolean tcpOpen;
        final int httpCode; // -1 if not HTTP / failed
        final long latencyMs;
        final boolean healthy;
        final String summary;

        ProbeResult(int hostPort, int guestPort, boolean tcpOpen, int httpCode, long latencyMs, boolean healthy, String summary) {
            this.hostPort = hostPort;
            this.guestPort = guestPort;
            this.tcpOpen = tcpOpen;
            this.httpCode = httpCode;
            this.latencyMs = latencyMs;
            this.healthy = healthy;
            this.summary = summary;
        }
    }

    private final File file;
    private static volatile Set<String> activeBootSpecs = Collections.emptySet();

    PortForwardStore(File homeDir) {
        this.file = new File(homeDir, "ports.tsv");
    }

    static String sanitizeField(String s, String fallback) {
        if (s == null) return fallback;
        String clean = s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.length() > 64) clean = clean.substring(0, 64);
        return clean.isEmpty() ? fallback : clean;
    }

    static String sanitizeHttpPath(String path) {
        if (path == null) return "/";
        String p = path.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').trim();
        if (p.isEmpty()) return "/";
        if (!p.startsWith("/")) p = "/" + p;
        if (p.length() > 128) p = p.substring(0, 128);
        return p;
    }

    static String validatePorts(int hostPort, int guestPort) {
        if (hostPort < 1024 || hostPort > 65535) return "Android 端口必须在 1024–65535 之间";
        if (hostPort == RESERVED_HOST_PTY) return "39489 为系统 PTY 控制通道保留端口，不可占用";
        if (guestPort < 1 || guestPort > 65535) return "客体端口必须在 1–65535 之间";
        if (guestPort == RESERVED_GUEST_PTY) return "18089 为客体 PTY 控制通道保留端口，不可占用";
        return null;
    }

    synchronized List<Mapping> list() {
        List<Mapping> out = new ArrayList<>();
        if (file.isFile()) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.trim().isEmpty() || line.startsWith("#")) continue;
                    String[] parts = line.split("\t", -1);
                    if (parts.length < 2) continue;
                    try {
                        int hp = Integer.parseInt(parts[0].trim());
                        int gp = Integer.parseInt(parts[1].trim());
                        if (validatePorts(hp, gp) != null) continue;
                        String label = parts.length > 2 ? parts[2] : "";
                        String pid = parts.length > 3 ? parts[3] : "";
                        String path = parts.length > 4 ? parts[4] : "/";
                        boolean lan = parts.length > 5 && "1".equals(parts[5].trim());
                        boolean en = parts.length <= 6 || !"0".equals(parts[6].trim());
                        out.add(new Mapping(hp, gp, label, pid, path, lan, en));
                    } catch (NumberFormatException ignored) { }
                }
            } catch (IOException ignored) { }
        }
        if (out.isEmpty()) {
            out.add(new Mapping(DEFAULT_HOST_WEB, DEFAULT_GUEST_WEB, "默认 Web 服务", "", "/", false, true));
        }
        return out;
    }

    synchronized void save(List<Mapping> list) throws IOException {
        File tmp = new File(file.getParentFile(), "ports.tsv.tmp");
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
            bw.write("# hostPort\tguestPort\tlabel\tprojectId\thttpPath\tlanExposed\tenabled\n");
            for (Mapping m : list) {
                bw.write(m.hostPort + "\t" + m.guestPort + "\t" + m.label + "\t" + m.projectId
                        + "\t" + m.httpPath + "\t" + (m.lanExposed ? "1" : "0") + "\t" + (m.enabled ? "1" : "0") + "\n");
            }
        }
        if (file.exists() && !file.delete()) throw new IOException("无法更新端口表");
        if (!tmp.renameTo(file)) throw new IOException("端口表原子写入失败");
    }

    synchronized String addOrUpdate(int hostPort, int guestPort, String label, String projectId,
                                    String httpPath, boolean lanExposed) throws IOException {
        String err = validatePorts(hostPort, guestPort);
        if (err != null) return err;
        List<Mapping> cur = list();
        for (Mapping m : cur) {
            if (m.hostPort == hostPort) return "Android 端口 " + hostPort + " 已被「" + m.label + "」占用";
            if (m.guestPort == guestPort) return "客体端口 " + guestPort + " 已被「" + m.label + "」占用";
        }
        if (cur.size() >= MAX_MAPPINGS) return "最多支持 " + MAX_MAPPINGS + " 条自定义端口转发";
        cur.add(new Mapping(hostPort, guestPort, label, projectId, httpPath, lanExposed, true));
        save(cur);
        return null;
    }

    synchronized boolean removeByHostPort(int hostPort) throws IOException {
        List<Mapping> cur = list();
        boolean removed = false;
        Iterator<Mapping> it = cur.iterator();
        while (it.hasNext()) {
            if (it.next().hostPort == hostPort) {
                it.remove();
                removed = true;
            }
        }
        if (removed) save(cur);
        return removed;
    }

    /** v6.2 Toggles lanExposed (127.0.0.1 vs 0.0.0.0) for an existing port mapping atomically. */
    synchronized boolean setLanExposed(int hostPort, boolean lanExposed) throws IOException {
        List<Mapping> cur = list();
        List<Mapping> next = new ArrayList<>(cur.size());
        boolean changed = false;
        for (Mapping m : cur) {
            if (m.hostPort == hostPort) {
                if (m.lanExposed != lanExposed) changed = true;
                next.add(new Mapping(m.hostPort, m.guestPort, m.label, m.projectId, m.httpPath, lanExposed, m.enabled));
            } else {
                next.add(m);
            }
        }
        if (changed) save(next);
        return changed;
    }

    synchronized int[] suggestNextPair() {
        List<Mapping> cur = list();
        Set<Integer> usedH = new HashSet<>();
        Set<Integer> usedG = new HashSet<>();
        usedH.add(RESERVED_HOST_PTY);
        usedG.add(RESERVED_GUEST_PTY);
        for (Mapping m : cur) {
            usedH.add(m.hostPort);
            usedG.add(m.guestPort);
        }
        int hp = 39490;
        int gp = 18090;
        while (usedH.contains(hp) || !isLocalPortFree(hp)) {
            hp++;
            if (hp > 65000) { hp = 39490; break; }
        }
        while (usedG.contains(gp)) {
            gp++;
            if (gp > 65000) { gp = 18090; break; }
        }
        return new int[]{hp, gp};
    }

    static boolean isLocalPortFree(int hostPort) {
        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(false);
            ss.bind(new InetSocketAddress("127.0.0.1", hostPort));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Build U39_HOSTFWDS string for librouter.so and record active snapshot for this boot session. */
    synchronized String prepareRouterEnvAndSnapshot() {
        List<Mapping> cur = list();
        StringBuilder sb = new StringBuilder();
        Set<String> snap = new LinkedHashSet<>();
        for (Mapping m : cur) {
            if (!m.enabled) continue;
            if (validatePorts(m.hostPort, m.guestPort) != null) continue;
            String spec = m.routerSpec();
            if (sb.length() > 0) sb.append(',');
            sb.append(spec);
            snap.add(spec);
            if (snap.size() >= MAX_MAPPINGS) break;
        }
        if (sb.length() == 0) {
            String def = "127.0.0.1:" + DEFAULT_HOST_WEB + "-:" + DEFAULT_GUEST_WEB;
            sb.append(def);
            snap.add(def);
        }
        activeBootSpecs = Collections.unmodifiableSet(snap);
        return sb.toString();
    }

    static void clearActiveSnapshot() {
        activeBootSpecs = Collections.emptySet();
    }

    static boolean isActiveInCurrentBoot(Mapping m) {
        return activeBootSpecs.contains(m.routerSpec());
    }

    static String runtimeStatus(Mapping m, boolean vmRunning) {
        if (!vmRunning) return "停机（下次启动生效）";
        return isActiveInCurrentBoot(m) ? "生效中" : "待重启 Linux 生效";
    }

    /** Real background TCP + HTTP health check (never conflates TCP open with HTTP 200). */
    static ProbeResult probeEndpoint(Mapping m, int timeoutMs) {
        long start = System.currentTimeMillis();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", m.hostPort), timeoutMs);
        } catch (IOException e) {
            return new ProbeResult(m.hostPort, m.guestPort, false, -1,
                    System.currentTimeMillis() - start, false, "端口未监听");
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http", "127.0.0.1", m.hostPort, m.httpPath);
            conn = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            long ms = System.currentTimeMillis() - start;
            boolean ok = code >= 200 && code < 400;
            return new ProbeResult(m.hostPort, m.guestPort, true, code, ms, ok,
                    (ok ? "HTTP " + code + " 健康" : "HTTP " + code + " 异常") + " (" + ms + "ms)");
        } catch (IOException e) {
            long ms = System.currentTimeMillis() - start;
            return new ProbeResult(m.hostPort, m.guestPort, true, -1, ms, false,
                    "TCP 可达 / HTTP 未响应 (" + ms + "ms)");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** v6.3.1 Appends non-default instance web port only if absent and below router rule cap (16). */
    static String appendInstanceWebPortIfNeeded(String hostFwds, boolean isDefault, int webPort) {
        String base = hostFwds == null ? "" : hostFwds.trim();
        if (isDefault || webPort <= 0 || webPort == InstanceStore.DEFAULT_WEB_PORT) return base;
        String needle = ":" + webPort + "-:";
        if (base.contains(needle)) return base;
        int count = 0;
        if (!base.isEmpty()) {
            for (String part : base.split(",")) {
                if (!part.trim().isEmpty()) count++;
            }
        }
        if (count >= 16) return base;
        String rule = "127.0.0.1:" + webPort + "-:18080";
        return base.isEmpty() ? rule : (base + "," + rule);
    }
}
