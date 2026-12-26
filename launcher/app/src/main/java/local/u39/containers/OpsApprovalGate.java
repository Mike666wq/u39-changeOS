package local.u39.containers;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * v10.0.0 Pure-Java Risk Classifier & Approval Boundary Gate (Alma toolapproval + bash_gate inspired).
 * - L0_READ: read-only inspection (auto-allowed in STANDARD policy, prompted in STRICT).
 * - L1_CHANGE: reversible ops change (prompts with Allow Once / Allow Session / Deny).
 * - L2_HIGH: destructive/mutating shell or host power (prompts EVERY time, NEVER session-granted).
 * - Hard-blocked: catastrophic commands, protected system paths, and sensitive credential reads.
 */
final class OpsApprovalGate {

    enum RiskLevel {
        L0_READ("L0 只读"),
        L1_CHANGE("L1 变更"),
        L2_HIGH("L2 高危");

        final String label;
        RiskLevel(String label) { this.label = label; }
    }

    enum PolicyMode {
        STANDARD("只读自动 · 变更审批"),
        STRICT("全部手动审批");

        final String label;
        PolicyMode(String label) { this.label = label; }

        static PolicyMode fromId(String id) {
            if ("strict".equalsIgnoreCase(id) || "STRICT".equals(id)) return STRICT;
            return STANDARD;
        }
    }

    enum Decision {
        ALLOW_ONCE,
        ALLOW_SESSION,
        DENY
    }

    static final class Assessment {
        final RiskLevel level;
        final boolean hardBlocked;
        final boolean allowSessionGrant;
        final String reason;
        final String grantKey;

        Assessment(RiskLevel level, boolean hardBlocked, boolean allowSessionGrant, String reason, String grantKey) {
            this.level = level == null ? RiskLevel.L2_HIGH : level;
            this.hardBlocked = hardBlocked;
            this.allowSessionGrant = !hardBlocked && this.level != RiskLevel.L2_HIGH && allowSessionGrant;
            this.reason = reason == null ? "" : reason;
            this.grantKey = grantKey == null ? "" : grantKey;
        }
    }

    private static final Pattern CATASTROPHIC_RE = Pattern.compile(
            "(?i)(rm\\s+-[a-z]*r[a-z]*f[a-z]*\\s+(/\\*?\\s*$|/\\s+|/\\*\\s+)|"
                    + "rm\\s+-[a-z]*f[a-z]*r[a-z]*\\s+(/\\*?\\s*$|/\\s+|/\\*\\s+)|"
                    + ":\\(\\)\\s*\\{\\s*:\\|:\\&\\s*\\};:|"
                    + "\\bmkfs\\.|"
                    + "\\bdd\\s+.*of=/dev/|"
                    + ">\\s*/dev/(sd|nvme|vd|hd|mmcblk)|"
                    + "\\bchmod\\s+-R\\s+777\\s+/(\\s|$)|"
                    + "\\bchown\\s+-R\\s+\\S+\\s+/(\\s|$))");

    private static final Pattern DANGEROUS_SHELL_RE = Pattern.compile(
            "(?i)(>>?|\\$\\(|`|\\|\\s*(sh|bash|zsh|dash|ash)\\b|"
                    + "\\bsudo\\b|\\brm\\b|\\bmv\\b|\\bcp\\b|\\bchmod\\b|\\bchown\\b|\\bln\\b|"
                    + "\\bsed\\s+[^\\n]*-i|\\bperl\\s+[^\\n]*-i|\\btee\\b|"
                    + "\\bkill\\b|\\bpkill\\b|\\bkillall\\b|"
                    + "\\breboot\\b|\\bshutdown\\b|\\bpoweroff\\b|\\bhalt\\b|"
                    + "\\bsystemctl\\s+(start|stop|restart|reload|enable|disable|mask|unmask|reset-failed)\\b|"
                    + "\\bdocker\\s+(rm|rmi|stop|kill|restart|start|run|exec|compose|system\\s+prune|volume\\s+rm|build)\\b|"
                    + "\\b(apt|apt-get|apk|yum|dnf|pacman)\\b|"
                    + "\\b(iptables|nft|ufw|firewall-cmd)\\b|"
                    + "\\bcrontab\\b|\\bpasswd\\b|\\buseradd\\b|\\buserdel\\b|\\busermod\\b|"
                    + "\\bmount\\b|\\bumount\\b|\\bdd\\b|\\bmkfs\\b|\\btar\\s+-|\\bunzip\\b|"
                    + "\\bcurl\\b[^\\n]*(-X\\s*(POST|PUT|DELETE|PATCH)|--data|-d\\s|-o\\s|-O\\b))");

