package local.u39.containers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * v10.0.0 Pure-Java Strongly-Typed Ops Tool Registry (14 tools across L0/L1/L2).
 * - Zero Android/org.json dependencies (uses MiniJson).
 * - Dispatches cleanly through ClusterStateStore / ClusterExec / DockerClient / ServerOpsToolbox / FileManagerOps.
 * - Never exposes passwords or private keys to the LLM.
 * - Redacts secrets and truncates oversized outputs (<= 8 KiB) to protect context budget.
 */
final class OpsToolRegistry {
    static final int MAX_OUTPUT_CHARS = 8192;

    interface RuntimeBridge {
        ClusterStateStore clusterStateStore();
        List<Arm64BuildWorkflow.BuildNode> allNodes();
        Arm64BuildWorkflow.BuildNode activeNode();
        boolean isUmlRunning();
        String umlSessionToken();
        PortForwardStore portForwardStore();
        SshTunnelStore sshTunnelStore();
        String toggleUml(boolean wantRunning);
        String navigateApp(String target, String nodeId);
        void onAfterMutation(String nodeId, String toolName);
        default LabStore labStore() { return null; }
        default String activeLabEnvId() { return ""; }
        default K8sProbeEngine.K8sSnapshot latestK8sSnapshot(String envId) { return null; }
    }

    static final class ToolExecResult {
        final boolean ok;
        final String output;

        ToolExecResult(boolean ok, String output) {
            this.ok = ok;
            this.output = output == null ? "" : output;
        }
    }

    private final RuntimeBridge bridge;

    OpsToolRegistry(RuntimeBridge bridge) {
        this.bridge = bridge;
    }

    static String truncateOutput(String text, int maxChars) {
        if (text == null) return "";
        int limit = Math.max(200, maxChars);
        if (text.length() <= limit) return text;
        int head = (int) (limit * 0.67);
        int tail = limit - head - 80;
        if (tail < 64) tail = 64;
        if (head + tail >= text.length()) return text;
        int omitted = text.length() - head - tail;
        return text.substring(0, head)
                + "\n…[已省略 " + omitted + " 字符，总长 " + text.length() + "]…\n"
                + text.substring(text.length() - tail);
    }

    static String displayName(String toolName) {
        if (toolName == null) return "未知工具";
        String trimmed = toolName.trim();
        if (trimmed.startsWith("mcp__")) {
            McpServerStore.ToolRef ref = McpServerStore.decodeOpenAiToolName(trimmed);
            if (ref != null && !ref.toolName.isEmpty()) {
                return "MCP · " + ref.toolName;
            }
            return "MCP · " + McpServerStore.stripToolPrefix(trimmed);
        }
        switch (trimmed) {
            case "probe_cluster": return "全集群实时探活";
            case "cluster_status": return "读取集群缓存";
            case "node_telemetry": return "采集节点深度遥测";
            case "docker_list": return "列出容器与镜像";
            case "docker_logs": return "读取容器日志";
            case "systemd_inspect": return "排查 Systemd 服务";
            case "fs_list": return "浏览目录";
            case "fs_read": return "读取文件";
            case "fs_search": return "搜索文件";
            case "network_ports": return "检查端口与隧道";
            case "home_gateway_status": return "检查回家网关与组网";
            case "lab_status": return "查看测试场状态";
            case "k8s_inspect": return "K8s 集群只读诊断";
            case "lab_hypervisor_list": return "扫描测试场宿主机虚拟机";
            case "app_navigate": return "联动控制台界面";
            case "docker_action": return "容器启停重启";
            case "service_action": return "操作 Systemd 服务";
            case "fs_write": return "写入配置文件";
            case "uml_control": return "控制本机 UML";
            case "run_shell": return "执行 Shell 命令";
            case "host_power": return "远端电源控制";
            default: return toolName;
        }
    }

