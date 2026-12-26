package local.u39.containers;

import java.util.*;

/**
 * v6.0 Product Experience Layer: Basic vs Pro UI Mode, Graceful Capability Degradation
 * Matrix, and First-Run / On-Demand Onboarding Guide (pure Java, unit-testable).
 */
final class ProductExperience {

    enum UiMode {
        PRO("pro", "专业模式", "展示全部 9 个工作区（含编排、数据卷、网络与多环境管理）"),
        BASIC("basic", "普通模式", "精简侧边栏，仅保留监控、容器、镜像、终端与设置");

        final String id;
        final String label;
        final String summary;

        UiMode(String id, String label, String summary) {
            this.id = id;
            this.label = label;
            this.summary = summary;
        }

        static UiMode fromId(String id) {
            if ("basic".equalsIgnoreCase(id)) return BASIC;
            return PRO;
        }
    }

    /**
     * Nav indices match MainActivity constants:
     * 0=OVERVIEW, 1=CONTAINERS, 2=COMPOSE, 3=IMAGES, 4=VOLUMES,
     * 5=NETWORK, 6=TERMINAL, 7=MONITOR(merged/hidden), 8=ENV, 9=SETTINGS.
     */
    static boolean isNavVisible(int navIndex, UiMode mode) {
        if (navIndex == 7) return false; // merged into OVERVIEW
        if (mode == UiMode.BASIC) {
            return navIndex == 0 || navIndex == 1 || navIndex == 3 || navIndex == 6 || navIndex == 9 || navIndex == 10 || navIndex == 11 || navIndex == 12;
        }
        return navIndex >= 0 && navIndex <= 12;
    }

    static final class CapabilityRow {
        final String name;
        final boolean available;
        final String status;
        final String fallbackNote;

        CapabilityRow(String name, boolean available, String status, String fallbackNote) {
            this.name = name;
            this.available = available;
            this.status = status;
            this.fallbackNote = fallbackNote;
        }
    }

    static final class DegradationReport {
        final List<CapabilityRow> rows;
        final int readyCount;
        final int totalCount;

        DegradationReport(List<CapabilityRow> rows) {
            this.rows = Collections.unmodifiableList(rows);
            int ok = 0;
            for (CapabilityRow r : rows) if (r.available) ok++;
            this.readyCount = ok;
            this.totalCount = rows.size();
        }

        String formatSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("设备能力自检（").append(readyCount).append("/").append(totalCount).append(" 项就绪）\n\n");
            for (CapabilityRow r : rows) {
                sb.append(r.available ? "[就绪] " : "[降级] ")
                        .append(r.name).append("：").append(r.status).append("\n")
                        .append("  → ").append(r.fallbackNote).append("\n");
            }
            return sb.toString();
        }
    }

    static DegradationReport evaluateDegradation(boolean rootAvailable,
                                                 boolean debianAvailable,
                                                 boolean umlRunning,
                                                 boolean dockerReady,
                                                 boolean onlineEnabled) {
        List<CapabilityRow> rows = new ArrayList<>();
        rows.add(new CapabilityRow("Android 宿主与本机管理", true, "正常",
                "始终可用：支持本地配置、备份校验、离线文档与 Android 端 GitHub 发现"));
        rows.add(new CapabilityRow("Android Root 权限（PHH）", rootAvailable,
                rootAvailable ? "已授权" : "未授权或未启用",
                rootAvailable ? "可用于 Android Root 终端与 Debian Chroot 启停"
                              : "优雅降级：无需 Root 即可完整运行 UML、Docker、Podman 与普通终端"));
        rows.add(new CapabilityRow("Debian 13 Chroot", debianAvailable,
                debianAvailable ? "可访问" : "未运行或需 Root",
                debianAvailable ? "支持通过 u39ctl 安全进入并完成目标空间二次身份核验"
                                : "优雅降级：可单独使用 UML Linux 与容器环境"));
        rows.add(new CapabilityRow("UML Linux 虚拟机", umlRunning,
                umlRunning ? "运行中" : "已关机",
                umlRunning ? "独立 ARM64 内核与 ext4 数据盘已挂载，支持多容器运行"
                           : "优雅降级：可在停机态安全执行数据盘扩容、快照、备份与离线 fsck"));
        rows.add(new CapabilityRow("Docker / Podman 容器运行时", dockerReady,
                dockerReady ? "已就绪" : "等待 UML 启动",
                dockerReady ? "支持容器、Compose 编排、命名卷 4 状态检查与端口转发"
                            : "点击左下角「启动 Linux 虚拟机」后自动恢复全部容器操作"));
        rows.add(new CapabilityRow("客体联网与代理", onlineEnabled,
                onlineEnabled ? "已开启" : "离线模式",
                onlineEnabled ? "支持在线拉取 ARM64 镜像与 GitHub 开源项目部署"
                              : "优雅降级：已缓存镜像、本地文件与已部署容器仍可正常离线运行"));
        return new DegradationReport(rows);
    }

    static String buildOnboardingGuide(DegradationReport report, UiMode mode) {
        StringBuilder sb = new StringBuilder();
        sb.append("优学派 U39 Linux 管理器 v6.0 正式版\n");
        sb.append("当前界面模式：").append(mode.label).append("（").append(mode.summary).append("）\n\n");
        sb.append(report.formatSummary()).append("\n");
        sb.append("推荐日常工作流：\n");
        sb.append("1. 点击左下角「启动 Linux 虚拟机」拉起 ARM64 UML 与 Docker。\n");
        sb.append("2. 在「镜像 → GitHub 开源项目」中通过 9 维兼容检测与向导部署 ARM64 应用。\n");
        sb.append("3. 在「设置」中按需切换资源档位（轻量/均衡/高性能）与服务器运行模式（手动/常驻/节能）。\n");
        sb.append("4. 修改或升级数据库类容器前，先在「设置」中创建快照或导出完整环境备份。\n\n");
        sb.append("安全边界：保留 Android 日常功能与 SELinux Enforcing；默认仅绑定 127.0.0.1，不自动开放公网端口。");
        return sb.toString();
    }
}