    private static final Pattern SAFE_PIPE_FILTER = Pattern.compile(
            "(?i)^(head|tail|grep|egrep|fgrep|wc|sort|uniq|cut|tr)(\\s|$)");

    private static final Pattern READ_ONLY_CMD_RE = Pattern.compile(
            "(?i)^(uname|uptime|df|free|date|whoami|hostname|id|ls|ps|ss|ip|lscpu|lsblk|nproc|pwd|"
                    + "docker\\s+(ps|images|stats\\s+--no-stream|logs|inspect|version|info)|"
                    + "systemctl\\s+(status|list-units|list-unit-files|--failed)|"
                    + "journalctl|"
                    + "cat|head|tail)(\\s|$)");

    private final Set<String> sessionGrants = ConcurrentHashMap.newKeySet();

    static boolean isSensitiveReadPath(String rawPath) {
        if (rawPath == null || rawPath.trim().isEmpty()) return false;
        String low = rawPath.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
        String[] blocked = {
                "/etc/shadow", "/etc/gshadow", "/etc/sudoers",
                "/id_rsa", "/id_ed25519", "/id_ecdsa", "/id_dsa",
                ".ssh/id_", "u39_ssh_creds", "u39_ops_agent",
                ".keystore", ".jks", "private.key", "privkey.pem"
        };
        for (String b : blocked) {
            if (low.contains(b)) return true;
        }
        if (low.endsWith("id_rsa") || low.endsWith("id_ed25519") || low.endsWith("id_ecdsa")) return true;
        return false;
    }

    static Assessment classifyShellCommand(String rawCmd) {
        if (rawCmd == null || rawCmd.trim().isEmpty()) {
            return new Assessment(RiskLevel.L2_HIGH, true, false, "命令为空", "");
        }
        if (rawCmd.indexOf('\0') >= 0) {
            return new Assessment(RiskLevel.L2_HIGH, true, false, "命令包含非法空字节", "");
        }
        String cmd = rawCmd.trim();
        if (CATASTROPHIC_RE.matcher(cmd).find()) {
            return new Assessment(RiskLevel.L2_HIGH, true, false, "命中高危破坏性命令黑名单，已硬拦截", "");
        }
        if (DANGEROUS_SHELL_RE.matcher(cmd).find()) {
            return new Assessment(RiskLevel.L2_HIGH, false, false, "包含写操作/系统变更/提权指令，需每次人工确认", "run_shell");
        }
        // Multi-statement shell operators fail-closed to L2_HIGH
        if (cmd.contains(";") || cmd.contains("&&") || cmd.contains("||") || cmd.contains("<") || cmd.contains("\n")) {
            return new Assessment(RiskLevel.L2_HIGH, false, false, "包含多条组合或重定向指令，需每次人工确认", "run_shell");
        }
        // Check pipe segments: only safe trailing filters allowed for L0_READ
        String[] segments = cmd.split("\\|");
        String head = segments[0].trim();
        if (READ_ONLY_CMD_RE.matcher(head).find()) {
            // Check sensitive file read inside command
            if (head.matches("(?i)^(cat|head|tail)\\s+.*") && containsSensitiveToken(head)) {
                return new Assessment(RiskLevel.L2_HIGH, true, false, "禁止通过命令读取敏感凭据或私钥文件", "");
            }
            boolean allFiltersSafe = true;
            for (int i = 1; i < segments.length; i++) {
                String seg = segments[i].trim();
                if (seg.isEmpty() || !SAFE_PIPE_FILTER.matcher(seg).find()) {
                    allFiltersSafe = false;
                    break;
                }
            }
            if (allFiltersSafe) {
                return new Assessment(RiskLevel.L0_READ, false, false, "纯只读查询命令", "run_shell_ro");
            }
            return new Assessment(RiskLevel.L2_HIGH, false, false, "包含非只读管道阶段，需每次人工确认", "run_shell");
        }
        // Unrecognized single command fails closed to L1_CHANGE (never auto-run!)
        return new Assessment(RiskLevel.L1_CHANGE, false, false, "未列入只读白名单的命令，需人工确认", "run_shell_misc");
    }

