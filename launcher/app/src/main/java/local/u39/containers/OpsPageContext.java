package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * v10.0.0 Pure-Java Page Context Snapshot for the global floating Ops Agent.
 * - Zero Android dependencies (runs directly in host JVM tests).
 * - Captures whichever workspace, sub-tab, active cluster node, open InspectorDrawer,
 *   and live summary is currently on screen so the user can ask about it immediately.
 * - Redacts secrets/tokens/keys before anything enters LLM prompts.
 */
final class OpsPageContext {
    static final int MAX_PROMPT_CHARS = 3200;

    private static final Pattern PEM_BLOCK = Pattern.compile(
            "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern OPENAI_KEY = Pattern.compile("\\bsk-[A-Za-z0-9_-]{12,}");
    private static final Pattern BEARER_TOKEN = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern KV_SECRET = Pattern.compile(
            "(?i)(password|passwd|secret|token|api[_-]?key)\\s*([:=])\\s*([^\\s'\",;]{3,})");

    final String workspaceCode;
    final String workspaceLabel;
    final String subTabLabel;
    final String activeNodeId;
    final String activeNodeName;
    final String activeNodeHost;
    final String activeNodeScope;
    final boolean umlRunning;
    final String umlStatusLine;
    final String openDrawerTargetId;
    final String openDrawerTitle;
    final String openDrawerSubtitle;
    final String pageSummary;
    final List<String> quickPrompts;

    OpsPageContext(String workspaceCode,
                   String workspaceLabel,
                   String subTabLabel,
                   String activeNodeId,
                   String activeNodeName,
                   String activeNodeHost,
                   String activeNodeScope,
                   boolean umlRunning,
                   String umlStatusLine,
                   String openDrawerTargetId,
                   String openDrawerTitle,
                   String openDrawerSubtitle,
                   String pageSummary,
                   List<String> quickPrompts) {
        this.workspaceCode = safe(workspaceCode);
        this.workspaceLabel = safe(workspaceLabel);
        this.subTabLabel = safe(subTabLabel);
        this.activeNodeId = safe(activeNodeId);
        this.activeNodeName = safe(activeNodeName);
        this.activeNodeHost = safe(activeNodeHost);
        this.activeNodeScope = safe(activeNodeScope);
        this.umlRunning = umlRunning;
        this.umlStatusLine = safe(umlStatusLine);
        this.openDrawerTargetId = safe(openDrawerTargetId);
        this.openDrawerTitle = safe(openDrawerTitle);
        this.openDrawerSubtitle = safe(openDrawerSubtitle);
        this.pageSummary = safe(pageSummary);
        this.quickPrompts = quickPrompts == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(quickPrompts));
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    static String redactSecrets(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String out = PEM_BLOCK.matcher(raw).replaceAll("[***REDACTED_PRIVATE_KEY***]");
        out = OPENAI_KEY.matcher(out).replaceAll("sk-***REDACTED***");
        out = BEARER_TOKEN.matcher(out).replaceAll("Bearer ***REDACTED***");
        out = KV_SECRET.matcher(out).replaceAll("$1$2***REDACTED***");
        return out;
    }

    static List<String> quickPromptsFor(String workspaceCode,
                                        String subTabLabel,
                                        String openDrawerTargetId,
                                        String activeNodeName) {
        String ws = safe(workspaceCode).toUpperCase();
        String sub = safe(subTabLabel);
        String drw = safe(openDrawerTargetId);
        String node = safe(activeNodeName).isEmpty() ? "当前节点" : safe(activeNodeName);
        List<String> out = new ArrayList<>();

        if (drw.startsWith("srv_detail:")) {
            out.add("分析 " + node + " 当前资源和温度是否健康");
            out.add("排查 " + node + " 上的异常 systemd 服务");
            out.add("查看 " + node + " 最占内存和 CPU 的容器");
            return out;
        }
        if ("cluster_compare".equals(drw)) {
            out.add("横向对比所有服务器，哪台压力最高？");
            out.add("列出全部在线节点的异常服务和容器状态");
            out.add("给当前集群负载分配提优化建议");
            return out;
        }
        if (drw.startsWith("file:")) {
            out.add("说明当前打开的文件路径和常见用途");
            out.add("读取该文件内容并帮我检查配置问题");
            out.add("这个目录占用空间大吗？如何安全清理");
            return out;
        }
        if (drw.startsWith("container:") || drw.startsWith("logs:")) {
            out.add("拉取并分析这个容器最近的报错日志");
            out.add("检查它是否发生重启或端口冲突");
            out.add("如果异常，给出重启或修复方案");
            return out;
        }

        switch (ws) {
            case "CLUSTER":
                out.add("汇总所有纳管服务器的健康状况");
                out.add("哪个节点有异常 systemd？帮我排查");
                out.add("对比内网和公网节点延迟与资源占用");
                break;
            case "LAB":
                out.add("巡检当前测试场全部节点和 K8s 健康状态");
                out.add("排查异常 Pod 的根因和修复方案");
                out.add("把当前测试场 K8s 巡检摘要存为 OpenWebUI 笔记");
                break;
            case "NOTES":
                out.add("列出我最近的 OpenWebUI 笔记");
                out.add("帮我搜索知识库里关于当前主题的资料");
                out.add("把当前集群或测试场状态整理成一条 OpenWebUI 笔记");
                break;
            case "COMPUTE":
                if (sub.contains("Compose")) {
                    out.add("检查当前 Compose 项目和容器运行状态");
                    out.add("分析 Compose 服务为何无法启动或报错");
                    out.add("给出端口映射和卷挂载的安全建议");
                } else if (sub.contains("镜像")) {
                    out.add("列出当前节点已缓存的镜像和占用");
                    out.add("找出可以安全清理的悬空或重复镜像");
                    out.add("检查本地容器使用的镜像是否最新");
                } else {
                    out.add("查看 " + node + " 上所有容器的状态与异常");
                    out.add("分析最近退出或重启过的容器日志");
                    out.add("哪一个容器最吃内存？帮我排查");
                }
                break;
            case "TERMINAL":
                out.add("解读当前终端屏幕上显示的输出或报错");
                out.add("根据终端内容给我下一步排障命令");
                out.add("检查当前目标节点的系统负载和磁盘");
                break;
            case "INFRA":
                if (sub.contains("网络")) {
                    out.add("检查本机端口转发和 SSH 隧道是否正常");
                    out.add("排查端口冲突或无法从局域网访问的原因");
                    out.add("总结当前对外暴露的所有端口");
                } else {
                    out.add("查看当前目录内容和磁盘剩余空间");
                    out.add("帮我排查哪些目录或卷占用最多空间");
                    out.add("这里有哪些可以安全清理的临时文件？");
                }
                break;
            case "SETTINGS":
                out.add("总结当前平板 UML 和集群环境配置");
                out.add("检查是否有性能、内存或安全风险项");
                out.add("给我一份日常巡检清单");
                break;
            case "DASHBOARD":
            default:
                out.add("做一次全集群 + 本机 UML 快速体检");
                out.add("当前有什么异常服务、高负载或风险吗？");
                out.add("对比 " + node + " 和其他节点的状态");
                break;
        }
        return out;
    }

    String badgeSummary() {
        StringBuilder sb = new StringBuilder();
        if (!workspaceLabel.isEmpty()) sb.append(workspaceLabel);
        if (!subTabLabel.isEmpty() && !subTabLabel.equals(workspaceLabel)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(subTabLabel);
        }
        if (!openDrawerTitle.isEmpty()) {
            sb.append(" › ").append(openDrawerTitle);
        }
        if (!activeNodeName.isEmpty()) {
            sb.append(" [").append(activeNodeName);
            if (!activeNodeScope.isEmpty()) sb.append('/').append(activeNodeScope);
            sb.append(']');
        }
        return sb.length() == 0 ? "控制台" : sb.toString();
    }

    String toPromptBlock() {
        StringBuilder sb = new StringBuilder();
        sb.append("[当前页面上下文]\n");
        sb.append("- 页面: ").append(workspaceLabel.isEmpty() ? workspaceCode : workspaceLabel);
        if (!subTabLabel.isEmpty() && !subTabLabel.equals(workspaceLabel)) {
            sb.append(" / ").append(subTabLabel);
        }
        sb.append('\n');
        sb.append("- 当前受管目标: ")
                .append(activeNodeName.isEmpty() ? "本机 UML" : activeNodeName)
                .append(" (id=").append(activeNodeId.isEmpty() ? Arm64BuildWorkflow.LOCAL_NODE_ID : activeNodeId);
        if (!activeNodeHost.isEmpty()) sb.append(", host=").append(activeNodeHost);
        if (!activeNodeScope.isEmpty()) sb.append(", scope=").append(activeNodeScope);
        sb.append(")\n");
        sb.append("- 本机 UML 状态: ").append(umlRunning ? "运行中" : "已关机");
        if (!umlStatusLine.isEmpty()) sb.append(" (").append(umlStatusLine).append(')');
        sb.append('\n');
        if (!openDrawerTitle.isEmpty() || !openDrawerTargetId.isEmpty()) {
            sb.append("- 当前打开抽屉: ").append(openDrawerTitle);
            if (!openDrawerSubtitle.isEmpty()) sb.append(" (").append(openDrawerSubtitle).append(')');
            if (!openDrawerTargetId.isEmpty()) sb.append(" [").append(openDrawerTargetId).append(']');
            sb.append('\n');
        }
        if (!pageSummary.isEmpty()) {
            sb.append("- 页面实时摘要:\n").append(pageSummary).append('\n');
        }
        String redacted = redactSecrets(sb.toString());
        if (redacted.length() > MAX_PROMPT_CHARS) {
            return redacted.substring(0, MAX_PROMPT_CHARS) + "\n…(上下文已截断)";
        }
        return redacted;
    }
}
