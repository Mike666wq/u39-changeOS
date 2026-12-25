package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * v10.1.0 Pure-Java Ops Runbook / Skill Catalog (Alma skills parity).
 * - Built-in 6 concise SRE runbooks tailored for U39 + LAN/Public Linux clusters.
 * - Optionally loads custom Markdown skills from <home>/ops_skills/*.md.
 */
final class OpsSkillCatalog {

    static final class Skill {
        final String id;
        final String title;
        final String desc;
        final String prompt;
        final String systemAddon;
        final boolean custom;

        Skill(String id, String title, String desc, String prompt, String systemAddon, boolean custom) {
            this.id = id;
            this.title = title;
            this.desc = desc;
            this.prompt = prompt;
            this.systemAddon = systemAddon == null ? "" : systemAddon;
            this.custom = custom;
        }
    }

    private final File customDir;

    OpsSkillCatalog(File homeDir) {
        this.customDir = homeDir != null ? new File(homeDir, "ops_skills") : null;
    }

    List<Skill> listAll() {
        List<Skill> out = new ArrayList<>(builtIns());
        if (customDir != null && customDir.isDirectory()) {
            File[] files = customDir.listFiles((d, name) -> name.toLowerCase().endsWith(".md"));
            if (files != null) {
                Arrays.sort(files);
                for (File f : files) {
                    try {
                        String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
                        if (raw.isEmpty()) continue;
                        String base = f.getName().replaceAll("\\.md$", "");
                        String body = raw.length() > 1600 ? raw.substring(0, 1600) : raw;
                        out.add(new Skill("custom:" + base, base, "自定义 Markdown 运维剧本",
                                "请按技能「" + base + "」执行检查并汇报结果", body, true));
                    } catch (Exception ignored) { }
                }
            }
        }
        return out;
    }

    static List<Skill> builtIns() {
        List<Skill> out = new ArrayList<>();
        out.add(new Skill(
                "cluster-patrol",
                "全集群深度巡检",
                "并发探活所有远端节点 + 检查本机 UML，输出健康总表",
                "执行一次全集群深度巡检：先实时探活全部远端节点，再检查本机 UML，输出结构化健康表与异常项修复建议。",
                "【技能 SOP：全集群深度巡检】必须先调用 probe_cluster(nodeId='all') 实时探测全部纳管节点；绝不能把“未探活”当成“失联”。汇总输出使用 Markdown 表格（列：节点 | 类型 | 状态/延迟 | CPU | 内存 | 磁盘 | 容器 | 异常服务），最后列出风险与建议动作。",
                false));
        out.add(new Skill(
                "systemd-triage",
                "异常 Systemd 诊断修复",
                "定位 failed 单元并读取 journalctl 日志，给出根因与修复动作",
                "检查当前目标（或全集群）异常的 systemd 单元，读取对应 journalctl 日志分析根因并给出修复方案。",
                "【技能 SOP：Systemd 诊断】先调用 probe_cluster 或 systemd_inspect(filter='failed') 找到具体异常单元，再逐个调用 systemd_inspect(unit=...) 查看日志。区分“无害历史残留（可建议 reset-failed）”与“持续崩溃服务（给出具体修复）”。变更前先说明原因等待审批。",
                false));
        out.add(new Skill(
                "container-troubleshoot",
                "容器故障与资源排查",
                "排查 Exited/Restarting 容器与高内存占用容器",
                "排查当前节点所有异常或高资源占用 Docker 容器，查看报错日志并给出优化或重启建议。",
                "【技能 SOP：容器排查】先调用 docker_list 确认容器状态，再对异常容器调用 docker_logs(tail=80)，必要时调用 node_telemetry 查看 docker stats。输出 Markdown 表格汇总容器状态、问题原因和建议操作。",
                false));
        out.add(new Skill(
                "disk-inode-audit",
                "磁盘与 Inode 爆满分析",
                "分析根分区与 Docker 占用，列出安全清理建议",
                "帮我排查当前节点磁盘与 Inode 使用情况，看看哪些目录或 Docker 资源占用最大，给出安全清理建议。",
                "【技能 SOP：磁盘分析】使用只读工具（node_telemetry / docker_list / fs_list）或安全只读命令（df -h、df -i）检查空间与 Inode，严禁未经确认执行删除或 prune；提供可复制的清理命令代码块。",
                false));
        out.add(new Skill(
                "network-tunnel-check",
                "网络端口与隧道体检",
                "检查平板端口映射、SSH 隧道及远端监听状态",
                "检查当前本机端口转发、SSH 隧道以及目标节点的监听端口和网络连接状态。",
                "【技能 SOP：网络体检】先调用 network_ports 查看 U39 端口转发和 SSH 隧道，再在目标节点执行只读 ss -tulpn 检查监听端口，汇总是否存在冲突或未监听问题。",
                false));
        out.add(new Skill(
                "compose-audit",
                "Compose 配置审阅",
                "检查 Compose 编排的端口、卷挂载、内存上限与重启策略",
                "列出当前节点运行中的容器与 Compose 目录，检查配置是否存在端口暴露、数据未持久化或内存无限制等隐患。",
                "【技能 SOP：Compose 审阅】先调用 docker_list 和 fs_list 检查编排文件，再用 fs_read 读取关键 compose.yml，重点检查 privileged、docker.sock 挂载、密码明文、restart 策略与资源限制。",
                false));
        return out;
    }
}