    private static boolean containsSensitiveToken(String cmd) {
        String low = cmd.toLowerCase(Locale.ROOT);
        return low.contains("/etc/shadow") || low.contains("/etc/gshadow") || low.contains("/etc/sudoers")
                || low.contains("id_rsa") || low.contains("id_ed25519") || low.contains("id_ecdsa")
                || low.contains(".ssh/id_") || low.contains("u39_ssh_creds") || low.contains("u39_ops_agent")
                || low.contains(".keystore") || low.contains(".jks") || low.contains("privkey.pem");
    }

    static Assessment assess(String toolName, Map<String, Object> args) {
        return assess(toolName, args, "active", false);
    }

    static Assessment classifyTool(String toolName, String argsJson) {
        Map<String, Object> parsed = null;
        if (argsJson != null && !argsJson.trim().isEmpty()) {
            try {
                parsed = MiniJson.parseObject(argsJson);
            } catch (Exception ignored) {}
        }
        return assess(toolName, parsed, "active", false);
    }

    static Assessment assess(String toolName, Map<String, Object> args, String nodeId, boolean remote) {
        String pathArg = args != null ? MiniJson.optString(args, "path", "") : "";
        String actionArg = args != null ? MiniJson.optString(args, "action", "") : "";
        String shellCmdArg = args != null ? MiniJson.optString(args, "command", "") : "";
        return classifyTool(toolName, nodeId, remote, pathArg, actionArg, shellCmdArg);
    }

