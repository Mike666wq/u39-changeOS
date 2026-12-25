package local.u39.containers;

import java.util.Locale;

/**
 * v10.6.0 Pure-Java Telemetry Glossary & Sensor Chinese Semantics (zero Android dependencies).
 * Maps raw Linux hwmon / ACPI / NVMe / GPU / Wi-Fi / Android thermal labels, console metrics,
 * and listening ports into human-readable Chinese names, normal ranges, and operational explanations.
 */
final class TelemetryGlossary {

    static final class SensorInfo {
        final String zhName;
        final String rawLabel;
        final String chip;
        final String category;
        final String statusLabel; // 正常 | 偏高 | 过热
        final int severity;       // 0 = normal, 1 = warn, 2 = critical
        final String normalRange;
        final String explanation;

        SensorInfo(String zhName, String rawLabel, String chip, String category,
                   String statusLabel, int severity, String normalRange, String explanation) {
            this.zhName = zhName;
            this.rawLabel = rawLabel;
            this.chip = chip;
            this.category = category;
            this.statusLabel = statusLabel;
            this.severity = severity;
            this.normalRange = normalRange;
            this.explanation = explanation;
        }
    }

    static final class MetricInfo {
        final String title;
        final String value;
        final String meaning;
        final String reference;

        MetricInfo(String title, String value, String meaning, String reference) {
            this.title = title;
            this.value = value;
            this.meaning = meaning;
            this.reference = reference;
        }
    }

    static final class PortInfo {
        final String port;
        final String process;
        final String serviceName;
        final String explanation;

        PortInfo(String port, String process, String serviceName, String explanation) {
            this.port = port;
            this.process = process;
            this.serviceName = serviceName;
            this.explanation = explanation;
        }
    }

    private TelemetryGlossary() { }

