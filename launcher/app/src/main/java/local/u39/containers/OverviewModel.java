package local.u39.containers;

import java.util.*;

/**
 * 2.9 Tablet-Standalone Overview Dashboard Model.
 * Pure Java aggregator for global platform KPIs, health advisories, and quick-action routing.
 */
final class OverviewModel {

    enum Severity { OK, WARN, ERROR }

    static final class Advisory {
        final Severity severity;
        final String title;
        final String detail;
        final String actionLabel;
        final String targetTab; // "settings" | "network" | "monitor" | "images" | "terminal" | "boot"

        Advisory(Severity severity, String title, String detail, String actionLabel, String targetTab) {
            this.severity = severity;
            this.title = title;
            this.detail = detail;
            this.actionLabel = actionLabel;
            this.targetTab = targetTab;
        }
    }

    static final class Input {
        String instanceId = "default";
        String instanceName = "默认实例";
        int cpus = 2;
        int memMb = 512;
        int webPort = 39488;
        long diskBytes = 0L;
        long hostFreeBytes = 0L;
        boolean linuxRunning = false;
        boolean ptyReady = false;
        boolean sessionOnline = false;
        boolean nextOnline = false;
        long lastBootDurationMs = 0L;
        boolean cleanUnmount = true;
        String lastExitReason = RecoveryManager.REASON_NONE;
        int runningContainers = 0;
        int totalContainers = 0;
        int installedApps = 0;
        int composeProjects = 0;
        int localImages = 0;
        int dockerVolumes = 0;
        int portRules = 0;
        int lanExposedPorts = 0;
        StabilityTracker.Summary stability;
        int historySamples = 0;
        int hostMemAvailableMb = 0;
        int hostMemTotalMb = 0;
        boolean debianRunning = false;
    }

    static final class Snapshot {
        final String engineHeadline;
        final String engineSubline;
        final String workloadHeadline;
        final String workloadSubline;
        final String storageHeadline;
        final String storageSubline;
        final String stabilityHeadline;
        final String stabilitySubline;
        final List<Advisory> advisories;

        Snapshot(String engineHeadline, String engineSubline,
                 String workloadHeadline, String workloadSubline,
                 String storageHeadline, String storageSubline,
                 String stabilityHeadline, String stabilitySubline,
                 List<Advisory> advisories) {
            this.engineHeadline = engineHeadline;
            this.engineSubline = engineSubline;
            this.workloadHeadline = workloadHeadline;
            this.workloadSubline = workloadSubline;
            this.storageHeadline = storageHeadline;
            this.storageSubline = storageSubline;
            this.stabilityHeadline = stabilityHeadline;
            this.stabilitySubline = stabilitySubline;
            this.advisories = Collections.unmodifiableList(advisories);
        }
    }

