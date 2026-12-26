package local.u39.containers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * v11.5.0 Pure-Java Lab Node & Kubernetes Read-Only Probe + Command Builder Engine.
 * - Zero android.* and zero org.json.* imports (parses all K8s JSON via MiniJson).
 * - All Pod troubleshooting commands escape user/cluster identifiers via DockerClient.shQuote.
 */
final class K8sProbeEngine {

    private static final String DELIM_CTX = "===U39_K8S_CTX===";
    private static final String DELIM_NODES = "===U39_K8S_NODES===";
    private static final String DELIM_PODS = "===U39_K8S_PODS===";
    private static final String DELIM_DEPLOY = "===U39_K8S_DEPLOY===";
    private static final String DELIM_SVC = "===U39_K8S_SVC===";
    private static final String DELIM_EP = "===U39_K8S_EP===";
    private static final String DELIM_EVENTS = "===U39_K8S_EVENTS===";
    private static final String DELIM_END = "===U39_K8S_END===";
    private static final int MAX_EVENTS = 60;

    private K8sProbeEngine() { }

    // =========================================================================
    // DATA MODELS
    // =========================================================================

    static final class LabHostRuntime {
        final String hostId;
        final boolean online;
        final long latencyMs;
        final String error;
        final int cpuPct;
        final int memUsedMb;
        final int memTotalMb;
        final int diskPct;
        final String load1;
        final String kubeletState;
        final String containerdState;
        final String etcdState;
        final String dockerState;
        final long checkedAtMs;

        LabHostRuntime(String hostId, boolean online, long latencyMs, String error,
                       int cpuPct, int memUsedMb, int memTotalMb, int diskPct, String load1,
                       String kubeletState, String containerdState, String etcdState, String dockerState,
                       long checkedAtMs) {
            this.hostId = hostId == null ? "" : hostId;
            this.online = online;
            this.latencyMs = latencyMs;
            this.error = error == null ? "" : error;
            this.cpuPct = cpuPct;
            this.memUsedMb = memUsedMb;
            this.memTotalMb = memTotalMb;
            this.diskPct = diskPct;
            this.load1 = load1 == null ? "" : load1;
            this.kubeletState = kubeletState == null ? "" : kubeletState;
            this.containerdState = containerdState == null ? "" : containerdState;
            this.etcdState = etcdState == null ? "" : etcdState;
            this.dockerState = dockerState == null ? "" : dockerState;
            this.checkedAtMs = checkedAtMs;
        }

        int memPct() {
            if (memTotalMb <= 0) return -1;
            return Math.min(100, Math.max(0, (int) Math.round(memUsedMb * 100.0 / memTotalMb)));
        }

        static LabHostRuntime offline(String hostId, long latencyMs, String error) {
            return new LabHostRuntime(hostId, false, latencyMs, error,
                    -1, 0, 0, -1, "", "", "", "", "", System.currentTimeMillis());
        }
    }

    static final class K8sNode {
        final String name;
        final String status;
        final String roles;
        final String version;
        final String cri;
        final String internalIp;
        final String taints;
        final int podCount;

        K8sNode(String name, String status, String roles, String version, String cri,
                String internalIp, String taints, int podCount) {
            this.name = safe(name);
            this.status = safe(status);
            this.roles = safe(roles);
            this.version = safe(version);
            this.cri = safe(cri);
            this.internalIp = safe(internalIp);
            this.taints = safe(taints);
            this.podCount = Math.max(0, podCount);
        }

        boolean isReady() {
            return status.startsWith("Ready");
        }
    }

    static final class K8sPod {
        final String namespace;
        final String name;
        final String ready;
        final String phase;
        final int restarts;
        final String nodeName;
        final String podIp;
        final String age;
        final boolean abnormal;
        final List<String> containers;

        K8sPod(String namespace, String name, String ready, String phase, int restarts,
               String nodeName, String podIp, String age, boolean abnormal, List<String> containers) {
            this.namespace = safe(namespace);
            this.name = safe(name);
            this.ready = safe(ready);
            this.phase = safe(phase);
            this.restarts = Math.max(0, restarts);
            this.nodeName = safe(nodeName);
            this.podIp = safe(podIp);
            this.age = safe(age);
            this.abnormal = abnormal;
            this.containers = containers == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(containers));
        }