    static SensorInfo describeSensor(String label, String chip, double tempC) {
        String raw = label == null ? "" : label.trim();
        String ch = chip == null ? "" : chip.trim();
        String lowL = raw.toLowerCase(Locale.ROOT);
        String lowC = ch.toLowerCase(Locale.ROOT);

        String zh;
        String cat;
        double warnC = 70.0;
        double critC = 85.0;
        String desc;

        if (lowL.contains("电池") || lowL.startsWith("bat") || lowL.contains("battery") || lowL.contains("mtktsbattery")) {
            zh = "电池温度";
            cat = "电源 / 电池";
            warnC = 38.0;
            critC = 43.0;
            desc = "反映电池电芯当前温度；边充边跑高负载容器时温度会上升，长期过热会影响续航与电池寿命。";
        } else if (lowL.startsWith("package id") || "x86_pkg_temp".equals(lowL)) {
            String idx = extractTrailingNumber(raw);
            zh = idx.isEmpty() ? "CPU 封装总温" : ("CPU 封装总温 #" + idx);
            cat = "处理器";
            warnC = 70.0;
            critC = 85.0;
            desc = "整个 CPU 封装芯片的综合最高温度（包含所有核心与核显），是判断处理器散热余量的核心指标。";
        } else if (lowL.startsWith("core ") || lowL.matches("core\\s*\\d+")) {
            String idx = extractTrailingNumber(raw);
            zh = idx.isEmpty() ? "CPU 核心温度" : ("CPU 核心 " + idx);
            cat = "处理器";
            warnC = 70.0;
            critC = 85.0;
            desc = "单个 CPU 物理核心的实时芯片结温，高负载编译或多线程任务时局部核心会先升温。";
        } else if ("tctl".equals(lowL) || "tdie".equals(lowL) || lowC.contains("k10temp") || lowC.contains("zenpower")) {
            if (lowL.startsWith("tccd")) {
                String idx = extractTrailingNumber(raw);
                zh = idx.isEmpty() ? "AMD CPU CCD 温度" : ("AMD CPU CCD " + idx);
                desc = "AMD Ryzen/EPYC 内部单个计算芯片簇（CCD）的实测温度。";
            } else {
                zh = "AMD CPU 核心控制温";
                desc = "AMD 处理器向风扇调速与降频策略报告的综合控制温度（Tctl/Tdie），与封装核心温接近。";
            }
            cat = "处理器";
            warnC = 72.0;
            critC = 88.0;
        } else if ("coretemp".equals(lowL) || (lowC.contains("coretemp") && lowL.isEmpty())) {
            zh = "Intel CPU 温度";
            cat = "处理器";
            warnC = 70.0;
            critC = 85.0;
            desc = "Intel 处理器 coretemp 驱动报告的核心/封装温度。";
        } else if ("composite".equals(lowL) || lowC.contains("nvme") || lowL.contains("nvme")) {
            if (lowL.startsWith("sensor")) {
                String idx = extractTrailingNumber(raw);
                zh = idx.isEmpty() ? "NVMe 固态传感器" : ("NVMe 固态传感器 " + idx);
                desc = "NVMe 固态硬盘内部子区域（主控芯片或闪存颗粒）的辅助测温点。";
            } else {
                zh = "NVMe 固态综合温";
                desc = "NVMe 固态硬盘的综合工作温度，长期高于 70°C 可能触发读写降速保护。";
            }
            cat = "存储硬盘";
            warnC = 55.0;
            critC = 70.0;
        } else if (lowC.contains("drivetemp") || lowL.contains("drivetemp") || lowL.contains("hdd") || lowL.contains("ssd")) {
            zh = "硬盘温度";
            cat = "存储硬盘";
            warnC = 50.0;
            critC = 65.0;
            desc = "SATA/SAS 硬盘或固态盘 SMART 上报的盘体温度，建议保持通风良好。";
        } else if (lowL.contains("acpitz") || lowC.contains("acpitz")) {
            zh = "主板 ACPI 温区";
            cat = "主板 / 机箱";
            warnC = 65.0;
            critC = 80.0;
            desc = "BIOS/ACPI 固件暴露的综合温区读数，通常靠近主板供电或 CPU 附近，用于系统风扇策略。";
        } else if (lowL.startsWith("pch") || lowC.startsWith("pch")) {
            zh = "主板芯片组 (PCH)";
            cat = "主板 / 机箱";
            warnC = 70.0;
            critC = 85.0;
            desc = "Intel 主板南桥芯片组（PCH）温度，负责 USB、PCIe、SATA 等外设总线通信。";
        } else if (lowL.contains("iwlwifi") || lowC.contains("iwlwifi")
                || lowL.contains("ath10k") || lowC.contains("ath10k")
                || lowL.contains("ath11k") || lowC.contains("ath11k")
                || lowL.contains("mt7921") || lowC.contains("mt7921")
                || lowL.contains("rtw") || lowC.contains("rtw")
                || lowL.contains("wifi") || lowL.contains("wlan")) {
            zh = "Wi-Fi 无线网卡";
            cat = "网络硬件";
            warnC = 65.0;
            critC = 80.0;
            desc = "无线网卡射频模块与主控温度，大流量下载或热点转发时会明显升高。";
        } else if (lowC.contains("amdgpu") || lowC.contains("nouveau") || lowC.contains("nvidia")
                || lowL.contains("amdgpu") || lowL.contains("nvidia") || lowL.startsWith("gpu")) {
            if ("junction".equals(lowL)) {
                zh = "GPU 热点温度";
                desc = "显卡芯片内部最热点（Hotspot/Junction）温度，通常比核心边缘温高 10–15°C。";
                warnC = 85.0;
                critC = 100.0;
            } else if ("mem".equals(lowL)) {
                zh = "GPU 显存温度";
                desc = "显卡显存颗粒区域测温，高显存占用或推理任务时升高明显。";
                warnC = 80.0;
                critC = 95.0;
            } else {
                zh = "GPU 显卡核心";
                desc = "显卡核心边缘（Edge）温度，反映整体 GPU 散热工况。";
                warnC = 75.0;
                critC = 88.0;
            }
            cat = "显卡 GPU";
        } else if (lowL.contains("spd5118") || lowC.contains("spd5118")
                || lowL.contains("jc42") || lowC.contains("jc42")
                || lowL.contains("sodimm") || lowL.contains("dimm") || lowL.contains("ddr")) {
            zh = "内存条温度";
            cat = "内存";
            warnC = 60.0;
            critC = 75.0;
            desc = "内存条（DDR/SO-DIMM）传感器温度，内存高频读写或机身积热时会上升。";
        } else if ("systin".equals(lowL)) {
            zh = "主板系统温";
            cat = "主板 / 机箱";
            warnC = 60.0;
            critC = 75.0;
            desc = "主板监控芯片（Super I/O）测得的主板环境/系统区域温度。";
        } else if ("cputin".equals(lowL)) {
            zh = "CPU 底座温";
            cat = "处理器";
            warnC = 68.0;
            critC = 82.0;
            desc = "主板监控芯片在 CPU 插槽附近测得的底座温度，通常低于核心结温。";
        } else if (lowL.startsWith("auxtin")) {
            String idx = extractTrailingNumber(raw);
            zh = idx.isEmpty() ? "主板辅助温" : ("主板辅助温 #" + idx);
            cat = "主板 / 机箱";
            warnC = 65.0;
            critC = 80.0;
            desc = "主板辅助测温通道，通常位于供电模块（VRM）或机箱气流位置。";
        } else if (lowL.startsWith("peci")) {
            zh = "CPU PECI 温";
            cat = "处理器";
            warnC = 70.0;
            critC = 85.0;
            desc = "通过 Intel PECI 总线读取的 CPU 数字化温度反馈，供主板调速使用。";
        } else if (lowL.contains("ambient") || lowL.contains("smbus")) {
            zh = "环境/机身温";
            cat = "主板 / 机箱";
            warnC = 55.0;
            critC = 70.0;
            desc = "机箱或主板环境传感器温度，受室温与散热风道影响最大。";
        } else if (lowL.equals("b0d4") || lowL.startsWith("int3400") || lowL.equals("tcpu") || lowL.matches("sen\\d+")) {
            zh = "平台温控区";
            cat = "主板 / 机箱";
            warnC = 68.0;
            critC = 82.0;
            desc = "Intel 笔记本/迷你主机 DPTF 平台温控传感器，用于协调 CPU 功耗与风扇策略。";
        } else if (lowL.contains("mtktscpu") || lowL.contains("cpu-thermal") || lowL.contains("bigcore") || lowL.contains("littlecore")) {
            zh = "SoC CPU 热区";
            cat = "处理器";
            warnC = 68.0;
            critC = 82.0;
            desc = "ARM / 移动端 SoC 内部处理器核心热区温度。";
        } else if (lowL.contains("soc-thermal") || lowL.contains("soc_thermal")) {
            zh = "SoC 芯片热区";
            cat = "处理器";
            warnC = 68.0;
            critC = 82.0;
            desc = "SoC 芯片片上综合热区温度，影响系统温控限频。";
        } else if (lowL.contains("pmic")) {
            zh = "电源管理 IC";
            cat = "电源 / 供电";
            warnC = 65.0;
            critC = 80.0;
            desc = "主板电源管理芯片（PMIC）温度，负责为 CPU、内存及外设稳压供电。";
        } else if (lowL.matches("thermal_zone\\d+")) {
            String idx = extractTrailingNumber(raw);
            zh = idx.isEmpty() ? "系统热区" : ("系统热区 " + idx);
            cat = "系统热区";
            warnC = 70.0;
            critC = 85.0;
            desc = "内核 thermal 子系统上报的通用热区节点，可能对应处理器、供电或主板区域。";
        } else if (lowL.startsWith("sensor") && !ch.isEmpty()) {
            String idx = extractTrailingNumber(raw);
            zh = ch + (idx.isEmpty() ? " 传感器" : (" 传感器 " + idx));
            cat = "硬件传感器";
            warnC = 65.0;
            critC = 80.0;
            desc = "由驱动 " + ch + " 上报的板载测温通道（原始名 " + raw + "）。";
        } else if (lowL.equals("edge")) {
            zh = "GPU 显卡核心";
            cat = "显卡 GPU";
            warnC = 75.0;
            critC = 88.0;
            desc = "显卡或加速芯片的核心边缘（Edge）温度。";
        } else if (lowL.equals("temp1") || lowL.equals("temp2") || lowL.equals("temp3")) {
            String idx = extractTrailingNumber(raw);
            zh = ch.isEmpty() ? ("温度通道 " + idx) : (ch + " 温度 #" + idx);
            cat = "硬件传感器";
            warnC = 70.0;
            critC = 85.0;
            desc = "Linux hwmon 通用测温通道" + (ch.isEmpty() ? "" : ("（所属驱动：" + ch + "）")) + "。";
        } else {
            zh = raw.isEmpty() ? "未知传感器" : ("硬件传感器 (" + raw + ")");
            cat = "硬件传感器";
            warnC = 70.0;
            critC = 85.0;
            desc = "来自 Linux 内核 hwmon/thermal 子系统的实时温度读数"
                    + (ch.isEmpty() ? "。" : ("（所属驱动：" + ch + "）。"));
        }

        int sev = tempC >= critC ? 2 : (tempC >= warnC ? 1 : 0);
        String status = sev == 2 ? "过热" : (sev == 1 ? "偏高" : "正常");
        String range = String.format(Locale.US, "正常 < %.0f°C · 偏高 %.0f–%.0f°C · 过热 ≥ %.0f°C",
                warnC, warnC, critC, critC);
        return new SensorInfo(zh, raw, ch, cat, status, sev, range, desc);
    }

