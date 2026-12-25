package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * v9.1.0 Regression Tests for Rich Cluster Switcher, Scoped Auto-Refresh Policy & ServerBox Metrics:
 * - ClusterStateStore.PollPolicy & isEligibleForAutoPoll (ACTIVE_ONLY, LAN_ONLY, ALL, per-node autoPoll=false)
 * - NodeExtrasStore 7th TSV column autoPoll persistence, backward-compatible 6-col load, setAutoPoll()
 * - ClusterNodeState v9.1 metrics: CPUFREQ_KHZ/MHZ & formatCpuFreq, TASKS, FDS, INODE, TCP,
 *   NETSPD (linkSpeedMbps), SWAPDEV, NVIDIA & DRM GPU, and StatusHistory TCP_ESTAB / GPU_UTIL series.
 */
final class V91MetricsAndSwitcherRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        // 1. PollPolicy eligibility matrix
        check("ACTIVE_ONLY polls ONLY active node",
                ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ACTIVE_ONLY,
                        "n_mint", "n_mint", ClusterStateStore.NetworkScope.LAN, true)
                        && !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ACTIVE_ONLY,
                        "n_pub", "n_mint", ClusterStateStore.NetworkScope.PUBLIC, true));
        check("LAN_ONLY skips PUBLIC node even if active",
                ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.LAN_ONLY,
                        "n_mint", "n_pub", ClusterStateStore.NetworkScope.LAN, true)
                        && !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.LAN_ONLY,
                        "n_pub", "n_pub", ClusterStateStore.NetworkScope.PUBLIC, true));
        check("ALL polls both LAN and PUBLIC",
                ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ALL,
                        "n_pub", "n_mint", ClusterStateStore.NetworkScope.PUBLIC, true));
        check("per-node autoPoll=false overrides ALL and ACTIVE_ONLY",
                !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ALL,
                        "n_pub", "n_pub", ClusterStateStore.NetworkScope.PUBLIC, false)
                        && !ClusterStateStore.isEligibleForAutoPoll(ClusterStateStore.PollPolicy.ACTIVE_ONLY,
                        "n_pub", "n_pub", ClusterStateStore.NetworkScope.PUBLIC, false));
        check("PollPolicy cycles ACTIVE_ONLY -> LAN_ONLY -> ALL -> ACTIVE_ONLY",
                ClusterStateStore.PollPolicy.ACTIVE_ONLY.next() == ClusterStateStore.PollPolicy.LAN_ONLY
                        && ClusterStateStore.PollPolicy.LAN_ONLY.next() == ClusterStateStore.PollPolicy.ALL
                        && ClusterStateStore.PollPolicy.ALL.next() == ClusterStateStore.PollPolicy.ACTIVE_ONLY);

        // 2. NodeExtrasStore 7th column autoPoll & backward compatibility
        File tmp = Files.createTempDirectory("u39-v91-").toFile();
        try {
            File tsv = new File(tmp, NodeExtrasStore.FILE_NAME);
            String legacy6 = "# nodeId\twolMac\twolBroadcastIp\tjumpNodeId\talterHost\talterPort\n"
                    + "n_old\t\t\t\t192.168.31.10\t22\n";
            Files.write(tsv.toPath(), legacy6.getBytes(StandardCharsets.UTF_8));
            NodeExtrasStore es = new NodeExtrasStore(tmp);
            NodeExtrasStore.NodeExtras oldEx = es.get("n_old");
            check("legacy 6-col TSV defaults autoPoll=true", oldEx.autoPoll && "192.168.31.10".equals(oldEx.alterHost));

            es.setAutoPoll("n_pub", false);
            NodeExtrasStore reloaded = new NodeExtrasStore(tmp);
            check("autoPoll=false persists even when all other fields empty", !reloaded.get("n_pub").autoPoll);
            reloaded.setAutoPoll("n_pub", true);
            check("setAutoPoll(true) re-enables and clears empty record", reloaded.get("n_pub").autoPoll);
        } finally {
            File[] fs = tmp.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            tmp.delete();
        }

        // 3. v9.1 rich telemetry parsing (NVIDIA GPU, freq KHz, tasks, FDs, inode, TCP, link speed, swap areas)
        String script = ClusterNodeState.buildRawRichTelemetryScript(false);
        check("v9.1 script collects freq/tasks/fds/inode/tcp/netspd/swapdev/gpu",
                script.contains("U39_RT_CPUFREQ_") && script.contains("U39_RT_TASKS=")
                        && script.contains("U39_RT_FDS=") && script.contains("U39_RT_INODE=")
                        && script.contains("U39_RT_TCP=") && script.contains("U39_RT_NETSPD|")
                        && script.contains("U39_RT_SWAPDEV|") && script.contains("U39_RT_GPU="));

        String nvSample = "U39_RT_OK=1\n"
                + "U39_RT_HOST=gpu-box\n"
                + "U39_RT_CPUFREQ_KHZ=3450000\n"
                + "U39_RT_TASKS=3/412\n"
                + "U39_RT_FDS=4096|9223372036854775807\n"
                + "U39_RT_INODE=17%\n"
                + "U39_RT_TCP=42|9|15|3\n"
                + "U39_RT_NETIF0|enp3s0|5000000|2000000\n"
                + "U39_RT_NETSPD|enp3s0|2500\n"
                + "U39_RT_SWAPDEV|/swapfile|file|4194304|524288\n"
                + "U39_RT_GPU=NVIDIA GeForce RTX 4090|63|8192|24564|58|215.4\n";
        ClusterNodeState.RichTelemetry t = ClusterNodeState.parseRichTelemetry(nvSample, null, 10_000L);
        check("CPU freq KHz -> 3.45 GHz", t.cpuFreqMhz == 3450 && "3.45 GHz".equals(t.formatCpuFreq()));
        check("tasks 3/412", t.tasksRunning == 3 && t.tasksTotal == 412);
        check("fds 4096/max", t.fdOpen == 4096L && t.fdMax == Long.MAX_VALUE);
        check("root inode 17%", t.rootInodePct == 17);
        check("TCP 42/9/15/3", t.hasTcpStats && t.tcpEstab == 42 && t.tcpListen == 9 && t.tcpTimeWait == 15 && t.tcpOther == 3);
        check("NIC linkSpeedMbps == 2500", t.netIfaces.size() == 1 && t.netIfaces.get(0).linkSpeedMbps == 2500);
        check("swap area parsed", t.swapAreas.size() == 1
                && "/swapfile".equals(t.swapAreas.get(0).path)
                && t.swapAreas.get(0).totalMb == 4096 && t.swapAreas.get(0).usedMb == 512);
        check("NVIDIA GPU parsed", t.hasGpu() && t.gpu.name.contains("4090")
                && t.gpu.utilPct == 63 && t.gpu.memUsedMb == 8192 && t.gpu.memTotalMb == 24564
                && Math.abs(t.gpu.tempC - 58.0) < 0.01 && Math.abs(t.gpu.powerW - 215.4) < 0.01);

        // 4. StatusHistory records TCP_ESTAB & GPU_UTIL
        ClusterStateStore store = new ClusterStateStore();
        store.recordTelemetry("gpu-box", t);
        ClusterStateStore.StatusHistory h = store.history("gpu-box");
        check("StatusHistory records TCP_ESTAB & GPU_UTIL",
                Math.abs(h.latest(ClusterStateStore.StatusHistory.Series.TCP_ESTAB) - 42.0) < 0.01
                        && Math.abs(h.latest(ClusterStateStore.StatusHistory.Series.GPU_UTIL) - 63.0) < 0.01);

        // 5. Fallback MHz & DRM GPU (zero VRAM/temp)
        String mhzSample = "U39_RT_OK=1\n"
                + "U39_RT_CPUFREQ_MHZ=850.2\n"
                + "U39_RT_GPU=card0|28|0|0|0|0\n";
        ClusterNodeState.RichTelemetry t2 = ClusterNodeState.parseRichTelemetry(mhzSample, null, 20_000L);
        check("CPU freq MHz -> 850 MHz", t2.cpuFreqMhz == 850 && "850 MHz".equals(t2.formatCpuFreq()));
        check("DRM GPU parsed", t2.hasGpu() && "card0".equals(t2.gpu.name) && t2.gpu.utilPct == 28 && t2.gpu.memTotalMb == 0);

        // 6. v10.4.0 Comprehensive ServerBox+ Telemetry Parsing
        String v104Sample = "U39_RT_OK=1\n"
                + "U39_RT_HOST=srv-pro\n"
                + "U39_RT_OS=Ubuntu 24.04\n"
                + "U39_RT_KERNEL=6.8.0\n"
                + "U39_RT_ARCH=x86_64\n"
                + "U39_RT_VIRT=kvm\n"
                + "U39_RT_TIME=2026-12-25 22:30:00 CST\n"
                + "U39_RT_GW=192.168.31.1 (eth0)\n"
                + "U39_RT_DNS=223.5.5.5,1.1.1.1\n"
                + "U39_RT_ZOMBIE=2\n"
                + "U39_RT_FW=ufw: active\n"
                + "U39_RT_USERS=3\n"
                + "U39_RT_ACTIVE_SVC=42\n"
                + "U39_RT_DIMG=18\n"
                + "U39_RT_DPAUSED=1\n"
                + "U39_RT_CPUGOV=schedutil|800000|4800000\n"
                + "U39_RT_PSI=1.25|0.50|6.10\n"
                + "U39_RT_MEMINFO=16777216|4194304|8388608|4194304|4194304|524288|2097152|393216|131072|65536\n"
                + "U39_RT_DF|/dev/nvme0n1p2|ext4|100G|40G|55G|42%|/\n"
                + "U39_RT_DF|/dev/sda1|ext4|2T|1.6T|300G|85%|/data\n"
                + "U39_RT_DFINODE|/|12%\n"
                + "U39_RT_DFINODE|/data|31%\n"
                + "U39_RT_LSBLK|NAME=\"nvme0n1\" SIZE=\"512110190592\" TYPE=\"disk\" TRAN=\"nvme\" FSTYPE=\"\" MOUNTPOINT=\"\" MODEL=\"Samsung 990\"\n"
                + "U39_RT_LSBLK|NAME=\"nvme0n1p2\" SIZE=\"107374182400\" TYPE=\"part\" TRAN=\"\" FSTYPE=\"ext4\" MOUNTPOINT=\"/\" MODEL=\"\"\n"
                + "U39_RT_SENS|nvme|39000\n"
                + "U39_RT_SENS|Package id 0|54000\n"
                + "U39_RT_SENS|Package id 0|54000\n"
                + "U39_RT_TCP=120|14|30|4|5\n"
                + "U39_RT_LISTEN=22/sshd\n"
                + "U39_RT_LISTEN=443/nginx\n"
                + "U39_RT_IFIP|eth0|192.168.31.60/24\n"
                + "U39_RT_IFIP6|eth0|2409:8a00::1/64\n"
                + "U39_RT_NETMETA|eth0|up|1500|aa:bb:cc:dd:ee:ff\n"
                + "U39_RT_T0=100.0\n"
                + "U39_RT_CPU0=cpu 1000 0 500 8000 200 100 50 150\n"
                + "U39_RT_STATX0=100000|50000\n"
                + "U39_RT_NETIF0|eth0|10000|5000|1|2|0|3\n"
                + "U39_RT_DISKIO0|nvme0n1|2000|1000\n"
                + "U39_RT_T1=101.0\n"
                + "U39_RT_CPU1=cpu 1200 0 600 8500 250 150 50 250\n"
                + "U39_RT_STATX1=105000|52000\n"
                + "U39_RT_NETIF1|eth0|20240|10120|1|4|0|3\n"
                + "U39_RT_DISKIO1|nvme0n1|4048|2024\n"
                + "U39_RT_PROC|101|root|35.2|4.1|dockerd\n"
                + "U39_RT_MPROC|202|www|2.0|18.5|nginx\n";
        ClusterNodeState.RichTelemetry t3 = ClusterNodeState.parseRichTelemetry(v104Sample, null, 30_000L);
        check("v10.4 root mount sorted first + inode merged",
                t3.disks.size() == 2 && "/".equals(t3.disks.get(0).mountPoint)
                        && t3.disks.get(0).inodePct == 12 && t3.disks.get(1).inodePct == 31);
        check("v10.4 lsblk parsed with transport & model",
                t3.blockDevices.size() == 2 && "nvme".equals(t3.blockDevices.get(0).transport)
                        && "Samsung 990".equals(t3.blockDevices.get(0).model));
        check("v10.4 sensors dedup & primary CPU temp picked",
                t3.sensors.size() == 2 && "Package id 0".equals(t3.tempLabel) && Math.abs(t3.tempCelsius - 54.0) < 0.01);
        check("v10.4 CPU steal/irq/ctxt/intr/governor",
                t3.cpuStealPct > 0.0 && t3.cpuIrqPct > 0.0
                        && t3.ctxSwitchesPerSec == 5000L && t3.interruptsPerSec == 2000L
                        && "schedutil".equals(t3.cpuGovernor) && t3.cpuMinMhz == 800 && t3.cpuMaxMhz == 4800);
        check("v10.4 memory slab/shmem/dirty",
                t3.memSlabMb == 384 && t3.memShmemMb == 128 && t3.memDirtyMb == 64);
        check("v10.4 PSI/virt/fw/gw/dns/zombie/users/docker",
                "1.25".equals(t3.psiCpuAvg10) && "6.10".equals(t3.psiIoAvg10)
                        && "kvm".equals(t3.virtType) && "ufw: active".equals(t3.firewallStatus)
                        && t3.defaultGateway.contains("192.168.31.1") && t3.dnsServers.contains("223.5.5.5")
                        && t3.zombieProcs == 2 && t3.loggedInUsers == 3
                        && t3.activeServices == 42 && t3.dockerImages == 18 && t3.dockerPaused == 1);
        check("v10.4 TCP 5-state + listen ports",
                t3.tcpCloseWait == 4 && t3.listeningPorts.size() == 2 && "22/sshd".equals(t3.listeningPorts.get(0)));
        check("v10.4 NIC IPv4/IPv6/MAC/MTU/oper/drops",
                t3.netIfaces.size() == 1 && "192.168.31.60/24".equals(t3.netIfaces.get(0).ipAddr)
                        && "2409:8a00::1/64".equals(t3.netIfaces.get(0).ipv6Addr)
                        && "aa:bb:cc:dd:ee:ff".equals(t3.netIfaces.get(0).macAddr)
                        && t3.netIfaces.get(0).mtu == 1500 && "up".equals(t3.netIfaces.get(0).operState)
                        && t3.netIfaces.get(0).totalDropAndErrors() == 8L);
        check("v10.4 per-device disk IO",
                t3.diskIoDevices.size() == 1 && "nvme0n1".equals(t3.diskIoDevices.get(0).device)
                        && t3.diskIoDevices.get(0).readBps > 0L && t3.diskIoDevices.get(0).writeBps > 0L);
        check("v10.4 dual top procs",
                t3.topProcs.size() == 1 && "dockerd".equals(t3.topProcs.get(0).command)
                        && t3.topMemProcs.size() == 1 && "nginx".equals(t3.topMemProcs.get(0).command));

        // 7. v10.4.0 ResourceMonitor local UML extended sections
        String umlRaw = "===LOAD===\n0.42 0.30 0.25 2/128 991\n"
                + "===MEM===\nMemTotal: 1024000 kB\nMemAvailable: 512000 kB\nBuffers: 65536 kB\nCached: 131072 kB\n"
                + "===MOUNTS===\n/dev/ubd0|4.0G|1.2G|2.8G|30%|/persist\n"
                + "===FDS===\n1024\t0\t65536\n"
                + "===TCP===\n8|4|2|1|0\n"
                + "===NET===\n409600|204800\n"
                + "===PROCS===\n12|root|51200|dockerd\n";
        ResourceMonitor.GuestSnapshot gs = ResourceMonitor.parseGuestSnapshot(umlRaw, 50_000L);
        check("UML buffers/cached/tasks",
                gs.memBuffersKb == 65536L && gs.memCachedKb == 131072L
                        && gs.tasksRunning == 2 && gs.tasksTotal == 128);
        check("UML mounts/fds/tcp/net/procs",
                gs.disks.size() == 1 && "/persist".equals(gs.disks.get(0).mountPoint)
                        && gs.fdOpen == 1024L && gs.fdMax == 65536L
                        && gs.hasTcpStats && gs.tcpEstab == 8 && gs.tcpCloseWait == 1
                        && gs.netRxBytes == 409600L && gs.netTxBytes == 204800L
                        && gs.topProcs.size() == 1 && "dockerd".equals(gs.topProcs.get(0).command));

        // 8. v10.5.0 Native Panoramic Telemetry (containers, UDP/SYN_RECV/conntrack, audit, ioUtilPct, RO mounts)
        String v105Script = ClusterNodeState.buildRawRichTelemetryScript(true);
        check("v10.5 script emits UDP/CONT/SEC/VMSTAT/CONNTRACK/KLIM/TIMERS/ROMNT",
                v105Script.contains("U39_RT_UDP=")
                        && v105Script.contains("U39_RT_CONT|")
                        && v105Script.contains("U39_RT_SEC=")
                        && v105Script.contains("U39_RT_VMSTAT=")
                        && v105Script.contains("U39_RT_CONNTRACK=")
                        && v105Script.contains("U39_RT_KLIM=")
                        && v105Script.contains("U39_RT_TIMERS=")
                        && v105Script.contains("U39_RT_ROMNT="));
        check("v10.5 script mawk-safe (no {2} quantifier)",
                !v105Script.contains("[0-9A-Fa-f]{2}"));

        String v105Sample = "U39_RT_OK=1\n"
                + "U39_RT_HOST=node-pan\n"
                + "U39_RT_OS=Debian 12\n"
                + "U39_RT_KERNEL=6.1.0\n"
                + "U39_RT_ARCH=amd64\n"
                + "U39_RT_TCP=50|12|6|2|3|7\n"
                + "U39_RT_UDP=18|6\n"
                + "U39_RT_CONT|nginx|running|Up 3 days|nginx:alpine|80/tcp, 443/tcp\n"
                + "U39_RT_CONT|redis|paused|Up 1 day (Paused)|redis:7|6379/tcp\n"
                + "U39_RT_WHO|root     pts/0        2026-12-25 22:00 (192.168.31.10)\n"
                + "U39_RT_LAST|root     pts/0        192.168.31.10    Fri Dec 25 22:00   still logged in\n"
                + "U39_RT_SEC=AppArmor: enabled\n"
                + "U39_RT_VMSTAT=3|1200|450\n"
                + "U39_RT_REBOOT=1\n"
                + "U39_RT_CONNTRACK=1024|65536\n"
                + "U39_RT_KLIM=4194304|4096\n"
                + "U39_RT_NTP=yes\n"
                + "U39_RT_TIMERS=9\n"
                + "U39_RT_ROMNT=/mnt/backup\n"
                + "U39_RT_T0=100.0\n"
                + "U39_RT_DISKIO0|sda|2000|1000|5000\n"
                + "U39_RT_T1=101.0\n"
                + "U39_RT_DISKIO1|sda|4048|2024|5420\n";
        ClusterNodeState.RichTelemetry t4 = ClusterNodeState.parseRichTelemetry(v105Sample, null, 60_000L);
        check("v10.5 TCP 6-field SYN_RECV & UDP parsed",
                t4.hasTcpStats && t4.tcpEstab == 50 && t4.extra.tcpSynRecv == 7
                        && t4.extra.hasUdpStats && t4.extra.udpSockets == 18 && t4.extra.udpListen == 6);
        check("v10.5 containers brief parsed",
                t4.extra.containers.size() == 2
                        && t4.extra.containers.get(0).isRunning()
                        && "nginx".equals(t4.extra.containers.get(0).name)
                        && !t4.extra.containers.get(1).isRunning());
        check("v10.5 audit/vmstat/conntrack/klim/ntp/timers/reboot/romnt",
                t4.extra.activeSessions.size() == 1 && t4.extra.recentLogins.size() == 1
                        && "AppArmor: enabled".equals(t4.extra.securityModule)
                        && t4.extra.oomKills == 3L && t4.extra.swapInPages == 1200L && t4.extra.swapOutPages == 450L
                        && t4.extra.rebootRequired && t4.extra.conntrackCount == 1024L && t4.extra.conntrackMax == 65536L
                        && t4.extra.pidMax == 4194304 && t4.extra.somaxconn == 4096
                        && "yes".equals(t4.extra.ntpSync) && t4.extra.activeTimers == 9
                        && t4.extra.readOnlyMounts.size() == 1 && "/mnt/backup".equals(t4.extra.readOnlyMounts.get(0)));
        check("v10.5 4-field DISKIO ioUtilPct computed",
                t4.diskIoDevices.size() == 1 && t4.diskIoDevices.get(0).ioUtilPct == 42);
        // Backward compatibility: legacy 3-field DISKIO & 5-field TCP
        check("v10.5 legacy 3-field DISKIO keeps ioUtilPct == -1",
                t3.diskIoDevices.size() == 1 && t3.diskIoDevices.get(0).ioUtilPct == -1
                        && t3.extra.tcpSynRecv == 0 && !t3.extra.hasUdpStats);

        // 9. v10.6.0 TelemetryGlossary & 4-field U39_RT_SENS|label|val|chip
        TelemetryGlossary.SensorInfo sPkg = TelemetryGlossary.describeSensor("Package id 0", "coretemp", 58.0);
        check("glossary Intel Package id 0",
                "CPU 封装总温 #0".equals(sPkg.zhName) && sPkg.severity == 0 && "正常".equals(sPkg.statusLabel));
        TelemetryGlossary.SensorInfo sCore = TelemetryGlossary.describeSensor("Core 3", "coretemp", 76.0);
        check("glossary Intel Core 3 warn",
                "CPU 核心 3".equals(sCore.zhName) && sCore.severity == 1 && "偏高".equals(sCore.statusLabel));
        TelemetryGlossary.SensorInfo sAmd = TelemetryGlossary.describeSensor("Tctl", "k10temp", 90.0);
        check("glossary AMD Tctl critical",
                "AMD CPU 核心控制温".equals(sAmd.zhName) && sAmd.severity == 2 && "过热".equals(sAmd.statusLabel));
        TelemetryGlossary.SensorInfo sCcd = TelemetryGlossary.describeSensor("Tccd1", "k10temp", 61.0);
        check("glossary AMD Tccd1", "AMD CPU CCD 1".equals(sCcd.zhName));
        TelemetryGlossary.SensorInfo sNvme = TelemetryGlossary.describeSensor("Composite", "nvme", 44.0);
        check("glossary NVMe Composite", "NVMe 固态综合温".equals(sNvme.zhName) && sNvme.severity == 0);
        TelemetryGlossary.SensorInfo sNvmeS1 = TelemetryGlossary.describeSensor("Sensor 1", "nvme", 58.0);
        check("glossary NVMe Sensor 1 warn",
                "NVMe 固态传感器 1".equals(sNvmeS1.zhName) && sNvmeS1.severity == 1);
        TelemetryGlossary.SensorInfo sWifi = TelemetryGlossary.describeSensor("iwlwifi_1", "iwlwifi_1", 49.0);
        check("glossary Wi-Fi", "Wi-Fi 无线网卡".equals(sWifi.zhName));
        TelemetryGlossary.SensorInfo sAcpi = TelemetryGlossary.describeSensor("acpitz", "acpitz", 41.0);
        check("glossary ACPI", "主板 ACPI 温区".equals(sAcpi.zhName));
        TelemetryGlossary.SensorInfo sPch = TelemetryGlossary.describeSensor("pch_cannonlake", "pch_cannonlake", 52.0);
        check("glossary PCH", "主板芯片组 (PCH)".equals(sPch.zhName));
        TelemetryGlossary.SensorInfo sGpu = TelemetryGlossary.describeSensor("edge", "amdgpu", 60.0);
        check("glossary GPU edge", "GPU 显卡核心".equals(sGpu.zhName));
        TelemetryGlossary.SensorInfo sSys = TelemetryGlossary.describeSensor("SYSTIN", "nct6775", 38.0);
        check("glossary SYSTIN", "主板系统温".equals(sSys.zhName));
        TelemetryGlossary.SensorInfo sBat = TelemetryGlossary.describeSensor("电池热区", "", 24.0);
        check("glossary battery", "电池温度".equals(sBat.zhName) && sBat.severity == 0);
        TelemetryGlossary.SensorInfo sMtk = TelemetryGlossary.describeSensor("mtktscpu", "thermal", 45.0);
        check("glossary mtktscpu", "SoC CPU 热区".equals(sMtk.zhName));
        TelemetryGlossary.SensorInfo sFallback = TelemetryGlossary.describeSensor("Sensor 2", "mychip", 40.0);
        check("glossary fallback with chip", "mychip 传感器 2".equals(sFallback.zhName));

        TelemetryGlossary.MetricInfo mi = TelemetryGlossary.explainMetric("内核 OOM 终止", "1 次");
        check("glossary explainMetric OOM", mi.meaning.contains("OOM"));
        TelemetryGlossary.PortInfo pi = TelemetryGlossary.describePort("22/sshd");
        check("glossary describePort 22", "22".equals(pi.port) && "sshd".equals(pi.process) && pi.serviceName.contains("SSH"));

        String v106Sample = "U39_RT_OK=1\n"
                + "U39_RT_HOST=mint-test\n"
                + "U39_RT_SENS|Composite|41000|nvme\n"
                + "U39_RT_SENS|Package id 0|55000|coretemp\n"
                + "U39_RT_SENS|acpitz|39000\n";
        ClusterNodeState.RichTelemetry t5 = ClusterNodeState.parseRichTelemetry(v106Sample, null, 70_000L);
        check("v10.6 4-field U39_RT_SENS chip + 3-field legacy fallback",
                t5.sensors.size() == 3
                        && "nvme".equals(t5.sensors.get(0).chip)
                        && "coretemp".equals(t5.sensors.get(1).chip)
                        && "".equals(t5.sensors.get(2).chip));

        System.out.println("PASS: V91MetricsAndSwitcherRegressionTest (" + passed + " checks)");
    }
}