    static Assessment classifyTool(String toolName,
                                   String nodeId,
                                   boolean remote,
                                   String pathArg,
                                   String actionArg,
                                   String shellCmdArg) {
        String tool = toolName == null ? "" : toolName.trim();
        String nid = (nodeId == null || nodeId.trim().isEmpty()) ? "active" : nodeId.trim();
        String act = actionArg == null ? "" : actionArg.trim().toLowerCase(Locale.ROOT);

        if (tool.startsWith("mcp__")) {
            McpServerStore.ToolRef ref = McpServerStore.decodeOpenAiToolName(tool);
            String rawTool = (ref != null && !ref.toolName.isEmpty())
                    ? ref.toolName : McpServerStore.stripToolPrefix(tool);
            RiskLevel lvl = McpServerStore.classifyToolRisk(rawTool);
            if (lvl == RiskLevel.L0_READ) {
                return new Assessment(RiskLevel.L0_READ, false, false,
                        "MCP 只读调用 (" + rawTool + ")", tool);
            }
            if (lvl == RiskLevel.L2_HIGH) {
                return new Assessment(RiskLevel.L2_HIGH, false, false,
                        "MCP 高危删除/控制调用 (" + rawTool + ")", tool);
            }
            return new Assessment(RiskLevel.L1_CHANGE, false, true,
                    "MCP 写入/变更调用 (" + rawTool + ")", tool);
        }

        switch (tool) {
            case "probe_cluster":
            case "cluster_status":
            case "node_telemetry":
            case "docker_list":
            case "docker_logs":
            case "systemd_inspect":
            case "fs_list":
            case "fs_search":
            case "network_ports":
            case "home_gateway_status":
            case "lab_status":
            case "k8s_inspect":
            case "lab_hypervisor_list":
            case "app_navigate":
                return new Assessment(RiskLevel.L0_READ, false, false, "只读信息采集", tool + ":" + nid);

            case "fs_read":
                if (isSensitiveReadPath(pathArg)) {
                    return new Assessment(RiskLevel.L2_HIGH, true, false,
                            "安全策略禁止读取敏感凭据或私钥文件: " + pathArg, "");
                }
                return new Assessment(RiskLevel.L0_READ, false, false, "只读文件内容", tool + ":" + nid);

            case "docker_action":
                if (!("start".equals(act) || "stop".equals(act) || "restart".equals(act))) {
                    return new Assessment(RiskLevel.L2_HIGH, true, false,
                            "仅允许 start/stop/restart 容器动作，收到: " + act, "");
                }
                return new Assessment(RiskLevel.L1_CHANGE, false, true,
                        "变更容器运行状态 (" + act + ")", "docker_action:" + nid);

            case "service_action":
                if (!("start".equals(act) || "stop".equals(act) || "restart".equals(act) || "reset-failed".equals(act))) {
                    return new Assessment(RiskLevel.L2_HIGH, true, false,
                            "仅允许 start/stop/restart/reset-failed，收到: " + act, "");
                }
                return new Assessment(RiskLevel.L1_CHANGE, false, true,
                        "变更 systemd 服务状态 (" + act + ")", "service_action:" + nid);

            case "fs_write":
                if (!FileManagerOps.isBatchPathAllowed(pathArg, remote)) {
                    return new Assessment(RiskLevel.L2_HIGH, true, false,
                            "目标路径受保护或非法，禁止写入: " + pathArg, "");
                }
                if (isSensitiveReadPath(pathArg)) {
                    return new Assessment(RiskLevel.L2_HIGH, true, false,
                            "禁止写入敏感凭据或私钥路径: " + pathArg, "");
                }
                return new Assessment(RiskLevel.L1_CHANGE, false, true,
                        "写入配置文件（≤64 KiB）", "fs_write:" + nid);

            case "uml_control":
                if (!("start".equals(act) || "stop".equals(act))) {
                    return new Assessment(RiskLevel.L2_HIGH, true, false,
                            "仅允许 start/stop UML，收到: " + act, "");
                }
                return new Assessment(RiskLevel.L1_CHANGE, false, true,
                        "控制本机 UML 虚拟机 (" + act + ")", "uml_control");

            case "host_power":
                if (!("reboot".equals(act) || "suspend".equals(act) || "shutdown".equals(act))) {
                    return new Assessment(RiskLevel.L2_HIGH, true, false,
                            "不支持的电源操作: " + act, "");
                }
                return new Assessment(RiskLevel.L2_HIGH, false, false,
                        "主机电源控制 (" + act + ") 可能导致连接与服务中断", "host_power:" + nid);

            case "run_shell":
                Assessment sh = classifyShellCommand(shellCmdArg);
                return new Assessment(sh.level, sh.hardBlocked, sh.allowSessionGrant, sh.reason,
                        "run_shell:" + nid);

            default:
                return new Assessment(RiskLevel.L2_HIGH, true, false,
                        "未知工具已拒绝: " + tool, "");
        }
    }

    boolean requiresPrompt(PolicyMode mode, Assessment a) {
        if (a == null || a.hardBlocked) return true;
        if (a.level == RiskLevel.L2_HIGH) return true; // L2 always prompts!
        PolicyMode effective = mode == null ? PolicyMode.STANDARD : mode;
        if (effective == PolicyMode.STRICT) return true;
        if (a.level == RiskLevel.L0_READ) return false;
        // L1_CHANGE in STANDARD mode: check session grant
        return !(a.allowSessionGrant && !a.grantKey.isEmpty() && sessionGrants.contains(a.grantKey));
    }

    void recordDecision(Assessment a, Decision d) {
        if (a == null || d != Decision.ALLOW_SESSION) return;
        if (a.hardBlocked || a.level == RiskLevel.L2_HIGH || !a.allowSessionGrant || a.grantKey.isEmpty()) return;
        sessionGrants.add(a.grantKey);
    }

    void clearSessionGrants() {
        sessionGrants.clear();
    }

    int sessionGrantCount() {
        return sessionGrants.size();
    }
}