    static MetricInfo explainMetric(String key, String value) {
        String k = key == null ? "" : key.trim();
        String v = value == null ? "--" : value.trim();
        String meaning;
        String ref;

        if ("CPU 负载".equals(k)) {
            meaning = "当前主机 CPU 总时间中非空闲占比，结合 1/5/15 分钟平均负载判断是否算力吃紧。";
            ref = "建议持续负载 < 70%；高于 85% 需排查高 CPU 进程或扩容。";
        } else if ("内存与缓存".equals(k)) {
            meaning = "反映主机实际已分配内存占比。Linux 会把空闲内存用于 Buffers/Cached 加速磁盘读写，这部分可随时回收。";
            ref = "已用占比 < 75% 较充裕；> 90% 可能触发 Swap 抖动或 OOM。";
        } else if ("存储与 I/O".equals(k)) {
            meaning = "根分区空间占用百分比及当前实时磁盘读写吞吐量。";
            ref = "空间建议 < 80%，避免日志爆盘导致服务写入失败。";
        } else if ("网络与健康".equals(k)) {
            meaning = "汇总实时上下行网速、核心温度与异常 systemd 服务数。";
            ref = "异常服务应为 0；若网速异常飙升可检查端口与活跃连接。";
        } else if ("系统发行版".equals(k)) {
            meaning = "主机当前安装的 Linux 操作系统名称与版本号。";
            ref = "来源于 /etc/os-release 的 PRETTY_NAME 字段。";
        } else if ("内核与架构".equals(k)) {
            meaning = "当前运行的 Linux 内核版本与 CPU 指令集架构（如 x86_64、aarch64）。";
            ref = "拉取 Docker 镜像或编译二进制时需匹配此架构。";
        } else if ("虚拟化 / CPU".equals(k)) {
            meaning = "标识物理裸金属或虚拟化环境（kvm/docker/lxc 等）及处理器型号。";
            ref = "虚拟机环境可额外关注 CPU Steal 占比（宿主机争抢）。";
        } else if ("主频 / 调速器".equals(k) || "宿主 CPU / 调速器".equals(k)) {
            meaning = "CPU 当前工作主频、最低/最高频范围及 Linux 频率调节策略（governor）。";
            ref = "performance 偏性能，schedutil/ondemand 兼顾能效与响应。";
        } else if ("运行时间".equals(k) || "宿主运行时长".equals(k) || "UML 运行时间".equals(k)) {
            meaning = "系统自上次开机以来的连续运行时长。";
            ref = "若长时间未重启且收到安全更新提示，建议择机维护重启。";
        } else if ("服务器时钟".equals(k)) {
            meaning = "主机当前系统时间与时区。";
            ref = "TLS 证书校验、日志对齐与定时任务均依赖准确时钟。";
        } else if ("平均负载 (1/5/15)".equals(k) || "UML 平均负载".equals(k)) {
            meaning = "过去 1、5、15 分钟内处于可运行或不可中断 I/O 等待状态的平均任务数。";
            ref = "通常低于 CPU 核心数表示流畅；长期高于核心数说明存在排队瓶颈。";
        } else if ("上下文切换 / 中断".equals(k)) {
            meaning = "每秒进程/线程上下文切换次数（ctxt）与硬件/软中断次数（intr）。";
            ref = "数值骤增通常代表高并发网络包、锁争用或频繁 I/O 唤醒。";
        } else if ("进程 / 僵尸数".equals(k) || "UML 进程/任务".equals(k)) {
            meaning = "当前正在运行的任务数 / 总任务数，以及处于 Z（僵尸）状态的已退出未回收进程。";
            ref = "僵尸进程长期增多通常说明父进程未正确调用 wait() 回收。";
        } else if ("文件句柄 (FD)".equals(k) || "UML 文件句柄".equals(k)) {
            meaning = "内核已打开的文件描述符数量（包含文件、管道、Socket）与系统上限。";
            ref = "接近上限会导致无法新建连接或打开文件。";
        } else if ("根分区 Inode".equals(k)) {
            meaning = "根分区文件索引节点（Inode）使用率。即使磁盘空间还有剩余，小文件过多耗尽 Inode 也会无法写入。";
            ref = "建议保持 < 80%。";
        } else if ("在线登录用户".equals(k)) {
            meaning = "当前通过 SSH 或本地终端登录主机的活跃会话数。";
            ref = "非预期在线会话建议核查「安全审计与内核限额」中的登录来源 IP。";
        } else if ("Docker 状态".equals(k) || "UML Docker".equals(k)) {
            meaning = "Docker 引擎版本、运行中容器/总容器数、暂停容器及本地镜像数量。";
            ref = "若容器数长期膨胀可定期清理无用镜像和退出容器。";
        } else if ("服务与防火墙".equals(k)) {
            meaning = "当前处于 running 状态的 systemd 服务数、failed 异常服务数与防火墙状态。";
            ref = "公网主机建议开启 ufw / firewalld / nftables 并保持异常服务为 0。";
        } else if ("连接通道 / 延迟".equals(k)) {
            meaning = "当前 SSH 会话连接地址、端口以及最近一次 TCP/SSH 探测往返耗时。";
            ref = "局域网通常 < 30ms；公网服务器取决于线路与物理距离。";
        } else if ("主机名".equals(k)) {
            meaning = "操作系统配置的 Hostname，用于局域网识别与终端提示符。";
            ref = "可在系统内通过 hostnamectl 修改。";
        } else if ("安全模块 / 防火墙".equals(k)) {
            meaning = "内核强制访问控制（SELinux / AppArmor）与系统防火墙启用状态。";
            ref = "Enforcing / enabled 表示安全策略正在生效。";
        } else if ("内核 OOM 终止".equals(k)) {
            meaning = "开机以来因内存耗尽触发内核 OOM Killer 强杀进程的累计次数（来自 /proc/vmstat）。";
            ref = "正常应为 0；若 > 0 说明曾出现内存打满，建议排查大内存容器或加 Swap。";
        } else if ("定时任务 (Timers)".equals(k)) {
            meaning = "当前处于活跃调度状态的 systemd timer 定时器数量。";
            ref = "覆盖日志轮转、证书续期、自动更新等周期性维护任务。";
        } else if ("时钟同步 (NTP)".equals(k)) {
            meaning = "表示主机系统时钟是否已通过 NTP / timedatectl 与标准时间源同步。";
            ref = "建议保持「已同步」，避免证书或分布式任务时钟偏移。";
        } else if ("系统重启状态".equals(k)) {
            meaning = "检测是否存在 /var/run/reboot-required，提示内核或关键系统库更新是否需要重启生效。";
            ref = "公网服务器建议在低峰期计划性重启以完成漏洞修复。";
        } else if ("内核限额".equals(k)) {
            meaning = "pid_max 为系统允许的最大进程 ID / 并发任务上限；somaxconn 为 TCP 全连接队列最大长度。";
            ref = "高并发网关或容器宿主机可适当调高 somaxconn。";
        } else if ("Swap 分页页数".equals(k)) {
            meaning = "内核累计从交换分区换入（pswpin）与换出（pswpout）的内存页数。";
            ref = "若短时间内持续快速上涨，说明物理内存吃紧、系统正在抖动。";
        } else if ("连接追踪 Conntrack".equals(k)) {
            meaning = "Netfilter 连接追踪表当前条目数与上限，NAT、防火墙和 Docker 端口转发均依赖此表。";
            ref = "占用超过 80% 可能导致新连接被丢弃，需要调大 nf_conntrack_max。";
        } else if ("设备 / SoC".equals(k)) {
            meaning = "当前 Android 平板宿主的品牌、型号与底层芯片平台（SoC）。";
            ref = "用于确认硬件能力、散热规格与驱动支持范围。";
        } else if ("系统 / ABI".equals(k)) {
            meaning = "Android 系统版本、API 级别以及原生指令集 ABI（arm64-v8a）。";
            ref = "决定可加载的原生组件与容器指令集。";
        } else if ("内核版本".equals(k)) {
            meaning = "Android 宿主底层 Linux 内核版本号。";
            ref = "影响 cgroup、eBPF、PSI 与文件系统等特性支持。";
        } else if ("平均负载 / 线程".equals(k)) {
            meaning = "宿主负载（若 SELinux 允许读取 /proc/loadavg）与本应用当前活跃 Java 线程数。";
            ref = "部分 Android 11+ SELinux 策略会限制普通应用读取 /proc/loadavg。";
        } else if ("App JVM 堆".equals(k)) {
            meaning = "当前 U39 管理应用自身的 Java 堆已用内存与上限，并非整个平板系统内存。";
            ref = "保持在上限 60% 以下运行流畅且很少触发 GC 卡顿。";
        } else if ("UML 实例规格".equals(k)) {
            meaning = "当前选中的本机 UML Linux 虚拟机分配的虚拟核数、内存与启停状态。";
            ref = "可在「计算」或实例设置中按需调整规格。";
        } else if ("电量与状态".equals(k)) {
            meaning = "当前平板电池百分比及充放电状态。";
            ref = "长时间无人值守运行容器时建议保持外接供电。";
        } else if ("供电方式 / 健康".equals(k)) {
            meaning = "当前电源接入类型（AC/USB/无线/电池）与系统评估的电池健康度。";
            ref = "显示「过热」或「过压」时建议先断开快充降温。";
        } else if ("电池电压".equals(k)) {
            meaning = "当前电芯两端实时电压（毫伏）。";
            ref = "单节锂电通常在 3500–4400 mV 区间；满电约 4200–4380 mV。";
        } else if ("实时电流 / 功率".equals(k)) {
            meaning = "由 Android BatteryManager 上报的实时充放电电流与估算功率。";
            ref = "部分平板固件或满电浮充状态下可能返回 0 或不支持读取。";
        } else if ("宿主实时网速".equals(k)) {
            meaning = "通过 TrafficStats 连续两次采样计算的平板整机实时上下行速率。";
            ref = "首次采样完成后，下次刷新即显示瞬时速率。";
        } else if ("宿主开机累计流量".equals(k)) {
            meaning = "平板自本次开机以来的全局总下载与总上传字节数。";
            ref = "重启设备后重新累计。";
        } else if ("UML 磁盘镜像".equals(k)) {
            meaning = "当前本机 UML Linux 实例数据盘镜像（data.img）占用的宿主存储空间。";
            ref = "镜像越大可容纳的容器与卷越多。";
        } else if ("活跃网卡数量".equals(k)) {
            meaning = "当前处于 UP 状态且非回环（lo）的宿主 IPv4 网络接口数量。";
            ref = "同一局域网设备可通过显示的 wlan0 IP 访问暴露的端口。";
        } else if ("UML 累计流量".equals(k)) {
            meaning = "UML 虚拟机内网卡累计收发字节数。";
            ref = "仅统计虚拟机内部网络协议栈流量。";
        } else {
            meaning = "当前实时采样得到的系统遥测指标，点击「复制数值」可快速提取完整原始值。";
            ref = "指标随控制台自动刷新周期或手动采样实时更新。";
        }
        return new MetricInfo(k, v, meaning, ref);
    }