    static List<Object> buildOpenAiToolsSchema() {
        List<Object> tools = new ArrayList<>();
        tools.add(fnTool("probe_cluster",
                "【推荐优先调用】并发通过原生 SSH 实时探活全部远端服务器（或指定节点），拉取最新 CPU/内存/磁盘/温度/GPU/容器/异常 systemd，并同步刷新控制台界面与缓存。",
                MiniJson.obj("nodeId", str("可选：'all'（默认，探活全部远端节点）或指定节点 ID/名称")), req()));
        tools.add(fnTool("cluster_status",
                "读取全集群（平板本机 UML + 全部远端 Linux 节点）当前缓存快照（0ms）。注意：标记为「未探活」的节点仅表示本轮尚未检测，不代表失联，请先调用 probe_cluster。",
                MiniJson.obj(), req()));
        tools.add(fnTool("node_telemetry",
                "主动在指定节点（默认当前目标）采集 OS、负载、CPU/内存/磁盘、Top 5 进程与 docker stats。输出首行明确标注真实目标节点。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称、'local-uml' 或 'active'")), req()));
        tools.add(fnTool("docker_list",
                "列出指定节点上的 Docker 容器（运行态/已停止）与镜像概要。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称、'local-uml' 或 'active'")), req()));
        tools.add(fnTool("docker_logs",
                "读取指定节点某个容器的最近日志。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称、'local-uml' 或 'active'"),
                        "container", str("容器名称或 ID"),
                        "tail", num("日志行数，默认 80，最大 200")),
                req("container")));
        tools.add(fnTool("systemd_inspect",
                "查看指定节点的 systemd 服务列表（默认仅看异常 failed 单元），或指定 unit 读取 journalctl 最近日志。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称、'local-uml' 或 'active'"),
                        "unit", str("可选，systemd 单元名，提供时读取该单元日志"),
                        "filter", str("可选，'failed'（默认）或 'all'")),
                req()));
        tools.add(fnTool("fs_list",
                "列出指定节点某目录下的文件与子目录。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称、'local-uml' 或 'active'"),
                        "path", str("绝对路径，默认本机 /persist 或远端 ~")),
                req()));
        tools.add(fnTool("fs_read",
                "安全读取指定节点的文本文件（上限 64 KiB，禁止读取 shadow/私钥等敏感文件）。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称、'local-uml' 或 'active'"),
                        "path", str("文件绝对路径")),
                req("path")));
        tools.add(fnTool("fs_search",
                "在指定节点某目录下按文件名关键词搜索（最多返回 60 条路径）。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称、'local-uml' 或 'active'"),
                        "path", str("搜索根目录绝对路径"),
                        "keyword", str("文件名关键词")),
                req("keyword")));
        tools.add(fnTool("network_ports",
                "查看平板本机 UML 端口转发规则与已配置的 SSH 隧道列表。",
                MiniJson.obj(), req()));
        tools.add(fnTool("home_gateway_status",
                "查看 U39 平板「回家网关」（EasyTier 2.6.4 + Mint Mihomo）当前在线状态、在家/在外判定、本地代理端口及 EasyTier 对等节点（P2P/中继与延迟）。",
                MiniJson.obj(), req()));
        tools.add(fnTool("lab_status",
                "查看 U39「测试场（Lab）」全部实验环境概览，或查看指定/当前活跃测试场的节点列表与最新 K8s 健康摘要（与生产集群严格隔离）。",
                MiniJson.obj("envId", str("可选：测试场 ID 或名称；留空则展示所有测试场及当前活跃测试场详情")),
                req()));
        tools.add(fnTool("k8s_inspect",
                "【L0 只读】在当前或指定测试场的 K8s/K3s 控制面节点上执行只读诊断（overview/nodes/pods/services/events/describe_pod/pod_logs）。",
                MiniJson.obj(
                        "envId", str("可选：测试场 ID 或名称，默认当前活跃测试场"),
                        "action", str("overview | nodes | pods | services | events | describe_pod | pod_logs"),
                        "namespace", str("可选：命名空间；describe_pod/pod_logs 时建议提供"),
                        "pod", str("describe_pod / pod_logs 时必填：Pod 名称"),
                        "container", str("pod_logs 可选：容器名"),
                        "previous", str("pod_logs 可选：'true' 查看上次崩溃退出容器日志"),
                        "tail", num("pod_logs 可选：日志行数，默认 80")),
                req("action")));
        tools.add(fnTool("lab_hypervisor_list",
                "【L0 只读】扫描当前或指定测试场绑定的宿主机（Ubuntu KVM / Mac VMPal）上的虚拟机列表、运行状态与发现的 IP 地址。",
                MiniJson.obj("envId", str("可选：测试场 ID 或名称，默认当前活跃测试场")),
                req()));
        tools.add(fnTool("app_navigate",
                "切换 U39 控制台当前显示页面或打开对比/详情抽屉。",
                MiniJson.obj("target", str("overview | cluster | lab | containers | compose | images | terminal | files | network | settings | cluster_compare | node_detail"),
                        "nodeId", str("可选：同时切换目标节点或指定 node_detail 的节点 ID/名称")),
                req("target")));
        tools.add(fnTool("docker_action",
                "【L1 变更】对指定节点上的容器执行 start、stop 或 restart。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称，或 'active'"),
                        "container", str("容器名称或 ID"),
                        "action", str("仅允许 start | stop | restart")),
                req("container", "action")));
        tools.add(fnTool("service_action",
                "【L1 变更】对指定节点的 systemd 服务执行 start、stop、restart 或 reset-failed。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称，或 'active'"),
                        "unit", str("systemd 单元名"),
                        "action", str("仅允许 start | stop | restart | reset-failed")),
                req("unit", "action")));
        tools.add(fnTool("fs_write",
                "【L1 变更】向指定节点的非受保护路径安全写入文本配置（上限 64 KiB）。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称，或 'active'"),
                        "path", str("目标绝对路径"),
                        "content", str("要写入的完整文本内容")),
                req("path", "content")));
        tools.add(fnTool("uml_control",
                "【L1 变更】启动或停止平板本机 UML Linux 虚拟机。",
                MiniJson.obj("action", str("仅允许 start | stop")),
                req("action")));
        tools.add(fnTool("run_shell",
                "【兜底 Shell】在指定节点执行单条 Linux 命令。纯只读命令自动放行，未知/写操作/组合命令需人工审批，破坏性命令硬拦截。",
                MiniJson.obj("nodeId", str("目标节点 ID、名称，或 'active'"),
                        "command", str("要执行的命令")),
                req("command")));
        tools.add(fnTool("host_power",
                "【L2 高危】控制远端服务器电源（reboot / suspend / shutdown），每次必须人工红色确认。",
                MiniJson.obj("nodeId", str("目标远端节点 ID 或名称"),
                        "action", str("仅允许 reboot | suspend | shutdown")),
                req("nodeId", "action")));
        return tools;
    }

    Arm64BuildWorkflow.BuildNode resolveNode(String nodeIdOrName) {
        String key = nodeIdOrName == null ? "" : nodeIdOrName.trim();
        Arm64BuildWorkflow.BuildNode active = bridge != null ? bridge.activeNode() : Arm64BuildWorkflow.BuildNode.localUml();
        if (key.isEmpty() || "active".equalsIgnoreCase(key) || "current".equalsIgnoreCase(key)) {
            return active != null ? active : Arm64BuildWorkflow.BuildNode.localUml();
        }
        if ("local".equalsIgnoreCase(key) || Arm64BuildWorkflow.LOCAL_NODE_ID.equalsIgnoreCase(key)) {
            return Arm64BuildWorkflow.BuildNode.localUml();
        }
        if (bridge != null) {
            List<Arm64BuildWorkflow.BuildNode> all = bridge.allNodes();
            if (all != null) {
                for (Arm64BuildWorkflow.BuildNode n : all) {
                    if (n == null) continue;
                    if (key.equalsIgnoreCase(n.id) || key.equalsIgnoreCase(n.name) || key.equalsIgnoreCase(n.host)) {
                        return n;
                    }
                }
            }
        }
        return null;
    }

    ToolExecResult execute(String toolName, Map<String, Object> args) {
        String tool = toolName == null ? "" : toolName.trim();
        Map<String, Object> safeArgs = args == null ? new LinkedHashMap<String, Object>() : args;
        try {
            ToolExecResult raw = dispatch(tool, safeArgs);
            String cleaned = truncateOutput(OpsPageContext.redactSecrets(raw.output), MAX_OUTPUT_CHARS);
            return new ToolExecResult(raw.ok, cleaned);
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            return new ToolExecResult(false, OpsPageContext.redactSecrets("执行异常: " + msg));
        }
    }

    private ToolExecResult dispatch(String tool, Map<String, Object> args) {
        if ("cluster_status".equals(tool)) return runClusterStatus();
        if ("probe_cluster".equals(tool)) return runProbeCluster(MiniJson.optString(args, "nodeId", "all"));
        if ("network_ports".equals(tool)) return runNetworkPorts();
        if ("home_gateway_status".equals(tool)) return runHomeGatewayStatus();
        if ("lab_status".equals(tool)) return runLabStatus(MiniJson.optString(args, "envId", ""));
        if ("k8s_inspect".equals(tool)) return runK8sInspect(args);
        if ("lab_hypervisor_list".equals(tool)) return runLabHypervisorList(MiniJson.optString(args, "envId", ""));
        if ("app_navigate".equals(tool)) {
            String target = MiniJson.optString(args, "target", "").trim();
            String nid = MiniJson.optString(args, "nodeId", "").trim();
            String res = bridge.navigateApp(target, nid);
            return new ToolExecResult(true, res == null || res.isEmpty() ? ("已切换到 " + target) : res);
        }
        if ("uml_control".equals(tool)) {
            String act = MiniJson.optString(args, "action", "").trim().toLowerCase(Locale.ROOT);
            boolean start = "start".equals(act);
            if (!start && !"stop".equals(act)) return new ToolExecResult(false, "仅支持 start 或 stop");
            String msg = bridge.toggleUml(start);
            bridge.onAfterMutation(Arm64BuildWorkflow.LOCAL_NODE_ID, tool);
            return new ToolExecResult(true, msg);
        }

        Arm64BuildWorkflow.BuildNode node = resolveNode(MiniJson.optString(args, "nodeId", "active"));
        if (node == null) {
            return new ToolExecResult(false, "未找到匹配节点: " + MiniJson.optString(args, "nodeId", ""));
        }
        boolean remote = ClusterContext.isRemote(node);
        if (!ClusterExec.isTargetReady(node, bridge.isUmlRunning())) {
            return new ToolExecResult(false, remote
                    ? ("远端节点 " + node.name + " 当前未连接")
                    : "本机 UML 虚拟机未启动，请先调用 uml_control(start) 或在侧栏启动");
        }
        String tok = bridge.umlSessionToken();

        switch (tool) {
            case "node_telemetry": {
                String script = "uname -srmo; uptime; echo '--- MEM ---'; free -m 2>/dev/null || cat /proc/meminfo | head -n 6; "
                        + "echo '--- DISK ---'; df -h / 2>/dev/null; "
                        + "echo '--- TOP5 ---'; (ps -eo pid,pcpu,pmem,comm --sort=-%cpu 2>/dev/null || ps -eo pid,pcpu,pmem,comm) | head -n 6; "
                        + "echo '--- DOCKER ---'; (docker stats --no-stream --format '{{.Name}}|CPU={{.CPUPerc}}|MEM={{.MemUsage}}|NET={{.NetIO}}' 2>/dev/null | head -n 12 || echo 'NO_DOCKER')";
                return execNode(tok, node, script, remote ? 15000 : 10000);
            }
            case "docker_list": {
                String cmd = "echo '--- CONTAINERS ---'; docker ps -a --format '{{.Names}}\t{{.Image}}\t{{.Status}}\t{{.Ports}}' 2>&1; "
                        + "echo '--- IMAGES ---'; docker images --format '{{.Repository}}:{{.Tag}}\t{{.Size}}' 2>&1 | head -n 30";
                return execNode(tok, node, cmd, remote ? 15000 : 10000);
            }
            case "docker_logs": {
                String cont = MiniJson.optString(args, "container", "").trim();
                if (!isSafeContainerRef(cont)) return new ToolExecResult(false, "容器名或 ID 非法: " + cont);
                int tail = Math.max(10, Math.min(200, MiniJson.optInt(args, "tail", 80)));
                String cmd = "docker logs --tail " + tail + " " + DockerClient.shQuote(cont) + " 2>&1";
                return execNode(tok, node, cmd, remote ? 15000 : 10000);
            }
            case "systemd_inspect": {
                String unit = MiniJson.optString(args, "unit", "").trim();
                if (!unit.isEmpty()) {
                    String cmd = ServerOpsToolbox.rawServiceLogsScript(unit, 80);
                    return execNode(tok, node, cmd, remote ? 15000 : 10000);
                }
                String filter = MiniJson.optString(args, "filter", "failed").trim().toLowerCase(Locale.ROOT);
                String cmd = "all".equals(filter)
                        ? "LC_ALL=C systemctl list-units --plain --no-legend --no-pager --type=service,socket,timer,mount,path 2>&1 | head -n 60"
                        : "LC_ALL=C systemctl --failed --plain --no-legend --no-pager 2>&1 | head -n 40";
                return execNode(tok, node, cmd, remote ? 12000 : 8000);
            }
            case "fs_list": {
                String path = MiniJson.optString(args, "path", "").trim();
                if (path.isEmpty()) path = ClusterContext.defaultBrowseDir(node);
                String cmd = "ls -la -- " + DockerClient.shQuote(FileManagerOps.normalizePath(path)) + " 2>&1 | head -n 80";
                return execNode(tok, node, cmd, remote ? 12000 : 8000);
            }
            case "fs_read": {
                String path = MiniJson.optString(args, "path", "").trim();
                if (OpsApprovalGate.isSensitiveReadPath(path)) {
                    return new ToolExecResult(false, "安全策略拒绝读取敏感路径: " + path);
                }
                String norm = FileManagerOps.normalizePath(path);
                if (norm.isEmpty() || !norm.startsWith("/")) return new ToolExecResult(false, "必须提供绝对路径");
                String cmd = "head -c " + FileGuard.MAX_EDIT_BYTES + " -- " + DockerClient.shQuote(norm) + " 2>&1";
                return execNode(tok, node, cmd, remote ? 12000 : 8000);
            }
            case "fs_search": {
                String base = MiniJson.optString(args, "path", "").trim();
                if (base.isEmpty()) base = ClusterContext.defaultBrowseDir(node);
                String kw = MiniJson.optString(args, "keyword", "").trim();
                if (kw.isEmpty()) return new ToolExecResult(false, "搜索关键词不能为空");
                String cmd = FileManagerOps.buildSearchCommand(base, kw);
                return execNode(tok, node, cmd, remote ? 15000 : 10000);
            }
            case "docker_action": {
                String cont = MiniJson.optString(args, "container", "").trim();
                String act = MiniJson.optString(args, "action", "").trim().toLowerCase(Locale.ROOT);
                if (!isSafeContainerRef(cont)) return new ToolExecResult(false, "容器名或 ID 非法: " + cont);
                if (!("start".equals(act) || "stop".equals(act) || "restart".equals(act))) {
                    return new ToolExecResult(false, "不支持的容器动作: " + act);
                }
                String cmd = "docker " + act + " " + DockerClient.shQuote(cont) + " 2>&1";
                ToolExecResult res = execNode(tok, node, cmd, remote ? 25000 : 20000);
                if (res.ok) bridge.onAfterMutation(node.id, tool);
                return res;
            }
            case "service_action": {
                String unit = MiniJson.optString(args, "unit", "").trim();
                String act = MiniJson.optString(args, "action", "").trim().toLowerCase(Locale.ROOT);
                String cmd;
                if ("reset-failed".equals(act)) {
                    cmd = ServerOpsToolbox.rawServiceResetFailedScript(unit);
                } else if ("start".equals(act) || "stop".equals(act) || "restart".equals(act)) {
                    String qu = FileGuard.shQuote(ServerOpsToolbox.validateSystemdUnit(unit));
                    cmd = "(systemctl " + act + " " + qu + " 2>&1 || sudo -n systemctl " + act + " " + qu + " 2>&1)";
                } else {
                    return new ToolExecResult(false, "不支持的服务动作: " + act);
                }
                ToolExecResult res = execNode(tok, node, cmd, remote ? 20000 : 12000);
                if (res.ok) bridge.onAfterMutation(node.id, tool);
                return res;
            }
            case "fs_write": {
                String path = MiniJson.optString(args, "path", "").trim();
                String content = MiniJson.optString(args, "content", "");
                if (!FileManagerOps.isBatchPathAllowed(path, remote)) {
                    return new ToolExecResult(false, "受保护或非法路径，禁止写入: " + path);
                }
                byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > FileGuard.MAX_EDIT_BYTES) {
                    return new ToolExecResult(false, "内容超过 64 KiB 安全上限");
                }
                String b64 = Base64.getEncoder().encodeToString(bytes);
                String qPath = DockerClient.shQuote(FileManagerOps.normalizePath(path));
                String cmd = "printf '%s' " + DockerClient.shQuote(b64) + " | base64 -d > " + qPath + " && echo 'WRITE_OK'";
                ToolExecResult res = execNode(tok, node, cmd, remote ? 15000 : 10000);
                if (res.ok) bridge.onAfterMutation(node.id, tool);
                return res;
            }
            case "host_power": {
                if (!remote) return new ToolExecResult(false, "本机 UML 请使用 uml_control");
                String act = MiniJson.optString(args, "action", "").trim().toLowerCase(Locale.ROOT);
                ServerOpsToolbox.PowerAction pa;
                if ("reboot".equals(act)) pa = ServerOpsToolbox.PowerAction.REBOOT;
                else if ("suspend".equals(act)) pa = ServerOpsToolbox.PowerAction.SUSPEND;
                else if ("shutdown".equals(act)) pa = ServerOpsToolbox.PowerAction.SHUTDOWN;
                else return new ToolExecResult(false, "不支持的电源操作: " + act);
                return execNode(tok, node, ServerOpsToolbox.rawPowerScript(pa), 12000);
            }
            case "run_shell": {
                String cmd = MiniJson.optString(args, "command", "").trim();
                if (cmd.isEmpty()) return new ToolExecResult(false, "命令不能为空");
                return execNode(tok, node, cmd, remote ? 20000 : 15000);
            }
            default:
                return new ToolExecResult(false, "未知工具: " + tool);
        }
    }

    private ToolExecResult runProbeCluster(String nodeIdArg) {
        ClusterStateStore st = bridge.clusterStateStore();
        List<Arm64BuildWorkflow.BuildNode> all = bridge.allNodes();
        List<Arm64BuildWorkflow.BuildNode> targets = new ArrayList<>();
        String want = nodeIdArg == null ? "all" : nodeIdArg.trim();
        if (all != null) {
            for (Arm64BuildWorkflow.BuildNode n : all) {
                if (n == null || n.isLocal()) continue;
                if (want.isEmpty() || "all".equalsIgnoreCase(want)
                        || want.equalsIgnoreCase(n.id) || want.equalsIgnoreCase(n.name) || want.equalsIgnoreCase(n.host)) {
                    targets.add(n);
                }
            }
        }
        if (targets.isEmpty()) {
            return new ToolExecResult(true, "无匹配的远端服务器。平板本机 UML 状态: "
                    + (bridge.isUmlRunning() ? "运行中" : "已关机"));
        }

        List<String> lines = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(targets.size());
        for (Arm64BuildWorkflow.BuildNode n : targets) {
            Thread t = new Thread(() -> {
                try {
                    lines.add(probeSingleRemote(n, st));
                } finally {
                    latch.countDown();
                }
            }, "ops-probe-" + n.id);
            t.setDaemon(true);
            t.start();
        }
        try {
            latch.await(18, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        bridge.onAfterMutation("", "probe_cluster");
        StringBuilder sb = new StringBuilder();
        sb.append("【平板本机 UML (local-uml)】").append(bridge.isUmlRunning() ? "运行中" : "已关机").append('\n');
        sb.append("【远端服务器实时探活结果 (").append(lines.size()).append('/').append(targets.size()).append(")】\n");
        for (String ln : lines) sb.append(ln).append('\n');
        return new ToolExecResult(true, sb.toString().trim());
    }

    private String probeSingleRemote(Arm64BuildWorkflow.BuildNode n, ClusterStateStore st) {
        ClusterStateStore.NetworkScope scope = ClusterStateStore.classifyHost(n.host);
        ClusterNodeState.NodeRuntime prevRt = st != null ? st.getRuntime(n.id) : null;
        ClusterNodeState.RichTelemetry prevTel = prevRt != null ? prevRt.telemetry : null;
        boolean needShortDelta = prevTel == null || prevTel.rawCpuTotal <= 0L;
        boolean wasUp = NativeSshManager.shared().isConnected(n.id);
        long lat = prevRt != null ? prevRt.tcpLatencyMs : -1L;
        if (!wasUp) {
            NativeSshManager.ConnectResult cr = NativeSshManager.shared().connect(n, null);
            if (!cr.ok) {
                ClusterNodeState.ConnState cs = (cr.authRequired || cr.authFailed)
                        ? ClusterNodeState.ConnState.AUTH_REQUIRED : ClusterNodeState.ConnState.FAILED;
                ClusterNodeState.ErrorKind ek = cr.authFailed ? ClusterNodeState.ErrorKind.AUTH_FAILED
                        : (cr.authRequired ? ClusterNodeState.ErrorKind.AUTH_REQUIRED : ClusterNodeState.ErrorKind.NETWORK_ERROR);
                if (st != null) {
                    st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(cs, ek, cr.message, -1L, 0L, prevTel));
                }
                return "- " + n.name + " [" + scope.label + "] 连接失败 (" + cs.label + "): " + cr.message;
            }
            lat = cr.handshakeMs;
        }
        long start = System.currentTimeMillis();
        PtyClient.ExecResult r = NativeSshManager.shared().exec(
                n, ClusterNodeState.buildRawRichTelemetryScript(needShortDelta), 15000, null);
        long elapsed = Math.max(1L, System.currentTimeMillis() - start - (needShortDelta ? 350L : 0L));
        if (wasUp || lat <= 0L) lat = elapsed;
        long now = System.currentTimeMillis();
        ClusterNodeState.RichTelemetry parsed = ClusterNodeState.parseRichTelemetry(r.output, prevTel, now);
        if (parsed == null) {
            return "- " + n.name + " [" + scope.label + "] 遥测解析失败 (exit=" + r.exitCode + ")";
        }
        if (st != null) {
            st.tryLimiter().reset(n.id);
            st.recordTelemetry(n.id, parsed);
            st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                    ClusterNodeState.ConnState.FINISHED, ClusterNodeState.ErrorKind.NONE, "", lat, now, parsed));
        }
        StringBuilder s = new StringBuilder();
        s.append("- ").append(n.name).append(" (id=").append(n.id).append(", ").append(scope.label).append(") 在线 ").append(lat).append("ms")
                .append(" | ").append(parsed.osName)
                .append(" | CPU ").append(parsed.formatCpuPct())
                .append(" | 内存 ").append(parsed.memPct()).append("% (").append(parsed.memUsedMb).append('/').append(parsed.memTotalMb).append("M)")
                .append(" | 磁盘 ").append(parsed.diskPct).append('%')
                .append(" | 容器 ").append(parsed.runningContainers).append('/').append(parsed.totalContainers);
        if (!parsed.formatTemp().isEmpty()) s.append(" | 温度 ").append(parsed.formatTemp());
        if (parsed.hasGpu()) s.append(" | GPU ").append(parsed.gpuUtilPct()).append('%');
        if (parsed.hasTcpStats) s.append(" | TCP ").append(parsed.tcpEstab);
        if (parsed.failedServices > 0) {
            s.append(" | 异常单元(").append(parsed.failedServices).append("): ")
                    .append(String.join(", ", parsed.failedUnitNames));
        }
        return s.toString();
    }

    private ToolExecResult runClusterStatus() {
        ClusterStateStore st = bridge.clusterStateStore();
        StringBuilder sb = new StringBuilder();
        sb.append("【平板本机 UML (local-uml)】状态: ").append(bridge.isUmlRunning() ? "运行中" : "已关机").append('\n');
        Arm64BuildWorkflow.BuildNode active = bridge.activeNode();
        if (active != null) {
            sb.append("当前界面目标: ").append(active.name).append(" (id=").append(active.id)
                    .append(", ").append(active.isLocal() ? "本机 UML" : "远端服务器").append(")\n");
        }
        sb.append("【已纳管远端服务器缓存】\n");
        List<Arm64BuildWorkflow.BuildNode> all = bridge.allNodes();
        if (all != null) {
            for (Arm64BuildWorkflow.BuildNode n : all) {
                if (n == null || n.isLocal()) continue;
                ClusterStateStore.NetworkScope scope = ClusterStateStore.classifyHost(n.host);
                ClusterNodeState.NodeRuntime rt = st != null ? st.getRuntime(n.id) : null;
                sb.append("- ").append(n.name).append(" (id=").append(n.id).append(", ").append(scope.label).append(") ")
                        .append(n.sshUser).append('@').append(n.host).append(':').append(n.sshPort);
                if (rt == null || (rt.connState == ClusterNodeState.ConnState.DISCONNECTED && rt.telemetry == null)) {
                    sb.append(" · 未探活（尚未触发检测，并非失联；请先调用 probe_cluster 实时探测）\n");
                    continue;
                }
                sb.append(" · ").append(rt.connState.label);
                if (rt.tcpLatencyMs >= 0) sb.append(" ").append(rt.tcpLatencyMs).append("ms");
                ClusterNodeState.RichTelemetry t = rt.telemetry;
                if (t != null) {
                    sb.append(" | CPU ").append(t.formatCpuPct())
                            .append(" | 内存 ").append(t.memPct()).append("% (").append(t.memUsedMb).append('/').append(t.memTotalMb).append("M)")
                            .append(" | 磁盘 ").append(t.diskPct).append('%')
                            .append(" | 容器 ").append(t.runningContainers).append('/').append(t.totalContainers);
                    if (!t.formatTemp().isEmpty()) sb.append(" | 温度 ").append(t.formatTemp());
                    if (t.hasGpu()) sb.append(" | GPU ").append(t.gpuUtilPct()).append('%');
                    if (t.hasTcpStats) sb.append(" | TCP ").append(t.tcpEstab);
                    if (t.failedServices > 0) {
                        sb.append(" | 异常单元(").append(t.failedServices).append("): ")
                                .append(String.join(", ", t.failedUnitNames));
                    }
                }
                sb.append('\n');
            }
        }
        return new ToolExecResult(true, sb.toString().trim());
    }

    private ToolExecResult runNetworkPorts() {
        StringBuilder sb = new StringBuilder();
        PortForwardStore pf = bridge.portForwardStore();
        if (pf != null) {
            sb.append("=== 本机 UML 端口转发 ===\n");
            for (PortForwardStore.Mapping r : pf.list()) {
                sb.append(r.hostPort).append(" -> ").append(r.guestPort)
                        .append(" (").append(r.label).append(", enabled=").append(r.enabled).append(")\n");
            }
        }
        SshTunnelStore ts = bridge.sshTunnelStore();
        if (ts != null) {
            sb.append("=== SSH 端口隧道 ===\n");
            for (SshTunnelStore.TunnelRule t : ts.listAll()) {
                sb.append(t.name).append(" [").append(t.type.flag).append("] ")
                        .append(t.bindPort).append(" -> ").append(t.targetHost).append(':').append(t.targetPort)
                        .append(" (node=").append(t.nodeId).append(")\n");
            }
        }
        return new ToolExecResult(true, sb.length() == 0 ? "(无转发规则)" : sb.toString().trim());
    }

    private ToolExecResult runHomeGatewayStatus() {
        HomeGatewayManager hgm = HomeGatewayManager.shared();
        HomeGatewayStore.Config cfg = hgm.config();
        StringBuilder sb = new StringBuilder();
        sb.append("环境感知: ").append(hgm.presence().label).append('\n');
        sb.append("运行状态: ").append(hgm.isRunning()
                ? ("已启动 (" + (hgm.activeMode() != null ? hgm.activeMode().label : cfg.mode.label) + ")")
                : (hgm.isStarting() ? "启动中" : "未启动")).append('\n');
        sb.append("配置模式: ").append(cfg.mode.label).append('\n');
        sb.append("家庭网关: LAN ").append(cfg.gatewayLanIp).append(" / EasyTier ").append(cfg.gatewayEtIp)
                .append(" (Mihomo :").append(cfg.mihomoPort).append(", PAC :").append(cfg.pacPort).append(")\n");
        if (hgm.isRunning()) {
            sb.append("本地代理: HTTP 127.0.0.1:").append(hgm.activeHttpProxyPort());
            if (hgm.activeSocks5Port() > 0) sb.append(" · SOCKS5 127.0.0.1:").append(hgm.activeSocks5Port());
            sb.append('\n');
        }
        sb.append("小 A 自动代理联动: ").append(cfg.autoProxyXiaoA ? "开" : "关").append('\n');
        if (!hgm.lastError().isEmpty()) sb.append("最近错误: ").append(hgm.lastError()).append('\n');
        List<HomeGatewayStore.MeshPeer> peers = hgm.latestPeers();
        if (!peers.isEmpty()) {
            sb.append("=== EasyTier 对等节点 ===\n");
            for (HomeGatewayStore.MeshPeer p : peers) {
                sb.append(p.hostname).append(" (").append(p.ipv4).append(") · ")
                        .append(p.cost).append(" · 延迟 ").append(p.latencyMs)
                        .append("ms · 丢包 ").append(p.loss).append(" · NAT ").append(p.nat).append('\n');
            }
        }
        return new ToolExecResult(true, sb.toString().trim());
    }

    private LabStore.LabEnvironment resolveLabEnv(LabStore store, String envIdOrName) {
        if (store == null) return null;
        String key = envIdOrName == null ? "" : envIdOrName.trim();
        if (key.isEmpty()) {
            String activeId = bridge != null ? bridge.activeLabEnvId() : "";
            if (activeId != null && !activeId.trim().isEmpty()) {
                LabStore.LabEnvironment e = store.getEnvironment(activeId.trim());
                if (e != null) return e;
            }
            List<LabStore.LabEnvironment> list = store.listEnvironments(false);
            return list.isEmpty() ? null : list.get(0);
        }
        LabStore.LabEnvironment direct = store.getEnvironment(key);
        if (direct != null) return direct;
        for (LabStore.LabEnvironment e : store.listEnvironments(true)) {
            if (key.equalsIgnoreCase(e.id) || key.equalsIgnoreCase(e.name)) return e;
        }
        return null;
    }

    private LabStore.LabHost resolveLabControlHost(LabStore store, LabStore.LabEnvironment env) {
        if (store == null || env == null) return null;
        if (env.controlNodeId != null && !env.controlNodeId.isEmpty()) {
            LabStore.LabHost h = store.getHost(env.controlNodeId);
            if (h != null) return h;
        }
        List<LabStore.LabHost> hosts = store.listHosts(env.id);
        for (LabStore.LabHost h : hosts) {
            if (h.role == LabStore.HostRole.CONTROL_PLANE) return h;
        }
        return hosts.isEmpty() ? null : hosts.get(0);
    }

    private ToolExecResult runLabStatus(String envIdArg) {
        LabStore store = bridge != null ? bridge.labStore() : null;
        if (store == null) {
            return new ToolExecResult(false, "测试场存储尚未初始化");
        }
        List<LabStore.LabEnvironment> allEnvs = store.listEnvironments(true);
        if (allEnvs.isEmpty()) {
            return new ToolExecResult(true, "当前尚无任何测试场（Lab）。可前往侧栏「测试场」新建 K8s/K3s/Linux 实验环境。");
        }
        String activeId = bridge.activeLabEnvId();
        StringBuilder sb = new StringBuilder();
        sb.append("【全部测试场列表 (").append(allEnvs.size()).append(")】\n");
        for (LabStore.LabEnvironment e : allEnvs) {
            List<LabStore.LabHost> hs = store.listHosts(e.id);
            sb.append("- ").append(e.name).append(" (id=").append(e.id)
                    .append(", 类型=").append(e.kind.label)
                    .append(", 节点=").append(hs.size()).append("台");
            if (e.id.equals(activeId)) sb.append(", 当前活跃");
            if (e.archived) sb.append(", 已归档");
            sb.append(")\n");
        }

        LabStore.LabEnvironment target = resolveLabEnv(store, envIdArg);
        if (target == null) {
            return new ToolExecResult(false, "未找到匹配测试场: " + envIdArg + "\n" + sb.toString().trim());
        }
        sb.append("\n【测试场详情: ").append(target.name).append(" (").append(target.kind.label).append(")】\n");
        List<LabStore.LabHost> hosts = store.listHosts(target.id);
        if (hosts.isEmpty()) {
            sb.append("节点列表: (暂无节点)\n");
        } else {
            sb.append("节点列表 (").append(hosts.size()).append("):\n");
            for (LabStore.LabHost h : hosts) {
                boolean isCtrl = h.id.equals(target.controlNodeId);
                sb.append("- ").append(h.name).append(" [").append(h.role.label).append("] ")
                        .append(h.sshUser).append('@').append(h.host).append(':').append(h.port);
                if (isCtrl) sb.append(" (控制面)");
                if (!h.jumpNodeId.isEmpty()) sb.append(" 跳板=").append(h.jumpNodeId);
                sb.append('\n');
            }
        }
        K8sProbeEngine.K8sSnapshot snap = bridge.latestK8sSnapshot(target.id);
        if (snap != null) {
            sb.append("\n【最新 K8s 快照摘要】\n");
            if (!snap.error.isEmpty()) {
                sb.append("状态: ").append(snap.error).append('\n');
            } else {
                sb.append("kubectl: ").append(snap.kubectlFlavor)
                        .append(" | Context: ").append(snap.contextName.isEmpty() ? "-" : snap.contextName)
                        .append(" | Nodes Ready: ").append(snap.readyNodeCount()).append('/').append(snap.nodes.size())
                        .append(" | Pods: ").append(snap.pods.size()).append(" (异常 ").append(snap.abnormalPodCount()).append(")")
                        .append(" | Deployments: ").append(snap.deployments.size())
                        .append(" | Services: ").append(snap.services.size())
                        .append(" | Warning Events: ").append(snap.warningEventCount()).append('\n');
                int shown = 0;
                for (K8sProbeEngine.K8sPod pod : snap.pods) {
                    if (!pod.abnormal) continue;
                    if (shown == 0) sb.append("异常 Pod:\n");
                    sb.append("  * ").append(pod.namespace).append('/').append(pod.name)
                            .append(" [").append(pod.phase).append("] Ready=").append(pod.ready)
                            .append(" Restarts=").append(pod.restarts)
                            .append(" Node=").append(pod.nodeName).append('\n');
                    if (++shown >= 12) break;
                }
            }
        }
        return new ToolExecResult(true, sb.toString().trim());
    }

    private ToolExecResult runK8sInspect(Map<String, Object> args) {
        LabStore store = bridge != null ? bridge.labStore() : null;
        if (store == null) return new ToolExecResult(false, "测试场存储尚未初始化");
        String envArg = MiniJson.optString(args, "envId", "").trim();
        LabStore.LabEnvironment env = resolveLabEnv(store, envArg);
        if (env == null) return new ToolExecResult(false, "未找到可用的测试场，请先在「测试场」页面创建环境");
        LabStore.LabHost ctrl = resolveLabControlHost(store, env);
        if (ctrl == null) return new ToolExecResult(false, "测试场「" + env.name + "」尚未配置节点，无法执行 K8s 诊断");

        String action = MiniJson.optString(args, "action", "overview").trim().toLowerCase(Locale.ROOT);
        String ns = MiniJson.optString(args, "namespace", "").trim();
        String pod = MiniJson.optString(args, "pod", "").trim();
        String container = MiniJson.optString(args, "container", "").trim();
        String prevStr = MiniJson.optString(args, "previous", "false").trim();
        boolean previous = "true".equalsIgnoreCase(prevStr) || "1".equals(prevStr);
        int tail = Math.max(10, Math.min(300, MiniJson.optInt(args, "tail", 80)));

        K8sProbeEngine.K8sSnapshot cached = bridge.latestK8sSnapshot(env.id);
        String cachedKubectl = (cached != null && !cached.kubectlFlavor.isEmpty()) ? cached.kubectlFlavor : "";

        if ("describe_pod".equals(action) || "pod_logs".equals(action)) {
            if (pod.isEmpty()) return new ToolExecResult(false, action + " 需要提供 pod 参数");
            if (ns.isEmpty()) ns = "default";
            String k = cachedKubectl.isEmpty() ? K8sProbeEngine.detectKubectl(ctrl) : cachedKubectl;
            if (k.isEmpty()) return new ToolExecResult(false, "控制面节点 " + ctrl.name + " 未检测到可用的 kubectl / k3s / microk8s");
            String cmd = "describe_pod".equals(action)
                    ? K8sProbeEngine.buildPodDescribeCmd(k, ns, pod)
                    : K8sProbeEngine.buildPodLogsCmd(k, ns, pod, container, previous, tail);
            PtyClient.ExecResult r = NativeSshManager.shared().exec(ctrl.toBuildNode(), cmd, 20_000, null);
            String hdr = "[测试场: " + env.name + " | 控制面: " + ctrl.name + " | " + action + " " + ns + "/" + pod + "]\n";
            String out = r.output == null ? "" : r.output.trim();
            return new ToolExecResult(r.exitCode == 0, hdr + (out.isEmpty() ? "(无输出)" : out));
        }

        K8sProbeEngine.K8sSnapshot snap = K8sProbeEngine.fetchK8sSnapshot(ctrl, cachedKubectl);
        if (!snap.error.isEmpty()) {
            return new ToolExecResult(false, "[测试场: " + env.name + " | 控制面: " + ctrl.name + "] " + snap.error);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("[测试场: ").append(env.name).append(" | 控制面: ").append(ctrl.name)
                .append(" | ").append(snap.kubectlFlavor).append("]\n");
        if ("nodes".equals(action) || "overview".equals(action)) {
            sb.append("Nodes Ready: ").append(snap.readyNodeCount()).append('/').append(snap.nodes.size()).append('\n');
            for (K8sProbeEngine.K8sNode n : snap.nodes) {
                sb.append("- ").append(n.name).append(" [").append(n.status).append("] role=").append(n.roles)
                        .append(" ver=").append(n.version).append(" ip=").append(n.internalIp)
                        .append(" pods=").append(n.podCount);
                if (!n.taints.isEmpty()) sb.append(" taints=").append(n.taints);
                sb.append('\n');
            }
        }
        if ("pods".equals(action) || "overview".equals(action)) {
            sb.append("Pods: ").append(snap.pods.size()).append(" (异常 ").append(snap.abnormalPodCount()).append(")\n");
            int cnt = 0;
            for (K8sProbeEngine.K8sPod p : snap.pods) {
                if (!ns.isEmpty() && !ns.equals(p.namespace)) continue;
                sb.append(p.abnormal ? "! " : "- ").append(p.namespace).append('/').append(p.name)
                        .append(" [").append(p.phase).append("] Ready=").append(p.ready)
                        .append(" Restarts=").append(p.restarts)
                        .append(" Node=").append(p.nodeName).append(" Age=").append(p.age).append('\n');
                if (++cnt >= ("overview".equals(action) ? 20 : 50)) break;
            }
        }
        if ("services".equals(action) || "overview".equals(action)) {
            sb.append("Services (").append(snap.services.size()).append("):\n");
            int cnt = 0;
            for (K8sProbeEngine.K8sService s : snap.services) {
                if (!ns.isEmpty() && !ns.equals(s.namespace)) continue;
                sb.append(s.endpointCount == 0 ? "! " : "- ").append(s.namespace).append('/').append(s.name)
                        .append(" [").append(s.type).append("] ").append(s.clusterIp)
                        .append(" ports=").append(s.ports).append(" endpoints=").append(s.endpointCount).append('\n');
                if (++cnt >= ("overview".equals(action) ? 15 : 40)) break;
            }
        }
        if ("events".equals(action) || "overview".equals(action)) {
            sb.append("Events (Warning=").append(snap.warningEventCount()).append(", Total=").append(snap.events.size()).append("):\n");
            int cnt = 0;
            for (K8sProbeEngine.K8sEvent ev : snap.events) {
                if (!ns.isEmpty() && !ns.equals(ev.namespace)) continue;
                if ("overview".equals(action) && !ev.isWarning() && cnt >= 5) continue;
                sb.append(ev.isWarning() ? "! [Warning] " : "- [Normal] ")
                        .append(ev.namespace).append('/').append(ev.object)
                        .append(" (").append(ev.reason).append(" x").append(ev.count).append(", ").append(ev.lastSeen).append("): ")
                        .append(ev.message).append('\n');
                if (++cnt >= ("overview".equals(action) ? 12 : 40)) break;
            }
        }
        return new ToolExecResult(true, sb.toString().trim());
    }

    private ToolExecResult runLabHypervisorList(String envIdArg) {
        LabStore store = bridge != null ? bridge.labStore() : null;
        if (store == null) return new ToolExecResult(false, "测试场存储尚未初始化");
        LabStore.LabEnvironment env = resolveLabEnv(store, envIdArg);
        if (env == null) return new ToolExecResult(false, "未找到可用的测试场，请先在「测试场」页面创建环境");
        if (env.hypervisorNodeId.isEmpty() || env.hypervisorType == LabHypervisorEngine.HypervisorType.NONE) {
            return new ToolExecResult(true, "测试场「" + env.name + "」尚未绑定宿主机（可在测试场 → 宿主机与批量 中绑定 Ubuntu KVM 或 Mac VMPal 节点）。");
        }
        Arm64BuildWorkflow.BuildNode hvNode = resolveNode(env.hypervisorNodeId);
        if (hvNode == null || hvNode.isLocal()) {
            return new ToolExecResult(false, "测试场「" + env.name + "」绑定的宿主机节点 (" + env.hypervisorNodeId + ") 未在生产节点列表中找到");
        }
        String cmd = env.hypervisorType == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                ? LabHypervisorEngine.buildVmpalListCommand()
                : LabHypervisorEngine.buildKvmListCommand();
        PtyClient.ExecResult r = NativeSshManager.shared().exec(hvNode, cmd, 20_000, null);
        LabHypervisorEngine.VmListResult parsed = env.hypervisorType == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                ? LabHypervisorEngine.parseVmpalListJson(r.output)
                : LabHypervisorEngine.parseKvmListOutput(r.output);
        if (parsed.hasError()) {
            return new ToolExecResult(false, "[测试场: " + env.name + " | 宿主机: " + hvNode.name
                    + " (" + env.hypervisorType.label + ")] 扫描失败: " + parsed.error);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[测试场: ").append(env.name)
                .append(" | 宿主机: ").append(hvNode.name)
                .append(" (").append(env.hypervisorType.label).append(") | 共 ")
                .append(parsed.vms.size()).append(" 台虚拟机]\n");
        if (parsed.vms.isEmpty()) {
            sb.append("(宿主机当前未发现虚拟机)");
        } else {
            for (LabHypervisorEngine.VmEntry vm : parsed.vms) {
                sb.append("- ").append(vm.name)
                        .append(" [").append(vm.state).append("]");
                if (!vm.ipAddress.isEmpty()) sb.append(" IP=").append(vm.ipAddress);
                if (vm.vcpus > 0 || vm.memoryGb > 0) {
                    sb.append(" (").append(vm.vcpus).append("C / ")
                            .append(String.format(Locale.ROOT, "%.1fG", vm.memoryGb)).append(")");
                }
                if (!vm.osInfo.isEmpty()) sb.append(" · ").append(vm.osInfo);
                sb.append('\n');
            }
        }
        return new ToolExecResult(true, sb.toString().trim());
    }

    private ToolExecResult execNode(String umlToken, Arm64BuildWorkflow.BuildNode node, String cmd, int timeoutMs) {
        long t0 = System.currentTimeMillis();
        PtyClient.ExecResult r = ClusterExec.exec(umlToken, node, cmd, timeoutMs, null);
        long elapsed = Math.max(1L, System.currentTimeMillis() - t0);
        String kindLabel = node.isLocal()
                ? "平板本机 UML"
                : ("远端" + ClusterStateStore.classifyHost(node.host).label);
        String header = "[目标: " + node.name + " (id=" + node.id + ", " + kindLabel + ") | 耗时 " + elapsed + "ms]\n";
        String out = r.output == null ? "" : r.output.trim();
        boolean ok = r.exitCode == 0;
        if (!ok && out.isEmpty()) out = "命令退出码: " + r.exitCode;
        return new ToolExecResult(ok, header + (out.isEmpty() ? "(无输出)" : out));
    }

    private static boolean isSafeContainerRef(String s) {
        return s != null && s.matches("^[A-Za-z0-9._-]{1,128}$");
    }

    private static Map<String, Object> fnTool(String name, String desc, Map<String, Object> props, List<Object> required) {
        Map<String, Object> schema = MiniJson.obj("type", "object", "properties", props);
        if (required != null && !required.isEmpty()) schema.put("required", required);
        return MiniJson.obj("type", "function", "function",
                MiniJson.obj("name", name, "description", desc, "parameters", schema));
    }

    private static Map<String, Object> str(String desc) {
        return MiniJson.obj("type", "string", "description", desc);
    }

    private static Map<String, Object> num(String desc) {
        return MiniJson.obj("type", "integer", "description", desc);
    }

    private static List<Object> req(String... names) {
        List<Object> a = new ArrayList<>();
        for (String n : names) a.add(n);
        return a;
    }
}