        int severityRank() {
            if (!abnormal) return 10;
            String p = phase.toLowerCase(Locale.ROOT);
            if (p.contains("crashloop") || p.contains("oomkilled") || p.contains("failed") || p.contains("error")) {
                return 0;
            }
            if (p.contains("imagepull") || p.contains("errimage") || p.contains("configerror") || p.contains("evicted")) {
                return 1;
            }
            if (p.contains("pending") || p.contains("init") || p.contains("terminating") || p.contains("unknown")) {
                return 2;
            }
            return 3;
        }
    }

    static final class K8sDeployment {
        final String namespace;
        final String name;
        final int readyReplicas;
        final int desiredReplicas;
        final int availableReplicas;
        final String age;

        K8sDeployment(String namespace, String name, int readyReplicas, int desiredReplicas,
                      int availableReplicas, String age) {
            this.namespace = safe(namespace);
            this.name = safe(name);
            this.readyReplicas = Math.max(0, readyReplicas);
            this.desiredReplicas = Math.max(0, desiredReplicas);
            this.availableReplicas = Math.max(0, availableReplicas);
            this.age = safe(age);
        }

        boolean isHealthy() {
            return desiredReplicas == 0 || (readyReplicas >= desiredReplicas && availableReplicas >= desiredReplicas);
        }
    }

    static final class K8sService {
        final String namespace;
        final String name;
        final String type;
        final String clusterIp;
        final String ports;
        final int endpointCount;

        K8sService(String namespace, String name, String type, String clusterIp, String ports, int endpointCount) {
            this.namespace = safe(namespace);
            this.name = safe(name);
            this.type = safe(type);
            this.clusterIp = safe(clusterIp);
            this.ports = safe(ports);
            this.endpointCount = Math.max(0, endpointCount);
        }
    }

    static final class K8sEvent {
        final String type;
        final String namespace;
        final String reason;
        final String object;
        final String message;
        final int count;
        final String lastSeen;

        K8sEvent(String type, String namespace, String reason, String object,
                 String message, int count, String lastSeen) {
            this.type = safe(type);
            this.namespace = safe(namespace);
            this.reason = safe(reason);
            this.object = safe(object);
            this.message = safe(message);
            this.count = Math.max(1, count);
            this.lastSeen = safe(lastSeen);
        }

        boolean isWarning() {
            return "Warning".equalsIgnoreCase(type);
        }
    }

    static final class K8sSnapshot {
        final String kubectlFlavor;
        final String contextName;
        final long fetchedAtMs;
        final String error;
        final List<String> namespaces;
        final List<K8sNode> nodes;
        final List<K8sPod> pods;
        final List<K8sDeployment> deployments;
        final List<K8sService> services;
        final List<K8sEvent> events;

        K8sSnapshot(String kubectlFlavor, String contextName, long fetchedAtMs, String error,
                    List<String> namespaces, List<K8sNode> nodes, List<K8sPod> pods,
                    List<K8sDeployment> deployments, List<K8sService> services, List<K8sEvent> events) {
            this.kubectlFlavor = safe(kubectlFlavor);
            this.contextName = safe(contextName);
            this.fetchedAtMs = fetchedAtMs > 0 ? fetchedAtMs : System.currentTimeMillis();
            this.error = safe(error);
            this.namespaces = Collections.unmodifiableList(namespaces == null ? new ArrayList<String>() : new ArrayList<>(namespaces));
            this.nodes = Collections.unmodifiableList(nodes == null ? new ArrayList<K8sNode>() : new ArrayList<>(nodes));
            this.pods = Collections.unmodifiableList(pods == null ? new ArrayList<K8sPod>() : new ArrayList<>(pods));
            this.deployments = Collections.unmodifiableList(deployments == null ? new ArrayList<K8sDeployment>() : new ArrayList<>(deployments));
            this.services = Collections.unmodifiableList(services == null ? new ArrayList<K8sService>() : new ArrayList<>(services));
            this.events = Collections.unmodifiableList(events == null ? new ArrayList<K8sEvent>() : new ArrayList<>(events));
        }

        static K8sSnapshot failed(String kubectlFlavor, String error) {
            return new K8sSnapshot(kubectlFlavor, "", System.currentTimeMillis(), error,
                    null, null, null, null, null, null);
        }

        int readyNodeCount() {
            int c = 0;
            for (K8sNode n : nodes) if (n.isReady()) c++;
            return c;
        }

        int abnormalPodCount() {
            int c = 0;
            for (K8sPod p : pods) if (p.abnormal) c++;
            return c;
        }

        int warningEventCount() {
            int c = 0;
            for (K8sEvent e : events) if (e.isWarning()) c++;
            return c;
        }
    }

    // =========================================================================
    // SINGLE-NODE PROBE
    // =========================================================================

    static String buildNodeProbeScript() {
        return "echo U39_LAB_OK=1; "
                + "read _ u1 n1 s1 i1 w1 q1 sq1 st1 _ < /proc/stat 2>/dev/null || true; "
                + "sleep 0.15; "
                + "read _ u2 n2 s2 i2 w2 q2 sq2 st2 _ < /proc/stat 2>/dev/null || true; "
                + "t1=$((u1+n1+s1+i1+w1+q1+sq1+st1)); t2=$((u2+n2+s2+i2+w2+q2+sq2+st2)); "
                + "dt=$((t2-t1)); di=$(( (i2+w2)-(i1+w1) )); "
                + "if [ \"$dt\" -gt 0 ] 2>/dev/null; then cpu=$(( (dt-di)*100/dt )); else cpu=-1; fi; "
                + "echo U39_CPU=$cpu; "
                + "LOAD=$(cut -d' ' -f1 /proc/loadavg 2>/dev/null || echo ''); echo U39_LOAD=$LOAD; "
                + "MEM=$(free -m 2>/dev/null | awk '/^Mem:/{print $3\"|\"$2}'); echo U39_MEM=$MEM; "
                + "DISK=$(df -P / 2>/dev/null | awk 'NR==2{gsub(/%/,\"\",$5); print $5}'); echo U39_DISK=$DISK; "
                + "for svc in kubelet containerd etcd docker; do "
                + "st=$(systemctl is-active $svc 2>/dev/null || true); "
                + "[ -z \"$st\" ] && st='none'; "
                + "echo U39_SVC_${svc}=$st; "
                + "done";
    }

    static LabHostRuntime parseNodeProbeOutput(String hostId, String stdout, long latencyMs) {
        if (stdout == null || !stdout.contains("U39_LAB_OK=1")) {
            String err = (stdout == null || stdout.trim().isEmpty()) ? "节点未返回探测数据" : stdout.trim();
            if (err.length() > 160) err = err.substring(0, 160);
            return LabHostRuntime.offline(hostId, latencyMs, err);
        }
        int cpuPct = -1;
        int memUsed = 0;
        int memTotal = 0;
        int diskPct = -1;
        String load1 = "";
        String kubelet = "";
        String containerd = "";
        String etcd = "";
        String docker = "";

        for (String raw : stdout.replace("\r\n", "\n").split("\n")) {
            String ln = raw.trim();
            if (ln.startsWith("U39_CPU=")) {
                cpuPct = clampPct(parseInt(ln.substring(8), -1));
            } else if (ln.startsWith("U39_LOAD=")) {
                load1 = ln.substring(9).trim();
            } else if (ln.startsWith("U39_MEM=")) {
                String[] m = ln.substring(8).trim().split("\\|");
                if (m.length >= 2) {
                    memUsed = Math.max(0, parseInt(m[0], 0));
                    memTotal = Math.max(0, parseInt(m[1], 0));
                }
            } else if (ln.startsWith("U39_DISK=")) {
                diskPct = clampPct(parseInt(ln.substring(9), -1));
            } else if (ln.startsWith("U39_SVC_kubelet=")) {
                kubelet = normalizeSvcState(ln.substring(16));
            } else if (ln.startsWith("U39_SVC_containerd=")) {
                containerd = normalizeSvcState(ln.substring(19));
            } else if (ln.startsWith("U39_SVC_etcd=")) {
                etcd = normalizeSvcState(ln.substring(13));
            } else if (ln.startsWith("U39_SVC_docker=")) {
                docker = normalizeSvcState(ln.substring(15));
            }
        }
        return new LabHostRuntime(hostId, true, Math.max(1L, latencyMs), "",
                cpuPct, memUsed, memTotal, diskPct, load1,
                kubelet, containerd, etcd, docker, System.currentTimeMillis());
    }

    static LabHostRuntime probeHost(LabStore.LabHost host) {
        if (host == null) return LabHostRuntime.offline("", 0L, "节点为空");
        long t0 = System.currentTimeMillis();
        PtyClient.ExecResult res = NativeSshManager.shared().exec(host.toBuildNode(), buildNodeProbeScript(), 10_000, null);
        long elapsed = Math.max(1L, System.currentTimeMillis() - t0);
        if (res.exitCode != 0 && (res.output == null || !res.output.contains("U39_LAB_OK=1"))) {
            return LabHostRuntime.offline(host.id, elapsed, res.output);
        }
        return parseNodeProbeOutput(host.id, res.output, elapsed);
    }

    private static String normalizeSvcState(String s) {
        if (s == null) return "";
        String t = s.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty() || "none".equals(t) || "unknown".equals(t) || t.contains("could not be found")) return "";
        return t;
    }

    // =========================================================================
    // KUBECTL AUTO-DETECTION
    // =========================================================================

    static String buildKubectlDetectCmd() {
        return "if command -v kubectl >/dev/null 2>&1 && kubectl version --client >/dev/null 2>&1; then "
                + "if kubectl get --raw=/readyz >/dev/null 2>&1 || kubectl get nodes --request-timeout=4s >/dev/null 2>&1; then echo 'U39_KUBECTL=kubectl'; exit 0; fi; fi; "
                + "if sudo -n kubectl get nodes --request-timeout=4s >/dev/null 2>&1; then echo 'U39_KUBECTL=sudo -n kubectl'; exit 0; fi; "
                + "if command -v k3s >/dev/null 2>&1 && k3s kubectl get nodes --request-timeout=4s >/dev/null 2>&1; then echo 'U39_KUBECTL=k3s kubectl'; exit 0; fi; "
                + "if sudo -n k3s kubectl get nodes --request-timeout=4s >/dev/null 2>&1; then echo 'U39_KUBECTL=sudo -n k3s kubectl'; exit 0; fi; "
                + "if command -v microk8s >/dev/null 2>&1 && microk8s kubectl get nodes --request-timeout=4s >/dev/null 2>&1; then echo 'U39_KUBECTL=microk8s kubectl'; exit 0; fi; "
                + "if command -v kubectl >/dev/null 2>&1; then echo 'U39_KUBECTL=kubectl'; exit 0; fi; "
                + "echo 'U39_KUBECTL=NONE'";
    }

    static String parseKubectlDetectOutput(String stdout) {
        if (stdout == null) return "";
        for (String raw : stdout.replace("\r\n", "\n").split("\n")) {
            String ln = raw.trim();
            if (ln.startsWith("U39_KUBECTL=")) {
                String v = ln.substring("U39_KUBECTL=".length()).trim();
                return "NONE".equalsIgnoreCase(v) ? "" : v;
            }
        }
        return "";
    }

    static String detectKubectl(LabStore.LabHost controlHost) {
        if (controlHost == null) return "";
        PtyClient.ExecResult res = NativeSshManager.shared().exec(controlHost.toBuildNode(), buildKubectlDetectCmd(), 12_000, null);
        return parseKubectlDetectOutput(res.output);
    }

    // =========================================================================
    // K8S CLUSTER SNAPSHOT FETCH & PURE-JAVA MINIJSON PARSER
    // =========================================================================

    static String buildK8sSnapshotCmd(String kubectl) {
        String k = safeKubectlPrefix(kubectl);
        return "echo " + DELIM_CTX + "; " + k + " config current-context 2>/dev/null || true; "
                + "echo " + DELIM_NODES + "; " + k + " get nodes -o json --request-timeout=10s 2>/dev/null || echo '{}'; "
                + "echo " + DELIM_PODS + "; " + k + " get pods -A -o json --request-timeout=10s 2>/dev/null || echo '{}'; "
                + "echo " + DELIM_DEPLOY + "; " + k + " get deployments -A -o json --request-timeout=10s 2>/dev/null || echo '{}'; "
                + "echo " + DELIM_SVC + "; " + k + " get svc -A -o json --request-timeout=10s 2>/dev/null || echo '{}'; "
                + "echo " + DELIM_EP + "; " + k + " get endpoints -A -o json --request-timeout=10s 2>/dev/null || echo '{}'; "
                + "echo " + DELIM_EVENTS + "; " + k + " get events -A -o json --request-timeout=10s 2>/dev/null || echo '{}'; "
                + "echo " + DELIM_END;
    }

    static K8sSnapshot fetchK8sSnapshot(LabStore.LabHost controlHost, String cachedKubectl) {
        if (controlHost == null) {
            return K8sSnapshot.failed("", "请先指定控制面节点（Control Plane）");
        }
        String k = (cachedKubectl != null && !cachedKubectl.trim().isEmpty())
                ? cachedKubectl.trim()
                : detectKubectl(controlHost);
        if (k.isEmpty()) {
            return K8sSnapshot.failed("", "控制面节点未检测到可用的 kubectl / k3s / microk8s");
        }
        PtyClient.ExecResult res = NativeSshManager.shared().exec(controlHost.toBuildNode(), buildK8sSnapshotCmd(k), 25_000, null);
        if (res.output == null || !res.output.contains(DELIM_NODES)) {
            return K8sSnapshot.failed(k, res.output == null || res.output.trim().isEmpty()
                    ? "获取 K8s 快照失败" : res.output.trim());
        }
        return parseK8sSnapshot(k, res.output, System.currentTimeMillis());
    }

    static K8sSnapshot parseK8sSnapshot(String kubectlFlavor, String rawOutput, long nowMs) {
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return K8sSnapshot.failed(kubectlFlavor, "空输出");
        }
        String ctx = extractSection(rawOutput, DELIM_CTX, DELIM_NODES).trim();
        String nodesJson = extractSection(rawOutput, DELIM_NODES, DELIM_PODS);
        String podsJson = extractSection(rawOutput, DELIM_PODS, DELIM_DEPLOY);
        String deployJson = extractSection(rawOutput, DELIM_DEPLOY, DELIM_SVC);
        String svcJson = extractSection(rawOutput, DELIM_SVC, DELIM_EP);
        String epJson = extractSection(rawOutput, DELIM_EP, DELIM_EVENTS);
        String eventsJson = extractSection(rawOutput, DELIM_EVENTS, DELIM_END);
        return parseK8sSnapshot(kubectlFlavor, ctx, nodesJson, podsJson, deployJson, svcJson, epJson, eventsJson, nowMs);
    }

    static K8sSnapshot parseK8sSnapshot(String kubectlFlavor,
                                        String contextName,
                                        String nodesJson,
                                        String podsJson,
                                        String deployJson,
                                        String svcJson,
                                        String epJson,
                                        String eventsJson,
                                        long nowMs) {
        long ts = nowMs > 0 ? nowMs : System.currentTimeMillis();
        Set<String> nsSet = new LinkedHashSet<>();

        // 1. Parse Pods first so we can count pods per node
        List<K8sPod> pods = new ArrayList<>();
        Map<String, Integer> nodePodCounts = new HashMap<>();
        for (Map<String, Object> item : extractItems(podsJson)) {
            Map<String, Object> meta = MiniJson.optObject(item, "metadata");
            Map<String, Object> spec = MiniJson.optObject(item, "spec");
            Map<String, Object> status = MiniJson.optObject(item, "status");
            String ns = MiniJson.optString(meta, "namespace", "default");
            String name = MiniJson.optString(meta, "name", "");
            if (name.isEmpty()) continue;
            nsSet.add(ns);

            String nodeName = MiniJson.optString(spec, "nodeName", "");
            if (!nodeName.isEmpty()) {
                Integer cur = nodePodCounts.get(nodeName);
                nodePodCounts.put(nodeName, cur == null ? 1 : cur + 1);
            }
            String podIp = MiniJson.optString(status, "podIP", "");
            String rawPhase = MiniJson.optString(status, "phase", "Unknown");
            String age = formatAge(MiniJson.optString(meta, "creationTimestamp", ""), ts);

            List<String> containerNames = new ArrayList<>();
            List<Object> specContainers = MiniJson.optArray(spec, "containers");
            if (specContainers != null) {
                for (Object co : specContainers) {
                    if (co instanceof Map) {
                        @SuppressWarnings("unchecked")
                        String cn = MiniJson.optString((Map<String, Object>) co, "name", "");
                        if (!cn.isEmpty()) containerNames.add(cn);
                    }
                }
            }

            int totalContainers = containerNames.size();
            int readyContainers = 0;
            int restarts = 0;
            String detailedReason = "";

            // Check initContainerStatuses first for Init:* errors
            List<Object> initStatuses = MiniJson.optArray(status, "initContainerStatuses");
            if (initStatuses != null) {
                for (Object iso : initStatuses) {
                    if (!(iso instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> cs = (Map<String, Object>) iso;
                    restarts += MiniJson.optInt(cs, "restartCount", 0);
                    String r = extractContainerReason(cs);
                    if (!r.isEmpty() && detailedReason.isEmpty()) {
                        detailedReason = "Init:" + r;
                    }
                }
            }

            List<Object> cStatuses = MiniJson.optArray(status, "containerStatuses");
            if (cStatuses != null) {
                if (totalContainers == 0) totalContainers = cStatuses.size();
                for (Object cso : cStatuses) {
                    if (!(cso instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> cs = (Map<String, Object>) cso;
                    if (Boolean.TRUE.equals(cs.get("ready"))) readyContainers++;
                    restarts += MiniJson.optInt(cs, "restartCount", 0);
                    String r = extractContainerReason(cs);
                    if (!r.isEmpty() && detailedReason.isEmpty()) {
                        detailedReason = r;
                    }
                }
            }

            String deletionTs = MiniJson.optString(meta, "deletionTimestamp", "");
            String effectivePhase;
            if (!deletionTs.isEmpty()) {
                effectivePhase = "Terminating";
            } else if (!detailedReason.isEmpty()) {
                effectivePhase = detailedReason;
            } else {
                String statusReason = MiniJson.optString(status, "reason", "");
                effectivePhase = !statusReason.isEmpty() ? statusReason : rawPhase;
            }

            String readyStr = readyContainers + "/" + totalContainers;
            boolean isSucceeded = "Succeeded".equalsIgnoreCase(rawPhase) || "Completed".equalsIgnoreCase(effectivePhase);
            boolean isRunningOk = "Running".equalsIgnoreCase(rawPhase) && detailedReason.isEmpty()
                    && deletionTs.isEmpty() && (totalContainers == 0 || readyContainers == totalContainers);
            boolean abnormal = !isSucceeded && !isRunningOk;

            pods.add(new K8sPod(ns, name, readyStr, effectivePhase, restarts, nodeName, podIp, age, abnormal, containerNames));
        }

        // Sort pods: abnormal severity asc, restarts desc, namespace asc, name asc
        Collections.sort(pods, new Comparator<K8sPod>() {
            @Override
            public int compare(K8sPod a, K8sPod b) {
                int c = Integer.compare(a.severityRank(), b.severityRank());
                if (c != 0) return c;
                c = Integer.compare(b.restarts, a.restarts);
                if (c != 0) return c;
                c = a.namespace.compareTo(b.namespace);
                if (c != 0) return c;
                return a.name.compareTo(b.name);
            }
        });

        // 2. Parse Nodes
        List<K8sNode> nodes = new ArrayList<>();
        for (Map<String, Object> item : extractItems(nodesJson)) {
            Map<String, Object> meta = MiniJson.optObject(item, "metadata");
            Map<String, Object> spec = MiniJson.optObject(item, "spec");
            Map<String, Object> status = MiniJson.optObject(item, "status");
            String name = MiniJson.optString(meta, "name", "");
            if (name.isEmpty()) continue;

            boolean ready = false;
            List<Object> conds = MiniJson.optArray(status, "conditions");
            if (conds != null) {
                for (Object co : conds) {
                    if (!(co instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> cm = (Map<String, Object>) co;
                    if ("Ready".equals(MiniJson.optString(cm, "type", ""))) {
                        ready = "True".equalsIgnoreCase(MiniJson.optString(cm, "status", ""));
                    }
                }
            }
            boolean unschedulable = spec != null && Boolean.TRUE.equals(spec.get("unschedulable"));
            String nodeStatus = (ready ? "Ready" : "NotReady") + (unschedulable ? ",SchedulingDisabled" : "");

            // Roles from labels
            List<String> roles = new ArrayList<>();
            Map<String, Object> labels = MiniJson.optObject(meta, "labels");
            if (labels != null) {
                for (String key : labels.keySet()) {
                    if (key.startsWith("node-role.kubernetes.io/")) {
                        String role = key.substring("node-role.kubernetes.io/".length());
                        if (!role.isEmpty()) roles.add(role);
                    }
                }
            }
            Collections.sort(roles);
            String rolesStr = roles.isEmpty() ? "worker" : join(roles, ",");

            Map<String, Object> nodeInfo = MiniJson.optObject(status, "nodeInfo");
            String version = MiniJson.optString(nodeInfo, "kubeletVersion", "");
            String cri = MiniJson.optString(nodeInfo, "containerRuntimeVersion", "");

            String internalIp = "";
            List<Object> addrs = MiniJson.optArray(status, "addresses");
            if (addrs != null) {
                for (Object ao : addrs) {
                    if (!(ao instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> am = (Map<String, Object>) ao;
                    if ("InternalIP".equals(MiniJson.optString(am, "type", ""))) {
                        internalIp = MiniJson.optString(am, "address", "");
                        break;
                    }
                }
            }

            List<String> taintList = new ArrayList<>();
            List<Object> taints = MiniJson.optArray(spec, "taints");
            if (taints != null) {
                for (Object to : taints) {
                    if (!(to instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> tm = (Map<String, Object>) to;
                    String tk = MiniJson.optString(tm, "key", "");
                    String te = MiniJson.optString(tm, "effect", "");
                    if (!tk.isEmpty()) taintList.add(te.isEmpty() ? tk : (tk + ":" + te));
                }
            }
            int podCnt = nodePodCounts.containsKey(name) ? nodePodCounts.get(name) : 0;
            nodes.add(new K8sNode(name, nodeStatus, rolesStr, version, cri, internalIp, join(taintList, ", "), podCnt));
        }

        // 3. Parse Deployments
        List<K8sDeployment> deployments = new ArrayList<>();
        for (Map<String, Object> item : extractItems(deployJson)) {
            Map<String, Object> meta = MiniJson.optObject(item, "metadata");
            Map<String, Object> spec = MiniJson.optObject(item, "spec");
            Map<String, Object> status = MiniJson.optObject(item, "status");
            String ns = MiniJson.optString(meta, "namespace", "default");
            String name = MiniJson.optString(meta, "name", "");
            if (name.isEmpty()) continue;
            nsSet.add(ns);
            int desired = MiniJson.optInt(spec, "replicas", 1);
            int ready = MiniJson.optInt(status, "readyReplicas", 0);
            int avail = MiniJson.optInt(status, "availableReplicas", 0);
            String age = formatAge(MiniJson.optString(meta, "creationTimestamp", ""), ts);
            deployments.add(new K8sDeployment(ns, name, ready, desired, avail, age));
        }

        // 4. Parse Endpoints map (ns/name -> ready address count)
        Map<String, Integer> epCounts = new HashMap<>();
        for (Map<String, Object> item : extractItems(epJson)) {
            Map<String, Object> meta = MiniJson.optObject(item, "metadata");
            String ns = MiniJson.optString(meta, "namespace", "default");
            String name = MiniJson.optString(meta, "name", "");
            if (name.isEmpty()) continue;
            int cnt = 0;
            List<Object> subsets = MiniJson.optArray(item, "subsets");
            if (subsets != null) {
                for (Object so : subsets) {
                    if (!(so instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    List<Object> addrs = MiniJson.optArray((Map<String, Object>) so, "addresses");
                    if (addrs != null) cnt += addrs.size();
                }
            }
            epCounts.put(ns + "/" + name, cnt);
        }

        // 5. Parse Services
        List<K8sService> services = new ArrayList<>();
        for (Map<String, Object> item : extractItems(svcJson)) {
            Map<String, Object> meta = MiniJson.optObject(item, "metadata");
            Map<String, Object> spec = MiniJson.optObject(item, "spec");
            String ns = MiniJson.optString(meta, "namespace", "default");
            String name = MiniJson.optString(meta, "name", "");
            if (name.isEmpty()) continue;
            nsSet.add(ns);
            String type = MiniJson.optString(spec, "type", "ClusterIP");
            String clusterIp = MiniJson.optString(spec, "clusterIP", "");
            List<String> portStrs = new ArrayList<>();
            List<Object> ports = MiniJson.optArray(spec, "ports");
            if (ports != null) {
                for (Object po : ports) {
                    if (!(po instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> pm = (Map<String, Object>) po;
                    int port = MiniJson.optInt(pm, "port", 0);
                    int nodePort = MiniJson.optInt(pm, "nodePort", 0);
                    String proto = MiniJson.optString(pm, "protocol", "TCP");
                    if (port > 0) {
                        portStrs.add(nodePort > 0 ? (port + ":" + nodePort + "/" + proto) : (port + "/" + proto));
                    }
                }
            }
            int epCnt = epCounts.containsKey(ns + "/" + name) ? epCounts.get(ns + "/" + name) : 0;
            services.add(new K8sService(ns, name, type, clusterIp, join(portStrs, ","), epCnt));
        }

        // 6. Parse Events (Warning first, max 60)
        List<K8sEvent> events = new ArrayList<>();
        for (Map<String, Object> item : extractItems(eventsJson)) {
            Map<String, Object> meta = MiniJson.optObject(item, "metadata");
            Map<String, Object> involved = MiniJson.optObject(item, "involvedObject");
            String type = MiniJson.optString(item, "type", "Normal");
            String ns = MiniJson.optString(meta, "namespace",
                    MiniJson.optString(involved, "namespace", "default"));
            String reason = MiniJson.optString(item, "reason", "");
            String objKind = MiniJson.optString(involved, "kind", "");
            String objName = MiniJson.optString(involved, "name", "");
            String object = objKind.isEmpty() ? objName : (objKind + "/" + objName);
            String message = MiniJson.optString(item, "message", "");
            int count = MiniJson.optInt(item, "count", 1);
            String lastTs = MiniJson.optString(item, "lastTimestamp", "");
            if (lastTs.isEmpty()) lastTs = MiniJson.optString(item, "eventTime", "");
            if (lastTs.isEmpty()) lastTs = MiniJson.optString(meta, "creationTimestamp", "");
            String lastSeen = formatAge(lastTs, ts);
            events.add(new K8sEvent(type, ns, reason, object, message, count, lastSeen));
        }
        Collections.sort(events, new Comparator<K8sEvent>() {
            @Override
            public int compare(K8sEvent a, K8sEvent b) {
                if (a.isWarning() != b.isWarning()) return a.isWarning() ? -1 : 1;
                return Integer.compare(b.count, a.count);
            }
        });
        if (events.size() > MAX_EVENTS) {
            events = new ArrayList<>(events.subList(0, MAX_EVENTS));
        }

        List<String> sortedNs = new ArrayList<>(nsSet);
        Collections.sort(sortedNs);
        return new K8sSnapshot(kubectlFlavor, contextName, ts, "", sortedNs, nodes, pods, deployments, services, events);
    }

    private static String extractContainerReason(Map<String, Object> cs) {
        Map<String, Object> state = MiniJson.optObject(cs, "state");
        if (state != null) {
            Map<String, Object> waiting = MiniJson.optObject(state, "waiting");
            if (waiting != null) {
                String r = MiniJson.optString(waiting, "reason", "");
                if (!r.isEmpty()) return r;
            }
            Map<String, Object> terminated = MiniJson.optObject(state, "terminated");
            if (terminated != null) {
                int exitCode = MiniJson.optInt(terminated, "exitCode", 0);
                String r = MiniJson.optString(terminated, "reason", "");
                if (!r.isEmpty() && (!"Completed".equalsIgnoreCase(r) || exitCode != 0)) {
                    return r;
                }
            }
        }
        Map<String, Object> lastState = MiniJson.optObject(cs, "lastState");
        if (lastState != null && !Boolean.TRUE.equals(cs.get("ready"))) {
            Map<String, Object> term = MiniJson.optObject(lastState, "terminated");
            if (term != null) {
                String r = MiniJson.optString(term, "reason", "");
                if ("OOMKilled".equalsIgnoreCase(r)) return r;
            }
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractItems(String json) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (json == null) return out;
        String trimmed = json.trim();
        int idx = trimmed.indexOf('{');
        if (idx < 0) return out;
        trimmed = trimmed.substring(idx);
        try {
            Map<String, Object> root = MiniJson.parseObject(trimmed);
            List<Object> items = MiniJson.optArray(root, "items");
            if (items == null) return out;
            for (Object o : items) {
                if (o instanceof Map) out.add((Map<String, Object>) o);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static String extractSection(String raw, String startMarker, String endMarker) {
        int s = raw.indexOf(startMarker);
        if (s < 0) return "";
        s += startMarker.length();
        int e = raw.indexOf(endMarker, s);
        if (e < 0) return raw.substring(s);
        return raw.substring(s, e);
    }

    // =========================================================================
    // SINGLE-POD TROUBLESHOOTING COMMAND BUILDERS (shQuote SAFE)
    // =========================================================================

    static String buildPodLogsCmd(String kubectl, String ns, String pod, String container, boolean previous, int tail) {
        int safeTail = Math.max(10, Math.min(2000, tail > 0 ? tail : 120));
        StringBuilder sb = new StringBuilder();
        sb.append(safeKubectlPrefix(kubectl))
                .append(" logs -n ").append(DockerClient.shQuote(safe(ns)))
                .append(" ").append(DockerClient.shQuote(safe(pod)));
        if (container != null && !container.trim().isEmpty()) {
            sb.append(" -c ").append(DockerClient.shQuote(container.trim()));
        }
        if (previous) {
            sb.append(" --previous");
        }
        sb.append(" --tail=").append(safeTail).append(" 2>&1");
        return sb.toString();
    }

    static String buildPodDescribeCmd(String kubectl, String ns, String pod) {
        return safeKubectlPrefix(kubectl)
                + " describe pod -n " + DockerClient.shQuote(safe(ns))
                + " " + DockerClient.shQuote(safe(pod)) + " 2>&1";
    }

    static String buildPodYamlCmd(String kubectl, String ns, String pod) {
        return safeKubectlPrefix(kubectl)
                + " get pod -n " + DockerClient.shQuote(safe(ns))
                + " " + DockerClient.shQuote(safe(pod)) + " -o yaml 2>&1";
    }

    static String buildPodExecCmd(String kubectl, String ns, String pod, String container) {
        StringBuilder sb = new StringBuilder();
        sb.append(safeKubectlPrefix(kubectl))
                .append(" exec -it -n ").append(DockerClient.shQuote(safe(ns)))
                .append(" ").append(DockerClient.shQuote(safe(pod)));
        if (container != null && !container.trim().isEmpty()) {
            sb.append(" -c ").append(DockerClient.shQuote(container.trim()));
        }
        sb.append(" -- sh -c ").append(DockerClient.shQuote("command -v bash >/dev/null 2>&1 && exec bash || exec sh"));
        return sb.toString();
    }

    static String buildPodDeleteCmd(String kubectl, String ns, String pod) {
        return safeKubectlPrefix(kubectl)
                + " delete pod -n " + DockerClient.shQuote(safe(ns))
                + " " + DockerClient.shQuote(safe(pod)) + " 2>&1";
    }

    static String buildKubeletLogsCmd(int lines) {
        int n = Math.max(20, Math.min(500, lines > 0 ? lines : 80));
        return "(journalctl -u kubelet -n " + n + " --no-pager 2>/dev/null || "
                + "sudo -n journalctl -u kubelet -n " + n + " --no-pager 2>/dev/null || "
                + "journalctl -u k3s -n " + n + " --no-pager 2>/dev/null || "
                + "echo '未找到 kubelet/k3s systemd 日志（可能需要 sudo 权限）')";
    }

    private static String safeKubectlPrefix(String kubectl) {
        if (kubectl == null || kubectl.trim().isEmpty()) return "kubectl";
        String k = kubectl.trim();
        // Whitelist known safe prefixes; fall back to shQuote if custom
        if ("kubectl".equals(k) || "sudo -n kubectl".equals(k)
                || "k3s kubectl".equals(k) || "sudo -n k3s kubectl".equals(k)
                || "microk8s kubectl".equals(k)) {
            return k;
        }
        return DockerClient.shQuote(k);
    }

    // =========================================================================
    // HELPERS
    // =========================================================================

    static String formatAge(String isoTimestamp, long nowMs) {
        if (isoTimestamp == null || isoTimestamp.trim().isEmpty()) return "-";
        try {
            long ms = Instant.parse(isoTimestamp.trim()).toEpochMilli();
            long diffSec = Math.max(0L, (nowMs - ms) / 1000L);
            if (diffSec < 60) return diffSec + "s";
            if (diffSec < 3600) return (diffSec / 60) + "m";
            if (diffSec < 86400) return (diffSec / 3600) + "h";
            return (diffSec / 86400) + "d";
        } catch (Exception e) {
            return "-";
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static int clampPct(int v) {
        if (v < 0) return -1;
        return Math.min(100, v);
    }

    private static String join(List<String> list, String sep) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