    static PortInfo describePort(String rawEntry) {
        String s = rawEntry == null ? "" : rawEntry.trim();
        String port = s;
        String proc = "";
        int slash = s.indexOf('/');
        if (slash >= 0) {
            port = s.substring(0, slash).trim();
            proc = s.substring(slash + 1).trim();
        }
        String svc;
        String exp;
        if ("22".equals(port)) {
            svc = "SSH 远程登录";
            exp = "安全外壳协议端口，用于远程终端管理与文件传输；公网建议配合密钥认证与防火墙限制。";
        } else if ("53".equals(port)) {
            svc = "DNS 域名解析";
            exp = "本机或容器域名解析服务端口（如 systemd-resolved、dnsmasq 或 CoreDNS）。";
        } else if ("80".equals(port)) {
            svc = "HTTP Web 服务";
            exp = "明文网页或反向代理入口端口，常用于跳转至 HTTPS 或承接内网 Web 应用。";
        } else if ("443".equals(port)) {
            svc = "HTTPS 加密 Web 服务";
            exp = "基于 TLS 加密的标准 Web 服务或反向代理入口端口。";
        } else if ("3306".equals(port)) {
            svc = "MySQL / MariaDB";
            exp = "关系型数据库服务端口，生产环境不建议直接暴露给公网。";
        } else if ("5432".equals(port)) {
            svc = "PostgreSQL";
            exp = "PostgreSQL 数据库服务端口，建议仅监听 127.0.0.1 或内网网段。";
        } else if ("6379".equals(port)) {
            svc = "Redis 缓存";
            exp = "内存键值数据库端口，务必设置密码或仅限本机访问以防未授权入侵。";
        } else if ("27017".equals(port)) {
            svc = "MongoDB";
            exp = "文档型数据库服务端口，建议启用认证并限制来源 IP。";
        } else if ("8080".equals(port) || "8081".equals(port) || "8000".equals(port)
                || "3000".equals(port) || "5173".equals(port) || "8443".equals(port)
                || "8765".equals(port) || "8787".equals(port)) {
            svc = "Web / API 应用端口";
            exp = "常见的自托管面板、前后端服务、文件管理器或中继 API 监听端口。";
        } else if ("9000".equals(port) || "9090".equals(port)) {
            svc = "管理面板 / 监控指标";
            exp = "常见于对象存储、容器面板或 Prometheus 指标抓取端口。";
        } else if ("11211".equals(port)) {
            svc = "Memcached / 组网服务";
            exp = "标准归属为 Memcached；若进程显示 easytier 等，则是自定义组网/控制面监听端口。";
        } else if ("10000".equals(port)) {
            svc = "代理 / 面板监听端口";
            exp = "常见于 Webmin、Xray 或内网穿透/反向代理容器映射端口。";
        } else if ("7000".equals(port)) {
            svc = "FRP 服务端控制端口";
            exp = "常见于 frps 内网穿透服务端接收客户端注册与心跳的控制端口。";
        } else {
            svc = proc.isEmpty() ? "自定义监听端口" : ("进程服务 (" + proc + ")");
            exp = "该端口当前处于 TCP LISTEN 状态，等待入站连接请求。";
        }
        return new PortInfo(port, proc, svc, exp);
    }

    private static String extractTrailingNumber(String s) {
        if (s == null || s.isEmpty()) return "";
        int end = s.length() - 1;
        while (end >= 0 && !Character.isDigit(s.charAt(end))) end--;
        if (end < 0) return "";
        int start = end;
        while (start >= 0 && Character.isDigit(s.charAt(start))) start--;
        return s.substring(start + 1, end + 1);
    }
}