    static Snapshot build(Input in) {
        String bootStr = in.lastBootDurationMs > 0
                ? String.format(Locale.US, "%.1fs", in.lastBootDurationMs / 1000.0)
                : "未记录";
        String engineHeadline = in.linuxRunning ? "运行中" : "已关机";
        String engineSubline = in.linuxRunning
                ? ((in.ptyReady ? "PTY 就绪" : "PTY 初始化") + " · " + (in.sessionOnline ? "联网" : "离线") + " · 启动 " + bootStr)
                : ((in.cleanUnmount ? "洁净卸盘" : "需磁盘检查") + " · 下次" + (in.nextOnline ? "联网" : "离线") + " · :" + in.webPort);

        String workloadHeadline = in.linuxRunning
                ? (in.runningContainers + " / " + in.totalContainers + " 容器")
                : (in.installedApps + " 应用 / " + in.composeProjects + " 编排");
        String workloadSubline = in.linuxRunning
                ? ("已装应用 " + in.installedApps + " · 编排 " + in.composeProjects + " · 镜像 " + in.localImages)
                : ("停机态 · 端口规则 " + in.portRules + " 条");

        String storageHeadline = in.diskBytes > 0 ? GuestFiles.formatDiskSize(in.diskBytes) : "未初始化";
        String storageSubline = "宿主剩余 " + GuestFiles.formatDiskSize(Math.max(0L, in.hostFreeBytes))
                + (in.linuxRunning ? (" · 命名卷 " + in.dockerVolumes) : " · 实例独占盘");

        String stabilityHeadline = (in.stability != null && in.stability.enduranceTier != null)
                ? in.stability.enduranceTier
                : "尚未采样";
        String stabilitySubline = buildStabilitySubline(in.stability, in.historySamples);

        List<Advisory> advisories = new ArrayList<>();
        if (!in.cleanUnmount) {
            advisories.add(new Advisory(
                    Severity.ERROR,
                    "上次未检测到洁净卸盘信号",
                    "建议先在设置页执行只读离线 ext4 检查（e2fsck -f -n），确认磁盘健康后再启动。",
                    "前往恢复检查",
                    "settings"));
        }
        if (in.lanExposedPorts > 0) {
            advisories.add(new Advisory(
                    Severity.WARN,
                    "已开放 " + in.lanExposedPorts + " 条局域网监听端口",
                    "局域网设备可直接访问已开放的 0.0.0.0 服务，请确认对应应用已配置认证。",
                    "管理网络端口",
                    "network"));
        }
        if (in.stability != null) {
            double maxMem = Math.max(in.stability.batteryRunning.maxMemPct, in.stability.chargingRunning.maxMemPct);
            double maxTemp = Math.max(in.stability.batteryRunning.maxTempC, in.stability.chargingRunning.maxTempC);
            if (maxMem >= 85.0) {
                advisories.add(new Advisory(
                        Severity.WARN,
                        String.format(Locale.US, "客体内存峰值偏高 (%.0f%%)", maxMem),
                        "建议在设置中适当提高内存上限或停止闲置容器，避免 OOM 触发。",
                        "查看监控趋势",
                        "monitor"));
            }
            if (maxTemp >= 44.0) {
                advisories.add(new Advisory(
                        Severity.WARN,
                        String.format(Locale.US, "电池峰值温度较高 (%.1f°C)", maxTemp),
                        "长时间高负载或边充边跑可能升高温度，可进入监控页核对充放电分桶曲线。",
                        "查看监控趋势",
                        "monitor"));
            }
        }
        if (in.hostMemTotalMb > 0 && in.hostMemAvailableMb > 0) {
            if (in.hostMemAvailableMb < 512) {
                advisories.add(new Advisory(
                        Severity.ERROR,
                        "宿主可用内存告急 (" + in.hostMemAvailableMb + " / " + in.hostMemTotalMb + " MiB)",
                        "4 GB 平板可用内存低于 512 MiB；建议停止 Debian 13 或降低 UML 内存上限，防止 LMK 杀进程。",
                        "管理跨环境",
                        "env"));
            } else if (in.hostMemAvailableMb < 1024) {
                advisories.add(new Advisory(
                        Severity.WARN,
                        "宿主可用内存偏紧 (" + in.hostMemAvailableMb + " / " + in.hostMemTotalMb + " MiB)",
                        "建议避免同时高负载运行 UML Alpine 与 Debian 13 Chroot，保持系统流畅。",
                        "查看跨环境",
                        "env"));
            }
        }
        if (in.linuxRunning && in.debianRunning) {
            advisories.add(new Advisory(
                    Severity.WARN,
                    "UML Alpine 与 Debian 13 正在共存运行",
                    "双环境并行将共享平板 4 GB 物理内存，请留意后台可用内存水位。",
                    "管理跨环境",
                    "env"));
        }
        if (!in.linuxRunning && in.cleanUnmount) {
            advisories.add(new Advisory(
                    Severity.OK,
                    "实例「" + in.instanceName + "」停机待命",
                    "当前保持零后台能耗；离线浏览项目、草稿编辑与备份恢复均无需启动 Linux。",
                    "立即启动 Linux",
                    "boot"));
        }
        if (in.installedApps == 0) {
            advisories.add(new Advisory(
                    Severity.OK,
                    "尚未通过应用中心安装开源应用",
                    "可从 12 款 ARM64 精选应用或任意 GitHub 仓库/Compose 链接一键分析并图形化部署。",
                    "打开应用中心",
                    "images"));
        }
        if (advisories.isEmpty()) {
            advisories.add(new Advisory(
                    Severity.OK,
                    "全部核心指标正常",
                    "实例隔离、端口安全、洁净卸盘与运行采样均处于健康状态。",
                    "打开终端",
                    "terminal"));
        }

        return new Snapshot(
                engineHeadline, engineSubline,
                workloadHeadline, workloadSubline,
                storageHeadline, storageSubline,
                stabilityHeadline, stabilitySubline,
                advisories);
    }

    private static String buildStabilitySubline(StabilityTracker.Summary s, int count) {
        if (s == null || count <= 0) return "暂无历史样本 · 打开监控页自动采集";
        if (s.batteryRunning.count > 0) {
            return String.format(Locale.US, "电池运行 %d 次 · 均温 %.1f°C · 样本 %d/%d",
                    s.batteryRunning.count, s.batteryRunning.avgTempC, count, StabilityTracker.MAX_POINTS);
        }
        if (s.chargingRunning.count > 0) {
            return String.format(Locale.US, "插电运行 %d 次 · 均温 %.1f°C · 样本 %d/%d",
                    s.chargingRunning.count, s.chargingRunning.avgTempC, count, StabilityTracker.MAX_POINTS);
        }
        return "停机基线 " + s.idle.count + " 次 · 样本 " + count + "/" + StabilityTracker.MAX_POINTS;
    }
}
