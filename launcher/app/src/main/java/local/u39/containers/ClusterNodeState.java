package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v7.5.0 Pure-Java ServerBox-Inspired Cluster Node State Machine, TryLimiter & Rich Telemetry Parser.
 * - Explicit ConnState & ErrorKind taxonomy prevent retry storms and power instant 0ms password prompts.
 * - Single-shot rich telemetry command collects OS, Kernel, Uptime, Load 1/5/15, CPU delta%, RAM/Swap,
 *   Disk%, Network RX/TX B/s delta, Docker containers, and failed systemd service counts.
 * - Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class ClusterNodeState {
    static final int DEFAULT_MAX_RETRIES = 3;
    private static final Pattern TAG_PATTERN = Pattern.compile("#([^\\s#,;，；]{1,24})");
    private static final String[] REAL_IFACE_PREFIXES = {"eth", "wlan", "en", "ww", "wl"};

    private ClusterNodeState() { }

    enum ConnState {
        DISCONNECTED("已断开"),
        CONNECTING("连接中…"),
        CONNECTED("已连接"),
        LOADING("采集中…"),
        FINISHED("在线"),
        AUTH_REQUIRED("需认证"),
        FAILED("异常");

        final String label;
        ConnState(String label) { this.label = label; }
    }

    enum ErrorKind {
        NONE,
        AUTH_REQUIRED,
        AUTH_FAILED,
        TIMEOUT,
        NETWORK_ERROR,
        UNKNOWN
    }

    static final class TryLimiter {
        private final Map<String, Integer> counts = new ConcurrentHashMap<>();

        boolean canTry(String nodeId, int maxRetries) {
            if (nodeId == null || nodeId.isEmpty() || maxRetries <= 0) return true;
            Integer cur = counts.get(nodeId);
            return cur == null || cur < maxRetries;
        }

        int inc(String nodeId) {
            if (nodeId == null || nodeId.isEmpty()) return 0;
            Integer cur = counts.get(nodeId);
            int next = (cur == null ? 0 : cur) + 1;
            counts.put(nodeId, next);
            return next;
        }

        void reset(String nodeId) {
            if (nodeId != null && !nodeId.isEmpty()) counts.put(nodeId, 0);
        }

        int attempts(String nodeId) {
            if (nodeId == null || nodeId.isEmpty()) return 0;
            Integer cur = counts.get(nodeId);
            return cur == null ? 0 : cur;
        }
    }

    static final class DiskMountStat {
        final String device;
        final String mountPoint;
        final String fsType;
        final String usedHuman;
        final String totalHuman;
        final String availHuman;
        final int usedPct;
        final int inodePct;

        DiskMountStat(String device, String mountPoint, String fsType,
                      String usedHuman, String totalHuman, String availHuman,
                      int usedPct, int inodePct) {
            this.device = device == null ? "" : device;
            this.mountPoint = mountPoint == null ? "" : mountPoint;
            this.fsType = fsType == null ? "" : fsType;
            this.usedHuman = usedHuman == null ? "" : usedHuman;
            this.totalHuman = totalHuman == null ? "" : totalHuman;
            this.availHuman = availHuman == null ? "" : availHuman;
            this.usedPct = clampPct(usedPct);
            this.inodePct = inodePct < 0 ? -1 : clampPct(inodePct);
        }
    }

    static final class DiskIoStat {
        final String device;
        final long readBps;
        final long writeBps;
        final long totalReadBytes;
        final long totalWriteBytes;
        final int ioUtilPct; // -1 if unavailable

        DiskIoStat(String device, long readBps, long writeBps, long totalReadBytes, long totalWriteBytes) {
            this(device, readBps, writeBps, totalReadBytes, totalWriteBytes, -1);
        }

        DiskIoStat(String device, long readBps, long writeBps, long totalReadBytes, long totalWriteBytes, int ioUtilPct) {
            this.device = device == null ? "" : device;
            this.readBps = Math.max(0L, readBps);
            this.writeBps = Math.max(0L, writeBps);
            this.totalReadBytes = Math.max(0L, totalReadBytes);
            this.totalWriteBytes = Math.max(0L, totalWriteBytes);
            this.ioUtilPct = ioUtilPct < 0 ? -1 : clampPct(ioUtilPct);
        }
    }

    static final class ContainerBrief {
        final String name;
        final String state;
        final String status;
        final String image;
        final String ports;

        ContainerBrief(String name, String state, String status, String image, String ports) {
            this.name = name == null ? "" : name;
            this.state = state == null ? "" : state;
            this.status = status == null ? "" : status;
            this.image = image == null ? "" : image;
            this.ports = ports == null ? "" : ports;
        }

        boolean isRunning() {
            return "running".equalsIgnoreCase(state);
        }
    }

    static final class EasyTierPeer {
        final String ipv4;
        final String hostname;
        final String cost;
        final String latencyMs;
        final String loss;
        final String tunnel;
        final String nat;

        EasyTierPeer(String ipv4, String hostname, String cost, String latencyMs,
                     String loss, String tunnel, String nat) {
            this.ipv4 = ipv4 == null ? "" : ipv4.trim();
            this.hostname = hostname == null ? "" : hostname.trim();
            this.cost = cost == null ? "" : cost.trim();
            this.latencyMs = latencyMs == null ? "" : latencyMs.trim();
            this.loss = loss == null ? "" : loss.trim();
            this.tunnel = tunnel == null ? "" : tunnel.trim();
            this.nat = nat == null ? "" : nat.trim();
        }

        boolean isLocal() { return "Local".equalsIgnoreCase(cost); }
        boolean isP2p() { return "p2p".equalsIgnoreCase(cost); }
    }

    static final class TelemetryExtra {
        static final TelemetryExtra EMPTY = new TelemetryExtra(
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                "", -1L, false, 0,
                0, 0, false, 0,
                -1L, 0L, 0, 0, 0L, 0L, "", Collections.emptyList(),
                Collections.emptyList(), "");

        final List<ContainerBrief> containers;
        final List<String> activeSessions;
        final List<String> recentLogins;
        final String securityModule;
        final long oomKills;
        final boolean rebootRequired;
        final int activeTimers;
        final int udpSockets;
        final int udpListen;
        final boolean hasUdpStats;
        final int tcpSynRecv;
        final long conntrackCount;
        final long conntrackMax;
        final int pidMax;
        final int somaxconn;
        final long swapInPages;
        final long swapOutPages;
        final String ntpSync;
        final List<String> readOnlyMounts;
        final List<EasyTierPeer> easyTierPeers;
        final String easyTierProxyCidrs;

        TelemetryExtra(List<ContainerBrief> containers, List<String> activeSessions, List<String> recentLogins,
                       String securityModule, long oomKills, boolean rebootRequired, int activeTimers,
                       int udpSockets, int udpListen, boolean hasUdpStats, int tcpSynRecv,
                       long conntrackCount, long conntrackMax, int pidMax, int somaxconn,
                       long swapInPages, long swapOutPages, String ntpSync, List<String> readOnlyMounts) {
            this(containers, activeSessions, recentLogins, securityModule, oomKills, rebootRequired, activeTimers,
                    udpSockets, udpListen, hasUdpStats, tcpSynRecv, conntrackCount, conntrackMax, pidMax, somaxconn,
                    swapInPages, swapOutPages, ntpSync, readOnlyMounts, Collections.emptyList(), "");
        }

        TelemetryExtra(List<ContainerBrief> containers, List<String> activeSessions, List<String> recentLogins,
                       String securityModule, long oomKills, boolean rebootRequired, int activeTimers,
                       int udpSockets, int udpListen, boolean hasUdpStats, int tcpSynRecv,
                       long conntrackCount, long conntrackMax, int pidMax, int somaxconn,
                       long swapInPages, long swapOutPages, String ntpSync, List<String> readOnlyMounts,
                       List<EasyTierPeer> easyTierPeers, String easyTierProxyCidrs) {
            this.containers = containers == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(containers));
            this.activeSessions = activeSessions == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(activeSessions));
            this.recentLogins = recentLogins == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(recentLogins));
            this.securityModule = securityModule == null ? "" : securityModule;
            this.oomKills = oomKills < 0L ? -1L : oomKills;
            this.rebootRequired = rebootRequired;
            this.activeTimers = Math.max(0, activeTimers);
            this.udpSockets = Math.max(0, udpSockets);
            this.udpListen = Math.max(0, udpListen);
            this.hasUdpStats = hasUdpStats;
            this.tcpSynRecv = Math.max(0, tcpSynRecv);
            this.conntrackCount = conntrackCount < 0L ? -1L : conntrackCount;
            this.conntrackMax = Math.max(0L, conntrackMax);
            this.pidMax = Math.max(0, pidMax);
            this.somaxconn = Math.max(0, somaxconn);
            this.swapInPages = Math.max(0L, swapInPages);
            this.swapOutPages = Math.max(0L, swapOutPages);
            this.ntpSync = ntpSync == null ? "" : ntpSync;
            this.readOnlyMounts = readOnlyMounts == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(readOnlyMounts));
            this.easyTierPeers = easyTierPeers == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(easyTierPeers));
            this.easyTierProxyCidrs = easyTierProxyCidrs == null ? "" : easyTierProxyCidrs.trim();
        }

        int conntrackPct() {
            if (conntrackCount < 0L || conntrackMax <= 0L) return -1;
            return clampPct((int) Math.round(conntrackCount * 100.0 / conntrackMax));
        }
    }

    static final class BlockDeviceStat {
        final String name;
        final String sizeHuman;
        final String kind; // NVMe | SSD | HDD | Virt | disk | part | lvm
        final String model;
        final String transport;
        final String fsType;
        final String mountPoint;

        BlockDeviceStat(String name, String sizeHuman, String kind, String model) {
            this(name, sizeHuman, kind, model, "", "", "");
        }

        BlockDeviceStat(String name, String sizeHuman, String kind, String model,
                        String transport, String fsType, String mountPoint) {
            this.name = name == null ? "" : name;
            this.sizeHuman = sizeHuman == null ? "" : sizeHuman;
            this.kind = kind == null ? "" : kind;
            this.model = model == null ? "" : model;
            this.transport = transport == null ? "" : transport;
            this.fsType = fsType == null ? "" : fsType;
            this.mountPoint = mountPoint == null ? "" : mountPoint;
        }
    }

    static final class SensorReading {
        final String label;
        final double tempCelsius;
        final String chip;

        SensorReading(String label, double tempCelsius) {
            this(label, tempCelsius, "");
        }

        SensorReading(String label, double tempCelsius, String chip) {
            this.label = label == null ? "" : label;
            this.tempCelsius = tempCelsius;
            this.chip = chip == null ? "" : chip;
        }
    }

    static final class TopProcStat {
        final int pid;
        final String user;
        final double cpuPct;
        final double memPct;
        final String command;

        TopProcStat(int pid, String user, double cpuPct, double memPct, String command) {
            this.pid = Math.max(0, pid);
            this.user = user == null ? "" : user;
            this.cpuPct = Math.max(0.0, cpuPct);
            this.memPct = Math.max(0.0, memPct);
            this.command = command == null ? "" : command;
        }
    }

    static final class NetIfaceStat {
        final String name;
        final long rxBytes;
        final long txBytes;
        final long rxBps;
        final long txBps;
        final boolean physical;
        final int linkSpeedMbps;
        final String ipAddr;
        final String ipv6Addr;
        final String macAddr;
        final String operState;
        final int mtu;
        final long rxDrops;
        final long txDrops;
        final long rxErrors;
        final long txErrors;

        NetIfaceStat(String name, long rxBytes, long txBytes, long rxBps, long txBps, boolean physical) {
            this(name, rxBytes, txBytes, rxBps, txBps, physical, 0, "");
        }

        NetIfaceStat(String name, long rxBytes, long txBytes, long rxBps, long txBps, boolean physical, int linkSpeedMbps) {
            this(name, rxBytes, txBytes, rxBps, txBps, physical, linkSpeedMbps, "");
        }

        NetIfaceStat(String name, long rxBytes, long txBytes, long rxBps, long txBps, boolean physical,
                     int linkSpeedMbps, String ipAddr) {
            this(name, rxBytes, txBytes, rxBps, txBps, physical, linkSpeedMbps, ipAddr,
                    "", "", "", 0, 0L, 0L, 0L, 0L);
        }

        NetIfaceStat(String name, long rxBytes, long txBytes, long rxBps, long txBps, boolean physical,
                     int linkSpeedMbps, String ipAddr, String ipv6Addr, String macAddr,
                     String operState, int mtu, long rxDrops, long txDrops, long rxErrors, long txErrors) {
            this.name = name == null ? "" : name;
            this.rxBytes = Math.max(0L, rxBytes);
            this.txBytes = Math.max(0L, txBytes);
            this.rxBps = Math.max(0L, rxBps);
            this.txBps = Math.max(0L, txBps);
            this.physical = physical;
            this.linkSpeedMbps = Math.max(0, linkSpeedMbps);
            this.ipAddr = ipAddr == null ? "" : ipAddr;
            this.ipv6Addr = ipv6Addr == null ? "" : ipv6Addr;
            this.macAddr = macAddr == null ? "" : macAddr;
            this.operState = operState == null ? "" : operState;
            this.mtu = Math.max(0, mtu);
            this.rxDrops = Math.max(0L, rxDrops);
            this.txDrops = Math.max(0L, txDrops);
            this.rxErrors = Math.max(0L, rxErrors);
            this.txErrors = Math.max(0L, txErrors);
        }

        long totalDropAndErrors() {
            return rxDrops + txDrops + rxErrors + txErrors;
        }
    }

    static final class GpuStat {
        final String name;
        final int utilPct;
        final int memUsedMb;
        final int memTotalMb;
        final double tempC;
        final double powerW;

        GpuStat(String name, int utilPct, int memUsedMb, int memTotalMb, double tempC, double powerW) {
            this.name = name == null ? "" : name;
            this.utilPct = clampPct(utilPct);
            this.memUsedMb = Math.max(0, memUsedMb);
            this.memTotalMb = Math.max(0, memTotalMb);
            this.tempC = tempC;
            this.powerW = Math.max(0.0, powerW);
        }

        int memPct() {
            if (memTotalMb <= 0) return 0;
            return clampPct((int) Math.round(memUsedMb * 100.0 / memTotalMb));
        }
    }

    static final class SwapAreaStat {
        final String path;
        final String type;
        final int usedMb;
        final int totalMb;

        SwapAreaStat(String path, String type, int usedMb, int totalMb) {
            this.path = path == null ? "" : path;
            this.type = type == null ? "" : type;
            this.usedMb = Math.max(0, usedMb);
            this.totalMb = Math.max(0, totalMb);
        }

        int pct() {
            if (totalMb <= 0) return 0;
            return clampPct((int) Math.round(usedMb * 100.0 / totalMb));
        }
    }

    static final class RichTelemetry {
        final String hostname;
        final String osName;
        final String kernel;
        final String arch;
        final String uptimeHuman;
        final int cpuCores;
        final int cpuUsagePct;
        final double cpuUsagePctPrecise;
        final double cpuUserPct;
        final double cpuSysPct;
        final double cpuIowaitPct;
        final String cpuBrand;
        final double[] perCoreCpuPct;
        final String load1m;
        final String load5m;
        final String load15m;
        final int memUsedMb;
        final int memTotalMb;
        final int memBuffersMb;
        final int memCachedMb;
        final int swapUsedMb;
        final int swapTotalMb;
        final String diskSummary;
        final int diskPct;
        final long diskReadBps;
        final long diskWriteBps;
        final boolean hasDiskIoRate;
        final long rawDiskReadBytes;
        final long rawDiskWriteBytes;
        final long netRxBytes;
        final long netTxBytes;
        final long netRxBps;
        final long netTxBps;
        final boolean hasNetRate;
        final List<NetIfaceStat> netIfaces;
        final double tempCelsius;
        final String tempLabel;
        final String dockerVersion;
        final int runningContainers;
        final int totalContainers;
        final int failedServices;
        final List<String> failedUnitNames;
        final int cpuFreqMhz;
        final int tasksRunning;
        final int tasksTotal;
        final long fdOpen;
        final long fdMax;
        final int rootInodePct;
        final int tcpEstab;
        final int tcpListen;
        final int tcpTimeWait;
        final int tcpCloseWait;
        final int tcpOther;
        final boolean hasTcpStats;
        final int loggedInUsers;
        final GpuStat gpu;
        final List<SwapAreaStat> swapAreas;
        final List<DiskMountStat> disks;
        final List<BlockDeviceStat> blockDevices;
        final List<SensorReading> sensors;
        final List<TopProcStat> topProcs;
        final List<TopProcStat> topMemProcs;
        final List<DiskIoStat> diskIoDevices;
        final List<String> listeningPorts;
        final double cpuStealPct;
        final double cpuIrqPct;
        final long ctxSwitchesPerSec;
        final long interruptsPerSec;
        final String cpuGovernor;
        final int cpuMinMhz;
        final int cpuMaxMhz;
        final int memAvailMb;
        final int memSlabMb;
        final int memShmemMb;
        final int memDirtyMb;
        final String psiCpuAvg10;
        final String psiMemAvg10;
        final String psiIoAvg10;
        final int zombieProcs;
        final String virtType;
        final String serverTime;
        final String defaultGateway;
        final String dnsServers;
        final String firewallStatus;
        final int activeServices;
        final int dockerImages;
        final int dockerPaused;
        final long rawCpuTotal;
        final long rawCpuIdle;
        final long rawCpuUser;
        final long rawCpuSys;
        final long rawCpuIowait;
        final long rawCpuIrq;
        final long rawCpuSteal;
        final long rawCtxt;
        final long rawIntr;
        final Map<String, long[]> rawCoreCpu;
        final Map<String, long[]> rawNetIfaces;
        final Map<String, long[]> rawDiskIoDevices;
        final TelemetryExtra extra;
        final long sampledAtMs;

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, long rawCpuTotal, long rawCpuIdle, long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePct >= 0 ? cpuUsagePct : -1.0,
                    -1.0, -1.0, -1.0, "",
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct,
                    netRxBytes, netTxBytes, netRxBps, netTxBps,
                    (netRxBps > 0L || netTxBps > 0L),
                    dockerVersion, runningContainers, totalContainers,
                    failedServices, Collections.emptyList(),
                    rawCpuTotal, rawCpuIdle, 0L, 0L, 0L, sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePctPrecise,
                    cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, new double[0],
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, 0, 0, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct, 0L, 0L, false, 0L, 0L,
                    netRxBytes, netTxBytes, netRxBps, netTxBps, hasNetRate, Collections.emptyList(),
                    Double.NaN, "",
                    dockerVersion, runningContainers, totalContainers,
                    failedServices, failedUnitNames,
                    rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait,
                    Collections.emptyMap(), Collections.emptyMap(), sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      double[] perCoreCpuPct,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int memBuffersMb, int memCachedMb,
                      int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long diskReadBps, long diskWriteBps, boolean hasDiskIoRate,
                      long rawDiskReadBytes, long rawDiskWriteBytes,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      List<NetIfaceStat> netIfaces,
                      double tempCelsius, String tempLabel,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      Map<String, long[]> rawCoreCpu, Map<String, long[]> rawNetIfaces,
                      long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePctPrecise, cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, perCoreCpuPct,
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, memBuffersMb, memCachedMb, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct, diskReadBps, diskWriteBps, hasDiskIoRate, rawDiskReadBytes, rawDiskWriteBytes,
                    netRxBytes, netTxBytes, netRxBps, netTxBps, hasNetRate, netIfaces,
                    tempCelsius, tempLabel, dockerVersion, runningContainers, totalContainers, failedServices, failedUnitNames,
                    0, 0, 0, 0L, 0L, -1, 0, 0, 0, 0, false, null, Collections.emptyList(),
                    rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait,
                    rawCoreCpu, rawNetIfaces, sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      double[] perCoreCpuPct,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int memBuffersMb, int memCachedMb,
                      int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long diskReadBps, long diskWriteBps, boolean hasDiskIoRate,
                      long rawDiskReadBytes, long rawDiskWriteBytes,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      List<NetIfaceStat> netIfaces,
                      double tempCelsius, String tempLabel,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      int cpuFreqMhz, int tasksRunning, int tasksTotal,
                      long fdOpen, long fdMax, int rootInodePct,
                      int tcpEstab, int tcpListen, int tcpTimeWait, int tcpOther, boolean hasTcpStats,
                      GpuStat gpu, List<SwapAreaStat> swapAreas,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      Map<String, long[]> rawCoreCpu, Map<String, long[]> rawNetIfaces,
                      long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePctPrecise, cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, perCoreCpuPct,
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, memBuffersMb, memCachedMb, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct, diskReadBps, diskWriteBps, hasDiskIoRate, rawDiskReadBytes, rawDiskWriteBytes,
                    netRxBytes, netTxBytes, netRxBps, netTxBps, hasNetRate, netIfaces,
                    tempCelsius, tempLabel, dockerVersion, runningContainers, totalContainers, failedServices, failedUnitNames,
                    cpuFreqMhz, tasksRunning, tasksTotal, fdOpen, fdMax, rootInodePct,
                    tcpEstab, tcpListen, tcpTimeWait, 0, tcpOther, hasTcpStats, 0,
                    gpu, swapAreas, Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList(),
                    rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait,
                    rawCoreCpu, rawNetIfaces, sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      double[] perCoreCpuPct,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int memBuffersMb, int memCachedMb,
                      int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long diskReadBps, long diskWriteBps, boolean hasDiskIoRate,
                      long rawDiskReadBytes, long rawDiskWriteBytes,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      List<NetIfaceStat> netIfaces,
                      double tempCelsius, String tempLabel,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      int cpuFreqMhz, int tasksRunning, int tasksTotal,
                      long fdOpen, long fdMax, int rootInodePct,
                      int tcpEstab, int tcpListen, int tcpTimeWait, int tcpCloseWait, int tcpOther,
                      boolean hasTcpStats, int loggedInUsers,
                      GpuStat gpu, List<SwapAreaStat> swapAreas,
                      List<DiskMountStat> disks, List<BlockDeviceStat> blockDevices,
                      List<SensorReading> sensors, List<TopProcStat> topProcs,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      Map<String, long[]> rawCoreCpu, Map<String, long[]> rawNetIfaces,
                      long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePctPrecise, cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, perCoreCpuPct,
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, memBuffersMb, memCachedMb, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct, diskReadBps, diskWriteBps, hasDiskIoRate, rawDiskReadBytes, rawDiskWriteBytes,
                    netRxBytes, netTxBytes, netRxBps, netTxBps, hasNetRate, netIfaces,
                    tempCelsius, tempLabel, dockerVersion, runningContainers, totalContainers, failedServices, failedUnitNames,
                    cpuFreqMhz, tasksRunning, tasksTotal, fdOpen, fdMax, rootInodePct,
                    tcpEstab, tcpListen, tcpTimeWait, tcpCloseWait, tcpOther, hasTcpStats, loggedInUsers,
                    gpu, swapAreas, disks, blockDevices, sensors, topProcs,
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                    -1.0, -1.0, -1L, -1L, "", 0, 0,
                    Math.max(0, memTotalMb - memUsedMb), 0, 0, 0,
                    "", "", "", 0, "", "", "", "", "", 0, 0, 0,
                    rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait, 0L, 0L, 0L, 0L,
                    rawCoreCpu, rawNetIfaces, Collections.emptyMap(), sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      double[] perCoreCpuPct,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int memBuffersMb, int memCachedMb,
                      int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long diskReadBps, long diskWriteBps, boolean hasDiskIoRate,
                      long rawDiskReadBytes, long rawDiskWriteBytes,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      List<NetIfaceStat> netIfaces,
                      double tempCelsius, String tempLabel,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      int cpuFreqMhz, int tasksRunning, int tasksTotal,
                      long fdOpen, long fdMax, int rootInodePct,
                      int tcpEstab, int tcpListen, int tcpTimeWait, int tcpCloseWait, int tcpOther,
                      boolean hasTcpStats, int loggedInUsers,
                      GpuStat gpu, List<SwapAreaStat> swapAreas,
                      List<DiskMountStat> disks, List<BlockDeviceStat> blockDevices,
                      List<SensorReading> sensors, List<TopProcStat> topProcs,
                      List<TopProcStat> topMemProcs, List<DiskIoStat> diskIoDevices,
                      List<String> listeningPorts,
                      double cpuStealPct, double cpuIrqPct, long ctxSwitchesPerSec, long interruptsPerSec,
                      String cpuGovernor, int cpuMinMhz, int cpuMaxMhz,
                      int memAvailMb, int memSlabMb, int memShmemMb, int memDirtyMb,
                      String psiCpuAvg10, String psiMemAvg10, String psiIoAvg10,
                      int zombieProcs, String virtType, String serverTime,
                      String defaultGateway, String dnsServers, String firewallStatus,
                      int activeServices, int dockerImages, int dockerPaused,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      long rawCpuIrq, long rawCpuSteal, long rawCtxt, long rawIntr,
                      Map<String, long[]> rawCoreCpu, Map<String, long[]> rawNetIfaces,
                      Map<String, long[]> rawDiskIoDevices,
                      long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePctPrecise,
                    cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, perCoreCpuPct,
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, memBuffersMb, memCachedMb, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct, diskReadBps, diskWriteBps, hasDiskIoRate, rawDiskReadBytes, rawDiskWriteBytes,
                    netRxBytes, netTxBytes, netRxBps, netTxBps, hasNetRate, netIfaces,
                    tempCelsius, tempLabel, dockerVersion, runningContainers, totalContainers,
                    failedServices, failedUnitNames, cpuFreqMhz, tasksRunning, tasksTotal, fdOpen, fdMax, rootInodePct,
                    tcpEstab, tcpListen, tcpTimeWait, tcpCloseWait, tcpOther, hasTcpStats, loggedInUsers,
                    gpu, swapAreas, disks, blockDevices, sensors, topProcs,
                    topMemProcs, diskIoDevices, listeningPorts,
                    cpuStealPct, cpuIrqPct, ctxSwitchesPerSec, interruptsPerSec,
                    cpuGovernor, cpuMinMhz, cpuMaxMhz, memAvailMb, memSlabMb, memShmemMb, memDirtyMb,
                    psiCpuAvg10, psiMemAvg10, psiIoAvg10,
                    zombieProcs, virtType, serverTime, defaultGateway, dnsServers, firewallStatus,
                    activeServices, dockerImages, dockerPaused,
                    rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait, rawCpuIrq, rawCpuSteal, rawCtxt, rawIntr,
                    rawCoreCpu, rawNetIfaces, rawDiskIoDevices, TelemetryExtra.EMPTY, sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      double[] perCoreCpuPct,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int memBuffersMb, int memCachedMb,
                      int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long diskReadBps, long diskWriteBps, boolean hasDiskIoRate,
                      long rawDiskReadBytes, long rawDiskWriteBytes,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      List<NetIfaceStat> netIfaces,
                      double tempCelsius, String tempLabel,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      int cpuFreqMhz, int tasksRunning, int tasksTotal,
                      long fdOpen, long fdMax, int rootInodePct,
                      int tcpEstab, int tcpListen, int tcpTimeWait, int tcpCloseWait, int tcpOther,
                      boolean hasTcpStats, int loggedInUsers,
                      GpuStat gpu, List<SwapAreaStat> swapAreas,
                      List<DiskMountStat> disks, List<BlockDeviceStat> blockDevices,
                      List<SensorReading> sensors, List<TopProcStat> topProcs,
                      List<TopProcStat> topMemProcs, List<DiskIoStat> diskIoDevices,
                      List<String> listeningPorts,
                      double cpuStealPct, double cpuIrqPct, long ctxSwitchesPerSec, long interruptsPerSec,
                      String cpuGovernor, int cpuMinMhz, int cpuMaxMhz,
                      int memAvailMb, int memSlabMb, int memShmemMb, int memDirtyMb,
                      String psiCpuAvg10, String psiMemAvg10, String psiIoAvg10,
                      int zombieProcs, String virtType, String serverTime,
                      String defaultGateway, String dnsServers, String firewallStatus,
                      int activeServices, int dockerImages, int dockerPaused,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      long rawCpuIrq, long rawCpuSteal, long rawCtxt, long rawIntr,
                      Map<String, long[]> rawCoreCpu, Map<String, long[]> rawNetIfaces,
                      Map<String, long[]> rawDiskIoDevices, TelemetryExtra extra,
                      long sampledAtMs) {
            this.hostname = hostname == null ? "" : hostname;
            this.osName = osName == null ? "" : osName;
            this.kernel = kernel == null ? "" : kernel;
            this.arch = arch == null ? "" : arch;
            this.uptimeHuman = uptimeHuman == null ? "" : uptimeHuman;
            this.cpuCores = cpuCores;
            this.cpuUsagePct = cpuUsagePct;
            this.cpuUsagePctPrecise = cpuUsagePctPrecise;
            this.cpuUserPct = cpuUserPct;
            this.cpuSysPct = cpuSysPct;
            this.cpuIowaitPct = cpuIowaitPct;
            this.cpuBrand = cpuBrand == null ? "" : cpuBrand;
            this.perCoreCpuPct = perCoreCpuPct == null ? new double[0] : perCoreCpuPct;
            this.load1m = load1m == null ? "-" : load1m;
            this.load5m = load5m == null ? "-" : load5m;
            this.load15m = load15m == null ? "-" : load15m;
            this.memUsedMb = memUsedMb;
            this.memTotalMb = memTotalMb;
            this.memBuffersMb = Math.max(0, memBuffersMb);
            this.memCachedMb = Math.max(0, memCachedMb);
            this.swapUsedMb = swapUsedMb;
            this.swapTotalMb = swapTotalMb;
            this.diskSummary = diskSummary == null ? "" : diskSummary;
            this.diskPct = diskPct;
            this.diskReadBps = Math.max(0L, diskReadBps);
            this.diskWriteBps = Math.max(0L, diskWriteBps);
            this.hasDiskIoRate = hasDiskIoRate;
            this.rawDiskReadBytes = Math.max(0L, rawDiskReadBytes);
            this.rawDiskWriteBytes = Math.max(0L, rawDiskWriteBytes);
            this.netRxBytes = netRxBytes;
            this.netTxBytes = netTxBytes;
            this.netRxBps = netRxBps;
            this.netTxBps = netTxBps;
            this.hasNetRate = hasNetRate;
            this.netIfaces = netIfaces == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(netIfaces));
            this.tempCelsius = tempCelsius;
            this.tempLabel = tempLabel == null ? "" : tempLabel;
            this.dockerVersion = dockerVersion == null ? "" : dockerVersion;
            this.runningContainers = runningContainers;
            this.totalContainers = totalContainers;
            this.failedServices = failedServices;
            this.failedUnitNames = failedUnitNames == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(failedUnitNames));
            this.cpuFreqMhz = Math.max(0, cpuFreqMhz);
            this.tasksRunning = Math.max(0, tasksRunning);
            this.tasksTotal = Math.max(0, tasksTotal);
            this.fdOpen = Math.max(0L, fdOpen);
            this.fdMax = Math.max(0L, fdMax);
            this.rootInodePct = rootInodePct;
            this.tcpEstab = Math.max(0, tcpEstab);
            this.tcpListen = Math.max(0, tcpListen);
            this.tcpTimeWait = Math.max(0, tcpTimeWait);
            this.tcpCloseWait = Math.max(0, tcpCloseWait);
            this.tcpOther = Math.max(0, tcpOther);
            this.hasTcpStats = hasTcpStats;
            this.loggedInUsers = Math.max(0, loggedInUsers);
            this.gpu = gpu;
            this.swapAreas = swapAreas == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(swapAreas));
            this.disks = disks == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(disks));
            this.blockDevices = blockDevices == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(blockDevices));
            this.sensors = sensors == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(sensors));
            this.topProcs = topProcs == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(topProcs));
            this.topMemProcs = topMemProcs == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(topMemProcs));
            this.diskIoDevices = diskIoDevices == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(diskIoDevices));
            this.listeningPorts = listeningPorts == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(listeningPorts));
            this.cpuStealPct = cpuStealPct;
            this.cpuIrqPct = cpuIrqPct;
            this.ctxSwitchesPerSec = ctxSwitchesPerSec;
            this.interruptsPerSec = interruptsPerSec;
            this.cpuGovernor = cpuGovernor == null ? "" : cpuGovernor;
            this.cpuMinMhz = Math.max(0, cpuMinMhz);
            this.cpuMaxMhz = Math.max(0, cpuMaxMhz);
            this.memAvailMb = Math.max(0, memAvailMb);
            this.memSlabMb = Math.max(0, memSlabMb);
            this.memShmemMb = Math.max(0, memShmemMb);
            this.memDirtyMb = Math.max(0, memDirtyMb);
            this.psiCpuAvg10 = psiCpuAvg10 == null ? "" : psiCpuAvg10;
            this.psiMemAvg10 = psiMemAvg10 == null ? "" : psiMemAvg10;
            this.psiIoAvg10 = psiIoAvg10 == null ? "" : psiIoAvg10;
            this.zombieProcs = Math.max(0, zombieProcs);
            this.virtType = virtType == null ? "" : virtType;
            this.serverTime = serverTime == null ? "" : serverTime;
            this.defaultGateway = defaultGateway == null ? "" : defaultGateway;
            this.dnsServers = dnsServers == null ? "" : dnsServers;
            this.firewallStatus = firewallStatus == null ? "" : firewallStatus;
            this.activeServices = Math.max(0, activeServices);
            this.dockerImages = Math.max(0, dockerImages);
            this.dockerPaused = Math.max(0, dockerPaused);
            this.rawCpuTotal = rawCpuTotal;
            this.rawCpuIdle = rawCpuIdle;
            this.rawCpuUser = rawCpuUser;
            this.rawCpuSys = rawCpuSys;
            this.rawCpuIowait = rawCpuIowait;
            this.rawCpuIrq = rawCpuIrq;
            this.rawCpuSteal = rawCpuSteal;
            this.rawCtxt = rawCtxt;
            this.rawIntr = rawIntr;
            this.rawCoreCpu = rawCoreCpu == null ? Collections.emptyMap() : rawCoreCpu;
            this.rawNetIfaces = rawNetIfaces == null ? Collections.emptyMap() : rawNetIfaces;
            this.rawDiskIoDevices = rawDiskIoDevices == null ? Collections.emptyMap() : rawDiskIoDevices;
            this.extra = extra == null ? TelemetryExtra.EMPTY : extra;
            this.sampledAtMs = sampledAtMs;
        }

        String formatTemp() {
            if (Double.isNaN(tempCelsius) || tempCelsius <= -40.0 || tempCelsius >= 150.0) return "";
            return String.format(Locale.US, "%.0f°C", tempCelsius);
        }

        boolean hasGpu() {
            return gpu != null;
        }

        int gpuUtilPct() {
            return gpu != null ? gpu.utilPct : -1;
        }

        String formatCpuFreq() {
            if (cpuFreqMhz <= 0) return "";
            if (cpuFreqMhz >= 1000) return String.format(Locale.US, "%.2f GHz", cpuFreqMhz / 1000.0);
            return cpuFreqMhz + " MHz";
        }

        static String formatBytesTotal(long bytes) {
            long v = Math.max(0L, bytes);
            if (v < 1024L) return v + "B";
            if (v < 1024L * 1024L) return String.format(Locale.US, "%.0fK", v / 1024.0);
            if (v < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1fM", v / (1024.0 * 1024.0));
            return String.format(Locale.US, "%.2fG", v / (1024.0 * 1024.0 * 1024.0));
        }

        String formatCpuPct() {
            if (cpuUsagePctPrecise < 0.0) return "--";
            if (cpuUsagePctPrecise > 0.0 && cpuUsagePctPrecise < 10.0) {
                return String.format(Locale.US, "%.1f%%", cpuUsagePctPrecise);
            }
            return String.format(Locale.US, "%.0f%%", cpuUsagePctPrecise);
        }

        int memPct() {
            if (memTotalMb <= 0) return 0;
            return clampPct((int) Math.round(memUsedMb * 100.0 / memTotalMb));
        }

        int swapPct() {
            if (swapTotalMb <= 0) return 0;
            return clampPct((int) Math.round(swapUsedMb * 100.0 / swapTotalMb));
        }

        static String formatBytesPerSec(long bps) {
            long v = Math.max(0L, bps);
            if (v < 1024L) return v + " B/s";
            if (v < 1024L * 1024L) return String.format(Locale.US, "%.0f KB/s", v / 1024.0);
            if (v < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB/s", v / (1024.0 * 1024.0));
            return String.format(Locale.US, "%.2f GB/s", v / (1024.0 * 1024.0 * 1024.0));
        }
    }

    static final class NodeRuntime {
        final ConnState connState;
        final ErrorKind errorKind;
        final String errorMessage;
        final long tcpLatencyMs;
        final long lastAuthVerifiedMs;
        final RichTelemetry telemetry;

        NodeRuntime(ConnState connState, ErrorKind errorKind, String errorMessage,
                    long tcpLatencyMs, long lastAuthVerifiedMs, RichTelemetry telemetry) {
            this.connState = connState == null ? ConnState.DISCONNECTED : connState;
            this.errorKind = errorKind == null ? ErrorKind.NONE : errorKind;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
            this.tcpLatencyMs = tcpLatencyMs;
            this.lastAuthVerifiedMs = lastAuthVerifiedMs;
            this.telemetry = telemetry;
        }

        boolean isOnline() {
            return connState == ConnState.CONNECTED || connState == ConnState.FINISHED || connState == ConnState.LOADING;
        }
    }

    /** Instant 0ms auth prompt decision: avoids waiting ~3s on ssh -O check when no session exists. */
    static boolean shouldPromptPasswordImmediately(Arm64BuildWorkflow.BuildNode node, NodeRuntime rt, boolean hasAnyPassword) {
        if (node == null || node.isLocal()) return false;
        if (SshKeyVault.resolveAuthMode(node) != SshKeyVault.AuthMode.PASSWORD) return false;
        if (hasAnyPassword) return false;
        return rt == null || (rt.connState != ConnState.CONNECTED && rt.connState != ConnState.FINISHED);
    }

    static ErrorKind classifyError(int exitCode, String output) {
        if (exitCode == 0 && output != null && output.contains("U39_RT_OK=1")) return ErrorKind.NONE;
        String lower = output == null ? "" : output.toLowerCase(Locale.ROOT);
        if (lower.contains("permission denied") || lower.contains("publickey") || lower.contains("authentication failed")) {
            return ErrorKind.AUTH_REQUIRED;
        }
        if (lower.contains("timed out") || lower.contains("timeout")) {
            return ErrorKind.TIMEOUT;
        }
        if (lower.contains("connection refused") || lower.contains("no route")
                || lower.contains("name or service not known") || lower.contains("network is unreachable")) {
            return ErrorKind.NETWORK_ERROR;
        }
        return ErrorKind.UNKNOWN;
    }

    static String friendlyError(ErrorKind kind, String rawOutput) {
        switch (kind) {
            case AUTH_REQUIRED:
                return "需要认证：请输入密码建立会话，或前往密钥库绑定免密密钥";
            case AUTH_FAILED:
                return "密码错误或服务器拒绝密码认证，请检查用户名与密码";
            case TIMEOUT:
                return "连接超时：请确认主机在线且防火墙放行 SSH 端口";
            case NETWORK_ERROR:
                return "网络不可达或拒绝连接：请检查 IP、sshd 服务与端口";
            case NONE:
                return "";
            default: {
                String t = rawOutput == null ? "" : rawOutput.trim();
                if (t.isEmpty()) return "未知错误（无输出）";
                return t.length() > 120 ? t.substring(0, 120) : t;
            }
        }
    }

    /** Raw POSIX shell body for ServerBox-style single-shot telemetry (reused by NativeSshManager). */
    static String buildRawRichTelemetryScript() {
        return buildRawRichTelemetryScript(false);
    }

    /**
     * Raw POSIX shell body avoiding mawk scientific-notation overflow on large counters.
     * When withShortDeltaSample is true, sleeps 0.35s for an instant 2-point CPU%/Net speed delta.
     */
    static String buildRawRichTelemetryScript(boolean withShortDeltaSample) {
        StringBuilder sb = new StringBuilder();
        sb.append("echo U39_RT_OK=1; ")
                .append("echo U39_RT_HOST=$(hostname 2>/dev/null || echo unknown); ")
                .append("OSNAME=$(awk -F= '/^PRETTY_NAME=/{gsub(/^\"|\"$/,\"\",$2); print $2}' /etc/os-release 2>/dev/null | head -n 1); ")
                .append("echo U39_RT_OS=${OSNAME:-Linux}; ")
                .append("echo U39_RT_KERNEL=$(uname -r 2>/dev/null || echo unknown); ")
                .append("echo U39_RT_ARCH=$(uname -m 2>/dev/null || echo unknown); ")
                .append("echo U39_RT_UPTIME=$(awk '{print int($1)}' /proc/uptime 2>/dev/null || echo 0); ")
                .append("echo U39_RT_CORES=$(nproc 2>/dev/null || echo 1); ")
                .append("echo U39_RT_LOAD=$(awk '{print $1\" \"$2\" \"$3}' /proc/loadavg 2>/dev/null || echo '- - -'); ")
                .append("CPUB=$(awk -F: '/^(model name|Model|Hardware|Processor)[ \\t]*:/{sub(/^[ \\t]+/,\"\",$2); print $2; exit}' /proc/cpuinfo 2>/dev/null || true); ")
                .append("[ -n \"$CPUB\" ] && echo \"U39_RT_CPUBRAND=$CPUB\"; ")
                .append("awk '/^MemTotal:/{mt=$2} /^MemFree:/{mf=$2} /^MemAvailable:/{ma=$2} /^SwapTotal:/{st=$2} /^SwapFree:/{sf=$2} /^Buffers:/{bf=$2} /^Cached:/{ch=$2} /^Slab:/{sl=$2} /^Shmem:/{sh=$2} /^Dirty:/{dt=$2} ")
                .append("END{printf \"U39_RT_MEMINFO=%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\\n\", (mt==\"\"?\"0\":mt), (mf==\"\"?\"0\":mf), (ma==\"\"?\"0\":ma), (st==\"\"?\"0\":st), (sf==\"\"?\"0\":sf), (bf==\"\"?\"0\":bf), (ch==\"\"?\"0\":ch), (sl==\"\"?\"0\":sl), (sh==\"\"?\"0\":sh), (dt==\"\"?\"0\":dt)}' /proc/meminfo 2>/dev/null; ")
                .append("echo U39_RT_DISK=$(df -h / 2>/dev/null | awk 'NR==2{print $3\"|\"$2\"|\"$4\"|\"$5}' || echo '0|0|0|0%'); ")
                .append("echo U39_RT_INODE=$(df -iP / 2>/dev/null | awk 'NR==2{print $5}' || echo ''); ")
                .append("df -hPT 2>/dev/null | awk 'NR>1 && $2 !~ /^(tmpfs|devtmpfs|squashfs|overlay|proc|sysfs|cgroup|cgroup2|devpts|mqueue|hugetlbfs|debugfs|tracefs|fusectl|pstore|securityfs|configfs|efivarfs|autofs|nsfs|ramfs)$/ && $7 !~ /^\\/(snap|proc|sys|dev|run\\/user)/ {printf \"U39_RT_DF|%s|%s|%s|%s|%s|%s|%s\\n\", $1, $2, $3, $4, $5, $6, $7}' | head -n 12; ")
                .append("df -iP 2>/dev/null | awk 'NR>1 {printf \"U39_RT_DFINODE|%s|%s\\n\", $6, $5}' | head -n 20; ")
                .append("if command -v lsblk >/dev/null 2>&1; then ")
                .append("lsblk -bdPno NAME,SIZE,TYPE,TRAN,FSTYPE,MOUNTPOINT,MODEL 2>/dev/null | grep -vE 'NAME=\"(loop|ram|sr|zram)' | head -n 12 | awk '{print \"U39_RT_LSBLK|\"$0}'; ")
                .append("else bcnt=0; for b in /sys/block/*; do [ -d \"$b\" ] || continue; bn=\"${b##*/}\"; ")
                .append("case \"$bn\" in loop*|ram*|dm-*|sr*|zram*) continue;; esac; ")
                .append("bs=$(cat \"$b/size\" 2>/dev/null || echo 0); [ \"$bs\" -gt 0 ] 2>/dev/null || continue; ")
                .append("br=$(cat \"$b/queue/rotational\" 2>/dev/null || echo '-'); ")
                .append("bm=$(cat \"$b/device/model\" 2>/dev/null | tr -s ' ' | sed 's/^ *//;s/ *$//' || echo ''); ")
                .append("printf 'U39_RT_BLK|%s|%s|%s|%s\\n' \"$bn\" \"$bs\" \"$br\" \"$bm\"; ")
                .append("bcnt=$((bcnt+1)); [ \"$bcnt\" -ge 12 ] && break; done; fi; ")
                .append("CF=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq 2>/dev/null || true); ")
                .append("if [ -n \"$CF\" ]; then echo \"U39_RT_CPUFREQ_KHZ=$CF\"; ")
                .append("else CM=$(awk -F: '/^cpu MHz/{gsub(/ /,\"\",$2); print $2; exit}' /proc/cpuinfo 2>/dev/null || true); ")
                .append("[ -n \"$CM\" ] && echo \"U39_RT_CPUFREQ_MHZ=$CM\"; fi; ")
                .append("CGOV=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null || true); ")
                .append("CMIN=$(cat /sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_min_freq 2>/dev/null || true); ")
                .append("CMAX=$(cat /sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq 2>/dev/null || true); ")
                .append("echo \"U39_RT_CPUGOV=${CGOV}|${CMIN:-0}|${CMAX:-0}\"; ")
                .append("PC=$(awk '/^some/{for(i=1;i<=NF;i++)if($i~/^avg10=/){sub(/avg10=/,\"\",$i);print $i;exit}}' /proc/pressure/cpu 2>/dev/null || true); ")
                .append("PM=$(awk '/^some/{for(i=1;i<=NF;i++)if($i~/^avg10=/){sub(/avg10=/,\"\",$i);print $i;exit}}' /proc/pressure/memory 2>/dev/null || true); ")
                .append("PI=$(awk '/^some/{for(i=1;i<=NF;i++)if($i~/^avg10=/){sub(/avg10=/,\"\",$i);print $i;exit}}' /proc/pressure/io 2>/dev/null || true); ")
                .append("[ -n \"$PC$PM$PI\" ] && echo \"U39_RT_PSI=${PC}|${PM}|${PI}\"; ")
                .append("echo \"U39_RT_VIRT=$(systemd-detect-virt 2>/dev/null || echo '')\"; ")
                .append("echo \"U39_RT_TIME=$(date '+%Y-%m-%d %H:%M:%S %Z' 2>/dev/null || true)\"; ")
                .append("echo \"U39_RT_GW=$(ip route show default 2>/dev/null | awk 'NR==1{print $3\" (\"$5\")\"}' || true)\"; ")
                .append("echo \"U39_RT_DNS=$(awk '/^nameserver/{if(n<3){if(n>0)printf \",\"; printf \"%s\",$2; n++}}' /etc/resolv.conf 2>/dev/null || true)\"; ")
                .append("echo \"U39_RT_ZOMBIE=$(ps -eo stat 2>/dev/null | awk '$1 ~ /^Z/{c++} END{print c+0}' || echo 0)\"; ")
                .append("FW='未知'; if command -v ufw >/dev/null 2>&1; then FWS=$(ufw status 2>/dev/null | head -n 1 || true); [ -n \"$FWS\" ] && FW=\"ufw: ${FWS#Status: }\"; ")
                .append("elif command -v firewall-cmd >/dev/null 2>&1; then FWS=$(firewall-cmd --state 2>/dev/null || true); [ -n \"$FWS\" ] && FW=\"firewalld: $FWS\"; ")
                .append("elif command -v nft >/dev/null 2>&1; then FWC=$(nft list ruleset 2>/dev/null | wc -l | tr -d ' ' || echo 0); [ \"$FWC\" -gt 0 ] 2>/dev/null && FW=\"nftables (${FWC}行)\"; fi; ")
                .append("echo \"U39_RT_FW=$FW\"; ")
                .append("echo \"U39_RT_TASKS=$(awk '{print $4}' /proc/loadavg 2>/dev/null || echo '0/0')\"; ")
                .append("echo \"U39_RT_FDS=$(awk '{print $1\"|\"$3}' /proc/sys/fs/file-nr 2>/dev/null || echo '0|0')\"; ")
                .append("echo \"U39_RT_USERS=$(who 2>/dev/null | wc -l | tr -d ' ' || echo 0)\"; ")
                .append("cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | awk 'NF>=4 && $4 ~ /^[0-9A-Fa-f][0-9A-Fa-f]$/ {if($4==\"01\")e++; else if($4==\"0A\")l++; else if($4==\"06\")tw++; else if($4==\"08\")cw++; else if($4==\"03\")sr++; else o++} END{printf \"U39_RT_TCP=%d|%d|%d|%d|%d|%d\\n\", e+0, l+0, tw+0, cw+0, o+0, sr+0}'; ")
                .append("cat /proc/net/udp /proc/net/udp6 2>/dev/null | awk 'NF>=4 && $4 ~ /^[0-9A-Fa-f][0-9A-Fa-f]$/ {t++; if($4==\"07\")l++} END{printf \"U39_RT_UDP=%d|%d\\n\", t+0, l+0}'; ")
                .append("for d in /sys/class/net/*; do bn=\"${d##*/}\"; [ \"$bn\" = \"lo\" ] && continue; ")
                .append("sp=$(cat \"$d/speed\" 2>/dev/null || echo 0); [ \"$sp\" -gt 0 ] 2>/dev/null && printf 'U39_RT_NETSPD|%s|%s\\n' \"$bn\" \"$sp\"; ")
                .append("st=$(cat \"$d/operstate\" 2>/dev/null || echo ''); mt=$(cat \"$d/mtu\" 2>/dev/null || echo 0); mc=$(cat \"$d/address\" 2>/dev/null || echo ''); ")
                .append("printf 'U39_RT_NETMETA|%s|%s|%s|%s\\n' \"$bn\" \"$st\" \"$mt\" \"$mc\"; done; ")
                .append("ip -4 -o addr show 2>/dev/null | awk '$2!=\"lo\" {printf \"U39_RT_IFIP|%s|%s\\n\", $2, $4}' | head -n 24; ")
                .append("ip -6 -o addr show scope global 2>/dev/null | awk '$2!=\"lo\" {printf \"U39_RT_IFIP6|%s|%s\\n\", $2, $4}' | head -n 16; ")
                .append("if command -v ss >/dev/null 2>&1; then ")
                .append("ss -tlnp 2>/dev/null | awk 'NR>1 {addr=$4; n=split(addr,a,\":\"); port=a[n]; proc=\"\"; if(match($0,/\"[^\"]+\"/)) proc=substr($0,RSTART+1,RLENGTH-2); if(port ~ /^[0-9]+$/) print (proc!=\"\"?port\"/\"proc:port)}' | sort -u | head -n 12 | awk '{printf \"U39_RT_LISTEN=%s\\n\", $0}'; ")
                .append("fi; ")
                .append("awk 'NR>1 {printf \"U39_RT_SWAPDEV|%s|%s|%s|%s\\n\", $1, $2, $3, $4}' /proc/swaps 2>/dev/null | head -n 6; ")
                .append("ps -eo pid,user,%cpu,%mem,comm --sort=-%cpu 2>/dev/null | awk 'NR>1 && NR<=6 {printf \"U39_RT_PROC|%s|%s|%s|%s|%s\\n\", $1, $2, $3, $4, $5}' || ps -o pid,user,rss,comm 2>/dev/null | awk 'NR>1 && NR<=6 {printf \"U39_RT_PROC|%s|%s|0|0|%s\\n\", $1, $2, $4}'; ")
                .append("ps -eo pid,user,%cpu,%mem,comm --sort=-%mem 2>/dev/null | awk 'NR>1 && NR<=6 {printf \"U39_RT_MPROC|%s|%s|%s|%s|%s\\n\", $1, $2, $3, $4, $5}' || true; ")
                .append("if command -v nvidia-smi >/dev/null 2>&1; then ")
                .append("nvidia-smi --query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw --format=csv,noheader,nounits 2>/dev/null | head -n 1 | ")
                .append("awk -F', *' 'NF>=5 {printf \"U39_RT_GPU=%s|%s|%s|%s|%s|%s\\n\", $1, $2, $3, $4, $5, ($6==\"\"?\"0\":$6)}'; ")
                .append("else for g in /sys/class/drm/card[0-9]/device/gpu_busy_percent; do [ -r \"$g\" ] || continue; ")
                .append("u=$(cat \"$g\" 2>/dev/null || echo ''); [ -n \"$u\" ] && printf 'U39_RT_GPU=%s|%s|0|0|0|0\\n' \"$(basename \"$(dirname \"$(dirname \"$g\")\")\")\" \"$u\" && break; done; fi; ")
                .append("scnt=0; TMPL=\"\"; TMPV=\"\"; ")
                .append("for h in /sys/class/hwmon/hwmon*/temp*_input; do [ -r \"$h\" ] || continue; ")
                .append("v=$(cat \"$h\" 2>/dev/null || echo ''); [ -n \"$v\" ] || continue; ")
                .append("cn=$(cat \"$(dirname \"$h\")/name\" 2>/dev/null || echo ''); ")
                .append("lb=$(cat \"${h%_input}_label\" 2>/dev/null || echo \"$cn\"); [ -z \"$lb\" ] && lb='hwmon'; ")
                .append("[ -z \"$TMPV\" ] && TMPL=\"$lb\" && TMPV=\"$v\"; ")
                .append("printf 'U39_RT_SENS|%s|%s|%s\\n' \"$lb\" \"$v\" \"$cn\"; ")
                .append("scnt=$((scnt+1)); [ \"$scnt\" -ge 12 ] && break; done; ")
                .append("if [ \"$scnt\" -eq 0 ]; then for z in /sys/class/thermal/thermal_zone*; do [ -r \"$z/temp\" ] || continue; ")
                .append("v=$(cat \"$z/temp\" 2>/dev/null || echo ''); [ -n \"$v\" ] || continue; ")
                .append("lb=$(cat \"$z/type\" 2>/dev/null || basename \"$z\"); ")
                .append("[ -z \"$TMPV\" ] && TMPL=\"$lb\" && TMPV=\"$v\"; ")
                .append("printf 'U39_RT_SENS|%s|%s|thermal\\n' \"$lb\" \"$v\"; ")
                .append("scnt=$((scnt+1)); [ \"$scnt\" -ge 12 ] && break; done; fi; ")
                .append("[ -n \"$TMPV\" ] && echo \"U39_RT_TEMP=${TMPL}|${TMPV}\"; ")
                .append("echo \"U39_RT_T0=$(awk '{print $1}' /proc/uptime 2>/dev/null || echo 0)\"; ")
                .append("CPU0=$(grep -m1 '^cpu ' /proc/stat 2>/dev/null || true); [ -n \"$CPU0\" ] && echo \"U39_RT_CPU0=$CPU0\"; ")
                .append("awk '/^ctxt /{c=$2} /^intr /{i=$2} END{printf \"U39_RT_STATX0=%s|%s\\n\", c+0, i+0}' /proc/stat 2>/dev/null; ")
                .append("awk '/^cpu[0-9]+ /{print \"U39_RT_CORE0|\" $0}' /proc/stat 2>/dev/null | head -n 32; ")
                .append("awk 'NR>2 {gsub(/:/,\" \",$0); if($1!=\"lo\" && $1!=\"\") printf \"U39_RT_NETIF0|%s|%s|%s|%s|%s|%s|%s\\n\", $1, $2, $10, $4, $5, $12, $13}' /proc/net/dev 2>/dev/null; ")
                .append("awk '$3 ~ /^(sd[a-z]+|vd[a-z]+|xvd[a-z]+|nvme[0-9]+n[0-9]+|mmcblk[0-9]+|hd[a-z]+)$/ {printf \"U39_RT_DISKIO0|%s|%s|%s|%s\\n\", $3, $6, $10, $13}' /proc/diskstats 2>/dev/null; ");
        if (withShortDeltaSample) {
            sb.append("sleep 0.35; ")
                    .append("echo \"U39_RT_T1=$(awk '{print $1}' /proc/uptime 2>/dev/null || echo 0)\"; ")
                    .append("CPU1=$(grep -m1 '^cpu ' /proc/stat 2>/dev/null || true); [ -n \"$CPU1\" ] && echo \"U39_RT_CPU1=$CPU1\"; ")
                    .append("awk '/^ctxt /{c=$2} /^intr /{i=$2} END{printf \"U39_RT_STATX1=%s|%s\\n\", c+0, i+0}' /proc/stat 2>/dev/null; ")
                    .append("awk '/^cpu[0-9]+ /{print \"U39_RT_CORE1|\" $0}' /proc/stat 2>/dev/null | head -n 32; ")
                    .append("awk 'NR>2 {gsub(/:/,\" \",$0); if($1!=\"lo\" && $1!=\"\") printf \"U39_RT_NETIF1|%s|%s|%s|%s|%s|%s|%s\\n\", $1, $2, $10, $4, $5, $12, $13}' /proc/net/dev 2>/dev/null; ")
                    .append("awk '$3 ~ /^(sd[a-z]+|vd[a-z]+|xvd[a-z]+|nvme[0-9]+n[0-9]+|mmcblk[0-9]+|hd[a-z]+)$/ {printf \"U39_RT_DISKIO1|%s|%s|%s|%s\\n\", $3, $6, $10, $13}' /proc/diskstats 2>/dev/null; ");
        }
        sb.append("echo U39_RT_DOCKER=$(docker --version 2>/dev/null | awk '{print $3}' | tr -d ',' || echo MISSING); ")
                .append("rc=$(docker ps -q 2>/dev/null | wc -l | tr -d ' ' || echo 0); ")
                .append("tc=$(docker ps -aq 2>/dev/null | wc -l | tr -d ' ' || echo 0); ")
                .append("pc=$(docker ps -q --filter status=paused 2>/dev/null | wc -l | tr -d ' ' || echo 0); ")
                .append("ic=$(docker images -q 2>/dev/null | wc -l | tr -d ' ' || echo 0); ")
                .append("echo U39_RT_CONTS=${rc}/${tc}; ")
                .append("echo U39_RT_DPAUSED=${pc:-0}; ")
                .append("echo U39_RT_DIMG=${ic:-0}; ")
                .append("docker ps -a --format 'U39_RT_CONT|{{.Names}}|{{.State}}|{{.Status}}|{{.Image}}|{{.Ports}}' 2>/dev/null | head -n 10 || true; ")
                .append("who 2>/dev/null | head -n 6 | awk '{printf \"U39_RT_WHO|%s\\n\", $0}' || true; ")
                .append("(last -n 3 -w 2>/dev/null || last -n 3 2>/dev/null || true) | grep -vE '^(wtmp|reboot|$)' | head -n 3 | awk '{printf \"U39_RT_LAST|%s\\n\", $0}' || true; ")
                .append("SEC=''; if command -v getenforce >/dev/null 2>&1; then SEC=\"SELinux: $(getenforce 2>/dev/null)\"; ")
                .append("elif [ -r /sys/module/apparmor/parameters/enabled ] && [ \"$(cat /sys/module/apparmor/parameters/enabled 2>/dev/null)\" = \"Y\" ]; then SEC='AppArmor: enabled'; fi; ")
                .append("[ -n \"$SEC\" ] && echo \"U39_RT_SEC=$SEC\"; ")
                .append("awk '/^oom_kill /{o=$2} /^pswpin /{si=$2} /^pswpout /{so=$2} END{printf \"U39_RT_VMSTAT=%s|%s|%s\\n\", (o==\"\"?\"-1\":o), (si==\"\"?\"0\":si), (so==\"\"?\"0\":so)}' /proc/vmstat 2>/dev/null || true; ")
                .append("[ -f /var/run/reboot-required ] && echo 'U39_RT_REBOOT=1'; ")
                .append("CT_CUR=$(cat /proc/sys/net/netfilter/nf_conntrack_count 2>/dev/null || echo -1); ")
                .append("CT_MAX=$(cat /proc/sys/net/netfilter/nf_conntrack_max 2>/dev/null || echo 0); ")
                .append("[ \"$CT_CUR\" -ge 0 ] 2>/dev/null && echo \"U39_RT_CONNTRACK=${CT_CUR}|${CT_MAX}\"; ")
                .append("PMAX=$(cat /proc/sys/kernel/pid_max 2>/dev/null || echo 0); ")
                .append("SMAX=$(cat /proc/sys/net/core/somaxconn 2>/dev/null || echo 0); ")
                .append("echo \"U39_RT_KLIM=${PMAX}|${SMAX}\"; ")
                .append("if command -v timedatectl >/dev/null 2>&1; then NTP=$(timedatectl show -p NTPSynchronized --value 2>/dev/null || true); [ -n \"$NTP\" ] && echo \"U39_RT_NTP=$NTP\"; fi; ")
                .append("awk '$3 ~ /^(ext2|ext3|ext4|xfs|btrfs|f2fs|zfs)$/ && $4 ~ /(^|,)ro(,|$)/ {printf \"U39_RT_ROMNT=%s\\n\", $2}' /proc/mounts 2>/dev/null | head -n 6 || true; ")
                .append("ETCMD=''; if command -v easytier-cli >/dev/null 2>&1; then ETCMD='easytier-cli'; ")
                .append("elif docker ps --format '{{.Names}}' 2>/dev/null | grep -qx easytier; then ETCMD='docker exec easytier easytier-cli'; fi; ")
                .append("if [ -n \"$ETCMD\" ]; then ")
                .append("timeout 2 $ETCMD peer 2>/dev/null | awk -F'|' 'NF>=10 {gsub(/^ +| +$/,\"\",$2); if($2!=\"\" && $2!=\"ipv4\" && $2 !~ /^-+$/){for(i=2;i<=10;i++) gsub(/^ +| +$/,\"\",$i); printf \"U39_RT_ETPEER|%s|%s|%s|%s|%s|%s|%s\\n\", $2, $3, $4, $5, $6, $9, $10}}' | head -n 12 || true; ")
                .append("ETCIDR=$(timeout 2 $ETCMD node 2>/dev/null | awk -F'|' '/Proxy CIDRs/{gsub(/^ +| +$/,\"\",$3); print $3; exit}' || true); ")
                .append("[ -n \"$ETCIDR\" ] && echo \"U39_RT_ETCIDRS=$ETCIDR\"; fi; ")
                .append("if command -v systemctl >/dev/null 2>&1; then ")
                .append("TMR=$(LC_ALL=C systemctl list-timers --no-legend --no-pager 2>/dev/null | awk 'NF>0{c++} END{print c+0}'); ")
                .append("echo \"U39_RT_TIMERS=${TMR:-0}\"; ")
                .append("ASVC=$(LC_ALL=C systemctl list-units --type=service --state=running --no-legend --no-pager 2>/dev/null | wc -l | tr -d ' ' || echo 0); ")
                .append("echo \"U39_RT_ACTIVE_SVC=${ASVC:-0}\"; ")
                .append("FSVCS=$(LC_ALL=C systemctl --failed --plain --no-legend --no-pager 2>/dev/null | awk 'NF>0 {print $1}' || true); ")
                .append("FCNT=$(printf '%s\\n' \"$FSVCS\" | awk 'NF>0{c++} END{printf \"%d\", c+0}'); ")
                .append("FLIST=$(printf '%s\\n' \"$FSVCS\" | awk 'NF>0 && n<10 {if(n>0) printf \",\"; printf \"%s\", $1; n++}'); ")
                .append("echo \"U39_RT_FAILED_SVC=${FCNT:-0}\"; ")
                .append("[ -n \"$FLIST\" ] && echo \"U39_RT_FAILED_UNITS=$FLIST\"; ")
                .append("else echo \"U39_RT_ACTIVE_SVC=0\"; echo \"U39_RT_FAILED_SVC=0\"; fi");
        return sb.toString();
    }

    /** ServerBox-style single-shot telemetry command over multiplexed SSH. */
    static String buildRichTelemetryCommand(Arm64BuildWorkflow.BuildNode node) {
        return ClusterContext.wrapExec(node, buildRawRichTelemetryScript());
    }

    static RichTelemetry parseRichTelemetry(String output, RichTelemetry prev, long nowMs) {
        if (output == null || !output.contains("U39_RT_OK=1")) return null;
        String host = "", osName = "Linux", kernel = "", arch = "", diskSummary = "", cpuBrand = "", tempLabel = "";
        String load1 = "-", load5 = "-", load15 = "-", dockerVer = "MISSING";
        long uptimeSec = 0, rawCpuTotal = 0, rawCpuIdle = 0, rawCpuUser = 0, rawCpuSys = 0, rawCpuIowait = 0;
        long rawCpuIrq = 0, rawCpuSteal = 0, rawCtxt = 0, rawIntr = 0;
        long statxCtxt0 = -1L, statxIntr0 = -1L, statxCtxt1 = -1L, statxIntr1 = -1L;
        long netRx = 0, netTx = 0;
        double tempCelsius = Double.NaN;
        boolean hasLegacyNet = false, hasMemInfo = false;
        int cores = 1, memUsed = 0, memTotal = 0, memAvail = 0, memBuffers = 0, memCached = 0;
        int memSlab = 0, memShmem = 0, memDirty = 0;
        int swapUsed = 0, swapTotal = 0, diskPct = 0;
        int runConts = 0, totConts = 0, dockerPaused = 0, dockerImages = 0, activeSvc = 0, failedSvc = 0;
        int cpuFreqMhz = 0, cpuMinMhz = 0, cpuMaxMhz = 0, tasksRunning = 0, tasksTotal = 0, rootInodePct = -1;
        String cpuGovernor = "", psiCpu = "", psiMem = "", psiIo = "";
        String virtType = "", serverTime = "", defaultGw = "", dnsServers = "", fwStatus = "";
        int zombieProcs = 0;
        long fdOpen = 0L, fdMax = 0L;
        int tcpEstab = 0, tcpListen = 0, tcpTimeWait = 0, tcpCloseWait = 0, tcpOther = 0, tcpSynRecv = 0;
        int udpSockets = 0, udpListen = 0;
        boolean hasUdpStats = false;
        long conntrackCount = -1L, conntrackMax = 0L, oomKills = -1L, swapInPages = 0L, swapOutPages = 0L;
        int pidMax = 0, somaxconn = 0, activeTimers = 0;
        boolean rebootRequired = false;
        String securityModule = "", ntpSync = "";
        List<ContainerBrief> containers = new ArrayList<>();
        List<String> activeSessions = new ArrayList<>();
        List<String> recentLogins = new ArrayList<>();
        List<String> readOnlyMounts = new ArrayList<>();
        List<EasyTierPeer> easyTierPeers = new ArrayList<>();
        String easyTierProxyCidrs = "";
        int loggedInUsers = 0;
        boolean hasTcpStats = false;
        GpuStat gpu = null;
        List<SwapAreaStat> swapAreas = new ArrayList<>();
        List<String[]> rawDiskRows = new ArrayList<>();
        Map<String, Integer> dfInodes = new LinkedHashMap<>();
        List<BlockDeviceStat> lsblkDevices = new ArrayList<>();
        List<BlockDeviceStat> sysBlockDevices = new ArrayList<>();
        List<SensorReading> sensors = new ArrayList<>();
        Set<String> sensorSeen = new LinkedHashSet<>();
        List<TopProcStat> topProcs = new ArrayList<>();
        List<TopProcStat> topMemProcs = new ArrayList<>();
        List<String> listeningPorts = new ArrayList<>();
        Set<String> listenSeen = new LinkedHashSet<>();
        Map<String, Integer> linkSpeeds = new LinkedHashMap<>();
        Map<String, String> ifaceIps = new LinkedHashMap<>();
        Map<String, String> ifaceIps6 = new LinkedHashMap<>();
        Map<String, String[]> ifaceMeta = new LinkedHashMap<>();
        long[] cpu0 = null, cpu1 = null;
        double t0 = -1.0, t1 = -1.0;
        Map<String, long[]> core0 = new LinkedHashMap<>();
        Map<String, long[]> core1 = new LinkedHashMap<>();
        Map<String, long[]> net0 = new LinkedHashMap<>();
        Map<String, long[]> net1 = new LinkedHashMap<>();
        Map<String, long[]> diskMap0 = new LinkedHashMap<>();
        Map<String, long[]> diskMap1 = new LinkedHashMap<>();
        long[] diskIo0 = null, diskIo1 = null;
        Set<String> failedUnitsSet = new LinkedHashSet<>();

        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String ln = raw.trim();
            if (ln.startsWith("U39_RT_HOST=")) host = ln.substring("U39_RT_HOST=".length()).trim();
            else if (ln.startsWith("U39_RT_OS=")) osName = ln.substring("U39_RT_OS=".length()).trim();
            else if (ln.startsWith("U39_RT_KERNEL=")) kernel = ln.substring("U39_RT_KERNEL=".length()).trim();
            else if (ln.startsWith("U39_RT_ARCH=")) arch = ln.substring("U39_RT_ARCH=".length()).trim();
            else if (ln.startsWith("U39_RT_CPUBRAND=")) cpuBrand = ln.substring("U39_RT_CPUBRAND=".length()).trim();
            else if (ln.startsWith("U39_RT_UPTIME=")) uptimeSec = parseLongSafe(ln.substring("U39_RT_UPTIME=".length()).trim());
            else if (ln.startsWith("U39_RT_T0=")) t0 = parseDoubleSafe(ln.substring("U39_RT_T0=".length()).trim());
            else if (ln.startsWith("U39_RT_T1=")) t1 = parseDoubleSafe(ln.substring("U39_RT_T1=".length()).trim());
            else if (ln.startsWith("U39_RT_CORES=")) cores = Math.max(1, parseIntSafe(ln.substring("U39_RT_CORES=".length()).trim()));
            else if (ln.startsWith("U39_RT_TEMP=")) {
                String[] tp = ln.substring("U39_RT_TEMP=".length()).trim().split("\\|", 2);
                if (tp.length >= 2) {
                    double v = parseDoubleSafe(tp[1]);
                    if (v > 200.0) v = v / 1000.0;
                    if (v > -40.0 && v < 150.0) {
                        tempLabel = tp[0].trim();
                        tempCelsius = v;
                    }
                }
            } else if (ln.startsWith("U39_RT_LOAD=")) {
                String[] lp = ln.substring("U39_RT_LOAD=".length()).trim().split("[ \\t]+");
                if (lp.length >= 1) load1 = lp[0];
                if (lp.length >= 2) load5 = lp[1];
                if (lp.length >= 3) load15 = lp[2];
            } else if (ln.startsWith("U39_RT_CPU0=")) {
                cpu0 = parseProcStatLine(ln.substring("U39_RT_CPU0=".length()).trim());
            } else if (ln.startsWith("U39_RT_CPU1=")) {
                cpu1 = parseProcStatLine(ln.substring("U39_RT_CPU1=".length()).trim());
            } else if (ln.startsWith("U39_RT_CORE0|")) {
                parseCoreStatLine(ln.substring("U39_RT_CORE0|".length()).trim(), core0);
            } else if (ln.startsWith("U39_RT_CORE1|")) {
                parseCoreStatLine(ln.substring("U39_RT_CORE1|".length()).trim(), core1);
            } else if (ln.startsWith("U39_RT_STATX0=")) {
                String[] sx = ln.substring("U39_RT_STATX0=".length()).trim().split("\\|");
                if (sx.length >= 2) { statxCtxt0 = parseLongSafe(sx[0]); statxIntr0 = parseLongSafe(sx[1]); }
            } else if (ln.startsWith("U39_RT_STATX1=")) {
                String[] sx = ln.substring("U39_RT_STATX1=".length()).trim().split("\\|");
                if (sx.length >= 2) { statxCtxt1 = parseLongSafe(sx[0]); statxIntr1 = parseLongSafe(sx[1]); }
            } else if (ln.startsWith("U39_RT_DISKIO0|")) {
                diskIo0 = accumulateDiskIo(ln, diskIo0, diskMap0);
            } else if (ln.startsWith("U39_RT_DISKIO1|")) {
                diskIo1 = accumulateDiskIo(ln, diskIo1, diskMap1);
            } else if (ln.startsWith("U39_RT_CPUSTAT=")) {
                String[] cp = ln.substring("U39_RT_CPUSTAT=".length()).trim().split("[ \\t]+");
                if (cp.length >= 2) {
                    rawCpuTotal = parseLongSafe(cp[0]);
                    rawCpuIdle = parseLongSafe(cp[1]);
                }
            } else if (ln.startsWith("U39_RT_MEMINFO=")) {
                String[] mp = ln.substring("U39_RT_MEMINFO=".length()).trim().split("\\|");
                if (mp.length >= 5) {
                    long mtKb = parseLongSafe(mp[0]);
                    long mfKb = parseLongSafe(mp[1]);
                    long maKb = parseLongSafe(mp[2]);
                    long stKb = parseLongSafe(mp[3]);
                    long sfKb = parseLongSafe(mp[4]);
                    long bfKb = mp.length >= 6 ? parseLongSafe(mp[5]) : 0L;
                    long chKb = mp.length >= 7 ? parseLongSafe(mp[6]) : 0L;
                    long slKb = mp.length >= 8 ? parseLongSafe(mp[7]) : 0L;
                    long shKb = mp.length >= 9 ? parseLongSafe(mp[8]) : 0L;
                    long dtKb = mp.length >= 10 ? parseLongSafe(mp[9]) : 0L;
                    if (mtKb > 0L) {
                        hasMemInfo = true;
                        long availKb = maKb > 0L ? maKb : mfKb;
                        memTotal = (int) Math.round(mtKb / 1024.0);
                        memAvail = (int) Math.round(Math.max(0L, availKb) / 1024.0);
                        memUsed = (int) Math.round(Math.max(0L, mtKb - availKb) / 1024.0);
                        memBuffers = (int) Math.round(Math.max(0L, bfKb) / 1024.0);
                        memCached = (int) Math.round(Math.max(0L, chKb) / 1024.0);
                        memSlab = (int) Math.round(Math.max(0L, slKb) / 1024.0);
                        memShmem = (int) Math.round(Math.max(0L, shKb) / 1024.0);
                        memDirty = (int) Math.round(Math.max(0L, dtKb) / 1024.0);
                        swapTotal = (int) Math.round(stKb / 1024.0);
                        swapUsed = (int) Math.round(Math.max(0L, stKb - sfKb) / 1024.0);
                    }
                }
            } else if (ln.startsWith("U39_RT_MEM=") && !hasMemInfo) {
                String[] mp = ln.substring("U39_RT_MEM=".length()).trim().split("/");
                if (mp.length >= 2) { memUsed = parseIntSafe(mp[0]); memTotal = parseIntSafe(mp[1]); }
            } else if (ln.startsWith("U39_RT_SWAP=") && !hasMemInfo) {
                String[] sp = ln.substring("U39_RT_SWAP=".length()).trim().split("/");
                if (sp.length >= 2) { swapUsed = parseIntSafe(sp[0]); swapTotal = parseIntSafe(sp[1]); }
            } else if (ln.startsWith("U39_RT_DISK=")) {
                String[] dp = ln.substring("U39_RT_DISK=".length()).trim().split("\\|");
                if (dp.length >= 4) {
                    diskSummary = dp[0] + "/" + dp[1] + " (余 " + dp[2] + ")";
                    diskPct = clampPct(parseIntSafe(dp[3].replace("%", "").trim()));
                }
            } else if (ln.startsWith("U39_RT_NETIF0|")) {
                parseNetIfLine(ln, net0);
            } else if (ln.startsWith("U39_RT_NETIF1|")) {
                parseNetIfLine(ln, net1);
            } else if (ln.startsWith("U39_RT_NET=")) {
                String[] np = ln.substring("U39_RT_NET=".length()).trim().split("[ \\t]+");
                if (np.length >= 2) {
                    netRx = parseLongSafe(np[0]);
                    netTx = parseLongSafe(np[1]);
                    hasLegacyNet = true;
                }
            } else if (ln.startsWith("U39_RT_DOCKER=")) dockerVer = ln.substring("U39_RT_DOCKER=".length()).trim();
            else if (ln.startsWith("U39_RT_DPAUSED=")) dockerPaused = parseIntSafe(ln.substring("U39_RT_DPAUSED=".length()).trim());
            else if (ln.startsWith("U39_RT_DIMG=")) dockerImages = parseIntSafe(ln.substring("U39_RT_DIMG=".length()).trim());
            else if (ln.startsWith("U39_RT_ACTIVE_SVC=")) activeSvc = parseIntSafe(ln.substring("U39_RT_ACTIVE_SVC=".length()).trim());
            else if (ln.startsWith("U39_RT_CONTS=")) {
                String[] cp = ln.substring("U39_RT_CONTS=".length()).trim().split("/");
                if (cp.length >= 2) { runConts = parseIntSafe(cp[0]); totConts = parseIntSafe(cp[1]); }
            } else if (ln.startsWith("U39_RT_FAILED_SVC=")) {
                failedSvc = parseIntSafe(ln.substring("U39_RT_FAILED_SVC=".length()).trim());
            } else if (ln.startsWith("U39_RT_FAILED_UNITS=")) {
                String rawUnits = ln.substring("U39_RT_FAILED_UNITS=".length()).trim();
                if (!rawUnits.isEmpty()) {
                    for (String u : rawUnits.split(",")) {
                        String tu = u.trim();
                        if (!tu.isEmpty()) failedUnitsSet.add(tu);
                    }
                }
            } else if (ln.startsWith("U39_RT_CPUFREQ_KHZ=")) {
                long khz = parseLongSafe(ln.substring("U39_RT_CPUFREQ_KHZ=".length()).trim());
                if (khz > 0L) cpuFreqMhz = (int) Math.round(khz / 1000.0);
            } else if (ln.startsWith("U39_RT_CPUFREQ_MHZ=")) {
                double mhz = parseDoubleSafe(ln.substring("U39_RT_CPUFREQ_MHZ=".length()).trim());
                if (mhz > 0.0) cpuFreqMhz = (int) Math.round(mhz);
            } else if (ln.startsWith("U39_RT_TASKS=")) {
                String[] tp = ln.substring("U39_RT_TASKS=".length()).trim().split("/");
                if (tp.length >= 2) {
                    tasksRunning = parseIntSafe(tp[0]);
                    tasksTotal = parseIntSafe(tp[1]);
                }
            } else if (ln.startsWith("U39_RT_FDS=")) {
                String[] fp = ln.substring("U39_RT_FDS=".length()).trim().split("\\|");
                if (fp.length >= 2) {
                    fdOpen = parseLongSafe(fp[0]);
                    fdMax = parseLongSafe(fp[1]);
                }
            } else if (ln.startsWith("U39_RT_INODE=")) {
                String iv = ln.substring("U39_RT_INODE=".length()).replace("%", "").trim();
                if (!iv.isEmpty() && iv.matches("[0-9]+")) rootInodePct = clampPct(parseIntSafe(iv));
            } else if (ln.startsWith("U39_RT_DF|")) {
                String[] dfp = ln.split("\\|", 8);
                if (dfp.length >= 8) rawDiskRows.add(dfp);
            } else if (ln.startsWith("U39_RT_DFINODE|")) {
                String[] ip = ln.split("\\|", 3);
                if (ip.length >= 3) {
                    String iv = ip[2].replace("%", "").trim();
                    if (!iv.isEmpty() && iv.matches("[0-9]+")) dfInodes.put(ip[1].trim(), clampPct(parseIntSafe(iv)));
                }
            } else if (ln.startsWith("U39_RT_LSBLK|")) {
                BlockDeviceStat bd = parseLsblkLine(ln.substring("U39_RT_LSBLK|".length()).trim());
                if (bd != null) lsblkDevices.add(bd);
            } else if (ln.startsWith("U39_RT_BLK|")) {
                String[] bp = ln.split("\\|", 5);
                if (bp.length >= 4) {
                    String bName = bp[1].trim();
                    long sectors = parseLongSafe(bp[2]);
                    String rot = bp[3].trim();
                    String model = bp.length >= 5 ? bp[4].trim() : "";
                    String kind = classifyBlockDevice(bName, rot);
                    sysBlockDevices.add(new BlockDeviceStat(bName, RichTelemetry.formatBytesTotal(sectors * 512L), kind, model));
                }
            } else if (ln.startsWith("U39_RT_CPUGOV=")) {
                String[] gp = ln.substring("U39_RT_CPUGOV=".length()).trim().split("\\|", 3);
                if (gp.length >= 1) cpuGovernor = gp[0].trim();
                if (gp.length >= 2) { long mn = parseLongSafe(gp[1]); if (mn > 0) cpuMinMhz = (int) Math.round(mn / 1000.0); }
                if (gp.length >= 3) { long mx = parseLongSafe(gp[2]); if (mx > 0) cpuMaxMhz = (int) Math.round(mx / 1000.0); }
            } else if (ln.startsWith("U39_RT_PSI=")) {
                String[] pp = ln.substring("U39_RT_PSI=".length()).trim().split("\\|", 3);
                if (pp.length >= 1) psiCpu = pp[0].trim();
                if (pp.length >= 2) psiMem = pp[1].trim();
                if (pp.length >= 3) psiIo = pp[2].trim();
            } else if (ln.startsWith("U39_RT_VIRT=")) {
                virtType = ln.substring("U39_RT_VIRT=".length()).trim();
                if ("none".equalsIgnoreCase(virtType)) virtType = "物理机/裸金属";
            } else if (ln.startsWith("U39_RT_TIME=")) {
                serverTime = ln.substring("U39_RT_TIME=".length()).trim();
            } else if (ln.startsWith("U39_RT_GW=")) {
                defaultGw = ln.substring("U39_RT_GW=".length()).trim();
            } else if (ln.startsWith("U39_RT_DNS=")) {
                dnsServers = ln.substring("U39_RT_DNS=".length()).trim();
            } else if (ln.startsWith("U39_RT_ZOMBIE=")) {
                zombieProcs = Math.max(0, parseIntSafe(ln.substring("U39_RT_ZOMBIE=".length()).trim()));
            } else if (ln.startsWith("U39_RT_FW=")) {
                fwStatus = ln.substring("U39_RT_FW=".length()).trim();
            } else if (ln.startsWith("U39_RT_LISTEN=")) {
                String lp = ln.substring("U39_RT_LISTEN=".length()).trim();
                if (!lp.isEmpty() && listenSeen.add(lp)) listeningPorts.add(lp);
            } else if (ln.startsWith("U39_RT_IFIP6|")) {
                String[] ip = ln.split("\\|", 3);
                if (ip.length >= 3) {
                    String iface = ip[1].trim();
                    String addr = ip[2].trim();
                    if (!iface.isEmpty() && !addr.isEmpty() && !ifaceIps6.containsKey(iface)) {
                        ifaceIps6.put(iface, addr);
                    }
                }
            } else if (ln.startsWith("U39_RT_NETMETA|")) {
                String[] mp = ln.split("\\|", 5);
                if (mp.length >= 5) {
                    ifaceMeta.put(mp[1].trim(), new String[]{mp[2].trim(), mp[3].trim(), mp[4].trim()});
                }
            } else if (ln.startsWith("U39_RT_MPROC|")) {
                String[] pp = ln.split("\\|", 6);
                if (pp.length >= 6) {
                    topMemProcs.add(new TopProcStat(
                            parseIntSafe(pp[1]), pp[2].trim(),
                            Math.max(0.0, parseDoubleSafe(pp[3])),
                            Math.max(0.0, parseDoubleSafe(pp[4])),
                            pp[5].trim()));
                }
            } else if (ln.startsWith("U39_RT_SENS|")) {
                String[] sp = ln.split("\\|", 4);
                if (sp.length >= 3) {
                    String sLbl = sp[1].trim();
                    double v = parseDoubleSafe(sp[2]);
                    String sChip = sp.length >= 4 ? sp[3].trim() : "";
                    if (v > 200.0) v = v / 1000.0;
                    if (!sLbl.isEmpty() && v > -40.0 && v < 150.0) {
                        String dedupKey = sChip.toLowerCase(Locale.ROOT) + "|"
                                + sLbl.toLowerCase(Locale.ROOT) + "@" + Math.round(v * 10);
                        if (sensorSeen.add(dedupKey)) {
                            sensors.add(new SensorReading(sLbl, v, sChip));
                        }
                    }
                }
            } else if (ln.startsWith("U39_RT_USERS=")) {
                loggedInUsers = Math.max(0, parseIntSafe(ln.substring("U39_RT_USERS=".length()).trim()));
            } else if (ln.startsWith("U39_RT_TCP=")) {
                String[] tp = ln.substring("U39_RT_TCP=".length()).trim().split("\\|");
                if (tp.length >= 6) {
                    tcpEstab = parseIntSafe(tp[0]);
                    tcpListen = parseIntSafe(tp[1]);
                    tcpTimeWait = parseIntSafe(tp[2]);
                    tcpCloseWait = parseIntSafe(tp[3]);
                    tcpOther = parseIntSafe(tp[4]);
                    tcpSynRecv = parseIntSafe(tp[5]);
                    hasTcpStats = true;
                } else if (tp.length >= 5) {
                    tcpEstab = parseIntSafe(tp[0]);
                    tcpListen = parseIntSafe(tp[1]);
                    tcpTimeWait = parseIntSafe(tp[2]);
                    tcpCloseWait = parseIntSafe(tp[3]);
                    tcpOther = parseIntSafe(tp[4]);
                    hasTcpStats = true;
                } else if (tp.length >= 4) {
                    tcpEstab = parseIntSafe(tp[0]);
                    tcpListen = parseIntSafe(tp[1]);
                    tcpTimeWait = parseIntSafe(tp[2]);
                    tcpCloseWait = 0;
                    tcpOther = parseIntSafe(tp[3]);
                    hasTcpStats = true;
                }
            } else if (ln.startsWith("U39_RT_UDP=")) {
                String[] up = ln.substring("U39_RT_UDP=".length()).trim().split("\\|");
                if (up.length >= 2) {
                    udpSockets = parseIntSafe(up[0]);
                    udpListen = parseIntSafe(up[1]);
                    hasUdpStats = true;
                }
            } else if (ln.startsWith("U39_RT_CONT|")) {
                String[] cp = ln.split("\\|", 6);
                if (cp.length >= 5) {
                    containers.add(new ContainerBrief(cp[1].trim(), cp[2].trim(), cp[3].trim(),
                            cp[4].trim(), cp.length >= 6 ? cp[5].trim() : ""));
                }
            } else if (ln.startsWith("U39_RT_WHO|")) {
                String w = ln.substring("U39_RT_WHO|".length()).trim();
                if (!w.isEmpty()) activeSessions.add(w);
            } else if (ln.startsWith("U39_RT_LAST|")) {
                String l = ln.substring("U39_RT_LAST|".length()).trim();
                if (!l.isEmpty()) recentLogins.add(l);
            } else if (ln.startsWith("U39_RT_SEC=")) {
                securityModule = ln.substring("U39_RT_SEC=".length()).trim();
            } else if (ln.startsWith("U39_RT_VMSTAT=")) {
                String[] vp = ln.substring("U39_RT_VMSTAT=".length()).trim().split("\\|");
                if (vp.length >= 3) {
                    oomKills = parseLongSafe(vp[0]);
                    swapInPages = Math.max(0L, parseLongSafe(vp[1]));
                    swapOutPages = Math.max(0L, parseLongSafe(vp[2]));
                }
            } else if (ln.startsWith("U39_RT_REBOOT=")) {
                rebootRequired = "1".equals(ln.substring("U39_RT_REBOOT=".length()).trim());
            } else if (ln.startsWith("U39_RT_CONNTRACK=")) {
                String[] ctp = ln.substring("U39_RT_CONNTRACK=".length()).trim().split("\\|");
                if (ctp.length >= 2) {
                    conntrackCount = parseLongSafe(ctp[0]);
                    conntrackMax = Math.max(0L, parseLongSafe(ctp[1]));
                }
            } else if (ln.startsWith("U39_RT_KLIM=")) {
                String[] kp = ln.substring("U39_RT_KLIM=".length()).trim().split("\\|");
                if (kp.length >= 2) {
                    pidMax = Math.max(0, parseIntSafe(kp[0]));
                    somaxconn = Math.max(0, parseIntSafe(kp[1]));
                }
            } else if (ln.startsWith("U39_RT_NTP=")) {
                ntpSync = ln.substring("U39_RT_NTP=".length()).trim();
            } else if (ln.startsWith("U39_RT_TIMERS=")) {
                activeTimers = Math.max(0, parseIntSafe(ln.substring("U39_RT_TIMERS=".length()).trim()));
            } else if (ln.startsWith("U39_RT_ROMNT=")) {
                String rm = ln.substring("U39_RT_ROMNT=".length()).trim();
                if (!rm.isEmpty()) readOnlyMounts.add(rm);
            } else if (ln.startsWith("U39_RT_ETPEER|")) {
                String[] ep = ln.split("\\|", 8);
                if (ep.length >= 4) {
                    easyTierPeers.add(new EasyTierPeer(
                            ep[1], ep[2], ep[3],
                            ep.length >= 5 ? ep[4] : "",
                            ep.length >= 6 ? ep[5] : "",
                            ep.length >= 7 ? ep[6] : "",
                            ep.length >= 8 ? ep[7] : ""));
                }
            } else if (ln.startsWith("U39_RT_ETCIDRS=")) {
                easyTierProxyCidrs = ln.substring("U39_RT_ETCIDRS=".length()).trim();
            } else if (ln.startsWith("U39_RT_IFIP|")) {
                String[] ip = ln.split("\\|", 3);
                if (ip.length >= 3) {
                    String iface = ip[1].trim();
                    String addr = ip[2].trim();
                    if (!iface.isEmpty() && !addr.isEmpty() && !ifaceIps.containsKey(iface)) {
                        ifaceIps.put(iface, addr);
                    }
                }
            } else if (ln.startsWith("U39_RT_PROC|")) {
                String[] pp = ln.split("\\|", 6);
                if (pp.length >= 6) {
                    topProcs.add(new TopProcStat(
                            parseIntSafe(pp[1]), pp[2].trim(),
                            Math.max(0.0, parseDoubleSafe(pp[3])),
                            Math.max(0.0, parseDoubleSafe(pp[4])),
                            pp[5].trim()));
                }
            } else if (ln.startsWith("U39_RT_NETSPD|")) {
                String[] sp = ln.split("\\|", 3);
                if (sp.length >= 3) {
                    int mbps = parseIntSafe(sp[2].trim());
                    if (mbps > 0) linkSpeeds.put(sp[1].trim(), mbps);
                }
            } else if (ln.startsWith("U39_RT_SWAPDEV|")) {
                String[] sp = ln.split("\\|", 5);
                if (sp.length >= 5) {
                    long szKb = parseLongSafe(sp[3]);
                    long usedKb = parseLongSafe(sp[4]);
                    if (szKb > 0L) {
                        swapAreas.add(new SwapAreaStat(sp[1].trim(), sp[2].trim(),
                                (int) Math.round(usedKb / 1024.0), (int) Math.round(szKb / 1024.0)));
                    }
                }
            } else if (ln.startsWith("U39_RT_GPU=")) {
                String[] gp = ln.substring("U39_RT_GPU=".length()).trim().split("\\|");
                if (gp.length >= 5) {
                    String gName = gp[0].trim();
                    int gUtil = (int) Math.round(Math.max(0.0, parseDoubleSafe(gp[1])));
                    int gMemU = (int) Math.round(Math.max(0.0, parseDoubleSafe(gp[2])));
                    int gMemT = (int) Math.round(Math.max(0.0, parseDoubleSafe(gp[3])));
                    double gTemp = parseDoubleSafe(gp[4]);
                    double gPwr = gp.length >= 6 ? Math.max(0.0, parseDoubleSafe(gp[5])) : 0.0;
                    gpu = new GpuStat(gName, gUtil, gMemU, gMemT, gTemp < 0 ? 0.0 : gTemp, gPwr);
                }
            }
        }

        List<String> failedUnits = new ArrayList<>(failedUnitsSet);
        if (failedSvc == 0 && !failedUnits.isEmpty()) {
            failedSvc = failedUnits.size();
        }

        // 64-bit CPU% delta: prefer intra-poll CPU0->CPU1, then inter-poll prev->now; never fabricate from load1!
        int cpuPct = -1;
        double cpuPrecise = -1.0, cpuUserPct = -1.0, cpuSysPct = -1.0, cpuIowaitPct = -1.0;
        double cpuIrqPct = -1.0, cpuStealPct = -1.0;
        if (cpu0 != null && cpu1 != null && cpu1[0] > cpu0[0]) {
            long dTot = cpu1[0] - cpu0[0];
            long dIdle = Math.max(0L, cpu1[1] - cpu0[1]);
            long dUser = Math.max(0L, cpu1[2] - cpu0[2]);
            long dSys = Math.max(0L, cpu1[3] - cpu0[3]);
            long dIo = Math.max(0L, cpu1[4] - cpu0[4]);
            long dIrq = Math.max(0L, cpu1[5] - cpu0[5]);
            long dSteal = Math.max(0L, cpu1[6] - cpu0[6]);
            cpuPrecise = clampPctDouble((dTot - dIdle) * 100.0 / dTot);
            cpuPct = clampPct((int) Math.round(cpuPrecise));
            cpuUserPct = clampPctDouble(dUser * 100.0 / dTot);
            cpuSysPct = clampPctDouble(dSys * 100.0 / dTot);
            cpuIowaitPct = clampPctDouble(dIo * 100.0 / dTot);
            cpuIrqPct = clampPctDouble(dIrq * 100.0 / dTot);
            cpuStealPct = clampPctDouble(dSteal * 100.0 / dTot);
            rawCpuTotal = cpu1[0];
            rawCpuIdle = cpu1[1];
            rawCpuUser = cpu1[2];
            rawCpuSys = cpu1[3];
            rawCpuIowait = cpu1[4];
            rawCpuIrq = cpu1[5];
            rawCpuSteal = cpu1[6];
        } else {
            if (cpu1 != null) {
                rawCpuTotal = cpu1[0];
                rawCpuIdle = cpu1[1];
                rawCpuUser = cpu1[2];
                rawCpuSys = cpu1[3];
                rawCpuIowait = cpu1[4];
                rawCpuIrq = cpu1[5];
                rawCpuSteal = cpu1[6];
            } else if (cpu0 != null) {
                rawCpuTotal = cpu0[0];
                rawCpuIdle = cpu0[1];
                rawCpuUser = cpu0[2];
                rawCpuSys = cpu0[3];
                rawCpuIowait = cpu0[4];
                rawCpuIrq = cpu0[5];
                rawCpuSteal = cpu0[6];
            }
            if (prev != null && rawCpuTotal > prev.rawCpuTotal && prev.rawCpuTotal > 0L) {
                long dTot = rawCpuTotal - prev.rawCpuTotal;
                long dIdle = Math.max(0L, rawCpuIdle - prev.rawCpuIdle);
                cpuPrecise = clampPctDouble((dTot - dIdle) * 100.0 / dTot);
                cpuPct = clampPct((int) Math.round(cpuPrecise));
                if (prev.rawCpuUser > 0L || prev.rawCpuSys > 0L || prev.rawCpuIowait > 0L) {
                    cpuUserPct = clampPctDouble(Math.max(0L, rawCpuUser - prev.rawCpuUser) * 100.0 / dTot);
                    cpuSysPct = clampPctDouble(Math.max(0L, rawCpuSys - prev.rawCpuSys) * 100.0 / dTot);
                    cpuIowaitPct = clampPctDouble(Math.max(0L, rawCpuIowait - prev.rawCpuIowait) * 100.0 / dTot);
                    cpuIrqPct = clampPctDouble(Math.max(0L, rawCpuIrq - prev.rawCpuIrq) * 100.0 / dTot);
                    cpuStealPct = clampPctDouble(Math.max(0L, rawCpuSteal - prev.rawCpuSteal) * 100.0 / dTot);
                }
            }
        }

        // Per-core CPU% spectrum
        Map<String, long[]> activeCoreCur = !core1.isEmpty() ? core1 : core0;
        Map<String, long[]> activeCoreBase = (!core0.isEmpty() && !core1.isEmpty())
                ? core0
                : (prev != null ? prev.rawCoreCpu : Collections.<String, long[]>emptyMap());
        double[] perCorePct = computePerCorePcts(activeCoreCur, activeCoreBase);

        // 64-bit Network RX/TX B/s delta & per-interface breakdown
        long rxBps = 0L, txBps = 0L;
        boolean hasNetRate = false;
        double intraDtSec = (t0 >= 0.0 && t1 > t0) ? (t1 - t0) : 0.35;
        double interDtSec = (prev != null && nowMs > prev.sampledAtMs && prev.sampledAtMs > 0L)
                ? (nowMs - prev.sampledAtMs) / 1000.0 : -1.0;

        Map<String, long[]> activeNetCur = !net1.isEmpty() ? net1 : net0;
        Map<String, long[]> activeNetBase = Collections.emptyMap();
        double netDtSec = -1.0;
        if (!net0.isEmpty() && !net1.isEmpty()) {
            long[] s0 = sumNetInterfaces(net0);
            long[] s1 = sumNetInterfaces(net1);
            netRx = s1[0];
            netTx = s1[1];
            if (intraDtSec >= 0.05) {
                rxBps = Math.round(Math.max(0L, s1[0] - s0[0]) / intraDtSec);
                txBps = Math.round(Math.max(0L, s1[1] - s0[1]) / intraDtSec);
                hasNetRate = true;
                activeNetBase = net0;
                netDtSec = intraDtSec;
            }
        } else {
            if (!activeNetCur.isEmpty()) {
                long[] s = sumNetInterfaces(activeNetCur);
                netRx = s[0];
                netTx = s[1];
            }
            if ((hasLegacyNet || !activeNetCur.isEmpty()) && prev != null && interDtSec >= 0.2) {
                if (netRx >= prev.netRxBytes) rxBps = Math.round((netRx - prev.netRxBytes) / interDtSec);
                if (netTx >= prev.netTxBytes) txBps = Math.round((netTx - prev.netTxBytes) / interDtSec);
                hasNetRate = true;
                if (prev.rawNetIfaces != null && !prev.rawNetIfaces.isEmpty()) {
                    activeNetBase = prev.rawNetIfaces;
                    netDtSec = interDtSec;
                }
            }
        }
        List<DiskMountStat> disks = new ArrayList<>();
        for (String[] row : rawDiskRows) {
            String mp = row[7].trim();
            int inPct = dfInodes.containsKey(mp) ? dfInodes.get(mp) : -1;
            int uPct = parseIntSafe(row[6].replace("%", "").trim());
            disks.add(new DiskMountStat(row[1].trim(), mp, row[2].trim(),
                    row[4].trim(), row[3].trim(), row[5].trim(), uPct, inPct));
        }
        Collections.sort(disks, (a, b) -> {
            if ("/".equals(a.mountPoint) && !"/".equals(b.mountPoint)) return -1;
            if (!"/".equals(a.mountPoint) && "/".equals(b.mountPoint)) return 1;
            return Integer.compare(b.usedPct, a.usedPct);
        });
        if (Double.isNaN(tempCelsius) && !sensors.isEmpty()) {
            SensorReading picked = pickPrimarySensor(sensors);
            if (picked != null) {
                tempLabel = picked.label;
                tempCelsius = picked.tempCelsius;
            }
        }

        // Context switches & interrupts per second
        long ctxtPerSec = -1L, intrPerSec = -1L;
        if (statxCtxt0 >= 0L && statxCtxt1 >= statxCtxt0 && intraDtSec >= 0.05) {
            ctxtPerSec = Math.round((statxCtxt1 - statxCtxt0) / intraDtSec);
            intrPerSec = Math.round(Math.max(0L, statxIntr1 - statxIntr0) / intraDtSec);
            rawCtxt = statxCtxt1;
            rawIntr = statxIntr1;
        } else {
            rawCtxt = statxCtxt1 >= 0L ? statxCtxt1 : Math.max(0L, statxCtxt0);
            rawIntr = statxIntr1 >= 0L ? statxIntr1 : Math.max(0L, statxIntr0);
            if (prev != null && interDtSec >= 0.2 && prev.rawCtxt > 0L && rawCtxt >= prev.rawCtxt) {
                ctxtPerSec = Math.round((rawCtxt - prev.rawCtxt) / interDtSec);
                intrPerSec = Math.round(Math.max(0L, rawIntr - prev.rawIntr) / interDtSec);
            }
        }

        List<BlockDeviceStat> blockDevices = !lsblkDevices.isEmpty() ? lsblkDevices : sysBlockDevices;
        List<NetIfaceStat> netIfaces = buildNetIfaceStats(activeNetCur, activeNetBase, netDtSec,
                linkSpeeds, ifaceIps, ifaceIps6, ifaceMeta);

        // 64-bit Block Disk I/O Read/Write B/s (aggregate + per-device)
        long rawDiskRead = 0L, rawDiskWrite = 0L;
        long diskReadBps = 0L, diskWriteBps = 0L;
        boolean hasDiskIoRate = false;
        Map<String, long[]> activeDiskCur = !diskMap1.isEmpty() ? diskMap1 : diskMap0;
        Map<String, long[]> activeDiskBase = Collections.emptyMap();
        double diskDtSec = -1.0;
        if (diskIo0 != null && diskIo1 != null) {
            rawDiskRead = diskIo1[0];
            rawDiskWrite = diskIo1[1];
            if (intraDtSec >= 0.05) {
                diskReadBps = Math.round(Math.max(0L, diskIo1[0] - diskIo0[0]) / intraDtSec);
                diskWriteBps = Math.round(Math.max(0L, diskIo1[1] - diskIo0[1]) / intraDtSec);
                hasDiskIoRate = true;
                activeDiskBase = diskMap0;
                diskDtSec = intraDtSec;
            }
        } else if (diskIo1 != null || diskIo0 != null) {
            long[] cur = diskIo1 != null ? diskIo1 : diskIo0;
            rawDiskRead = cur[0];
            rawDiskWrite = cur[1];
            if (prev != null && interDtSec >= 0.2
                    && (prev.rawDiskReadBytes > 0L || prev.rawDiskWriteBytes > 0L)) {
                diskReadBps = Math.round(Math.max(0L, rawDiskRead - prev.rawDiskReadBytes) / interDtSec);
                diskWriteBps = Math.round(Math.max(0L, rawDiskWrite - prev.rawDiskWriteBytes) / interDtSec);
                hasDiskIoRate = true;
                if (prev.rawDiskIoDevices != null && !prev.rawDiskIoDevices.isEmpty()) {
                    activeDiskBase = prev.rawDiskIoDevices;
                    diskDtSec = interDtSec;
                }
            }
        }
        List<DiskIoStat> diskIoDevices = buildDiskIoStats(activeDiskCur, activeDiskBase, diskDtSec);
        TelemetryExtra extra = new TelemetryExtra(
                containers, activeSessions, recentLogins,
                securityModule, oomKills, rebootRequired, activeTimers,
                udpSockets, udpListen, hasUdpStats, tcpSynRecv,
                conntrackCount, conntrackMax, pidMax, somaxconn,
                swapInPages, swapOutPages, ntpSync, readOnlyMounts,
                easyTierPeers, easyTierProxyCidrs);

        return new RichTelemetry(host, osName, kernel, arch, formatUptime(uptimeSec),
                cores, cpuPct, cpuPrecise, cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, perCorePct,
                load1, load5, load15,
                memUsed, memTotal, memBuffers, memCached, swapUsed, swapTotal,
                diskSummary, diskPct, diskReadBps, diskWriteBps, hasDiskIoRate, rawDiskRead, rawDiskWrite,
                netRx, netTx, rxBps, txBps, hasNetRate, netIfaces,
                tempCelsius, tempLabel,
                dockerVer, runConts, totConts, failedSvc, failedUnits,
                cpuFreqMhz, tasksRunning, tasksTotal, fdOpen, fdMax, rootInodePct,
                tcpEstab, tcpListen, tcpTimeWait, tcpCloseWait, tcpOther, hasTcpStats, loggedInUsers,
                gpu, swapAreas, disks, blockDevices, sensors, topProcs,
                topMemProcs, diskIoDevices, listeningPorts,
                cpuStealPct, cpuIrqPct, ctxtPerSec, intrPerSec,
                cpuGovernor, cpuMinMhz, cpuMaxMhz,
                memAvail > 0 ? memAvail : Math.max(0, memTotal - memUsed), memSlab, memShmem, memDirty,
                psiCpu, psiMem, psiIo,
                zombieProcs, virtType, serverTime, defaultGw, dnsServers, fwStatus,
                activeSvc, dockerImages, dockerPaused,
                rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait, rawCpuIrq, rawCpuSteal, rawCtxt, rawIntr,
                activeCoreCur, activeNetCur, activeDiskCur, extra, nowMs);
    }

    private static void parseCoreStatLine(String body, Map<String, long[]> out) {
        if (body == null || body.isEmpty()) return;
        String[] toks = body.split("[ \\t]+");
        if (toks.length < 5 || !toks[0].startsWith("cpu")) return;
        long[] parsed = parseProcStatLine(body);
        if (parsed != null) out.put(toks[0], parsed);
    }

    private static double[] computePerCorePcts(Map<String, long[]> cur, Map<String, long[]> base) {
        if (cur == null || cur.isEmpty() || base == null || base.isEmpty()) return new double[0];
        List<String> keys = new ArrayList<>(cur.keySet());
        Collections.sort(keys, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(coreIndex(a), coreIndex(b));
            }
        });
        double[] out = new double[keys.size()];
        boolean anyValid = false;
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            long[] c = cur.get(k);
            long[] b = base.get(k);
            if (c != null && b != null && c[0] > b[0]) {
                long dTot = c[0] - b[0];
                long dIdle = Math.max(0L, c[1] - b[1]);
                out[i] = clampPctDouble((dTot - dIdle) * 100.0 / dTot);
                anyValid = true;
            } else {
                out[i] = -1.0;
            }
        }
        return anyValid ? out : new double[0];
    }

    private static int coreIndex(String name) {
        if (name == null || name.length() <= 3) return 9999;
        try { return Integer.parseInt(name.substring(3)); } catch (Exception e) { return 9999; }
    }

    private static long[] accumulateDiskIo(String line, long[] acc, Map<String, long[]> perDev) {
        String[] p = line.split("\\|");
        if (p.length < 4) return acc;
        String dev = p[1].trim();
        long rBytes = Math.max(0L, parseLongSafe(p[2])) * 512L;
        long wBytes = Math.max(0L, parseLongSafe(p[3])) * 512L;
        long ioTicks = p.length >= 5 ? Math.max(0L, parseLongSafe(p[4])) : -1L;
        if (perDev != null && !dev.isEmpty()) {
            perDev.put(dev, new long[]{rBytes, wBytes, ioTicks});
        }
        long[] out = acc == null ? new long[2] : acc;
        out[0] += rBytes;
        out[1] += wBytes;
        return out;
    }

    private static List<DiskIoStat> buildDiskIoStats(Map<String, long[]> cur, Map<String, long[]> base, double dtSec) {
        if (cur == null || cur.isEmpty()) return Collections.emptyList();
        List<DiskIoStat> out = new ArrayList<>(cur.size());
        for (Map.Entry<String, long[]> e : cur.entrySet()) {
            String dev = e.getKey();
            long[] v = e.getValue();
            long rBps = 0L, wBps = 0L;
            int ioUtilPct = -1;
            if (dtSec >= 0.05 && base != null) {
                long[] b = base.get(dev);
                if (b != null) {
                    rBps = Math.round(Math.max(0L, v[0] - b[0]) / dtSec);
                    wBps = Math.round(Math.max(0L, v[1] - b[1]) / dtSec);
                    if (v.length >= 3 && b.length >= 3 && v[2] >= 0L && b[2] >= 0L && v[2] >= b[2]) {
                        ioUtilPct = clampPct((int) Math.round((v[2] - b[2]) * 100.0 / (dtSec * 1000.0)));
                    }
                }
            }
            out.add(new DiskIoStat(dev, rBps, wBps, v[0], v[1], ioUtilPct));
        }
        Collections.sort(out, (a, b) -> {
            int rateCmp = Long.compare(b.readBps + b.writeBps, a.readBps + a.writeBps);
            if (rateCmp != 0) return rateCmp;
            return Long.compare(b.totalReadBytes + b.totalWriteBytes, a.totalReadBytes + a.totalWriteBytes);
        });
        return out;
    }

    private static BlockDeviceStat parseLsblkLine(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String name = extractLsblkAttr(raw, "NAME");
        if (name.isEmpty()) return null;
        long sizeBytes = parseLongSafe(extractLsblkAttr(raw, "SIZE"));
        String type = extractLsblkAttr(raw, "TYPE");
        String tran = extractLsblkAttr(raw, "TRAN");
        String fstype = extractLsblkAttr(raw, "FSTYPE");
        String mp = extractLsblkAttr(raw, "MOUNTPOINT");
        String model = extractLsblkAttr(raw, "MODEL");
        String kind = type.isEmpty() ? classifyBlockDevice(name, "-") : type;
        return new BlockDeviceStat(name, RichTelemetry.formatBytesTotal(sizeBytes), kind, model, tran, fstype, mp);
    }

    private static String extractLsblkAttr(String line, String key) {
        String token = key + "=\"";
        int idx = line.indexOf(token);
        if (idx < 0) return "";
        int start = idx + token.length();
        int end = line.indexOf('"', start);
        return end < 0 ? "" : line.substring(start, end).trim();
    }

    private static String classifyBlockDevice(String name, String rot) {
        String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (low.startsWith("nvme")) return "NVMe";
        if (low.startsWith("vd") || low.startsWith("xvd")) return "Virt";
        if ("0".equals(rot)) return "SSD";
        if ("1".equals(rot)) return "HDD";
        return "Disk";
    }

    private static SensorReading pickPrimarySensor(List<SensorReading> sensors) {
        for (SensorReading sr : sensors) {
            String low = (sr.label + " " + sr.chip).toLowerCase(Locale.ROOT);
            if (low.contains("package") || low.contains("tctl") || low.contains("cpu")
                    || low.contains("core") || low.contains("k10temp") || low.contains("zenpower")) {
                return sr;
            }
        }
        return sensors.isEmpty() ? null : sensors.get(0);
    }

    private static List<NetIfaceStat> buildNetIfaceStats(Map<String, long[]> cur,
                                                         Map<String, long[]> base,
                                                         double dtSec,
                                                         Map<String, Integer> linkSpeeds,
                                                         Map<String, String> ifaceIps,
                                                         Map<String, String> ifaceIps6,
                                                         Map<String, String[]> ifaceMeta) {
        if (cur == null || cur.isEmpty()) return Collections.emptyList();
        List<NetIfaceStat> out = new ArrayList<>(cur.size());
        for (Map.Entry<String, long[]> e : cur.entrySet()) {
            String name = e.getKey();
            long[] v = e.getValue();
            boolean phys = isRealIfacePrefix(name.toLowerCase(Locale.ROOT));
            long rxBps = 0L, txBps = 0L;
            if (dtSec >= 0.05 && base != null) {
                long[] b = base.get(name);
                if (b != null) {
                    rxBps = Math.round(Math.max(0L, v[0] - b[0]) / dtSec);
                    txBps = Math.round(Math.max(0L, v[1] - b[1]) / dtSec);
                }
            }
            long rxErr = v.length >= 6 ? v[2] : 0L;
            long rxDrop = v.length >= 6 ? v[3] : 0L;
            long txErr = v.length >= 6 ? v[4] : 0L;
            long txDrop = v.length >= 6 ? v[5] : 0L;
            int spd = linkSpeeds != null && linkSpeeds.containsKey(name) ? linkSpeeds.get(name) : 0;
            String ip = ifaceIps != null && ifaceIps.containsKey(name) ? ifaceIps.get(name) : "";
            String ip6 = ifaceIps6 != null && ifaceIps6.containsKey(name) ? ifaceIps6.get(name) : "";
            String[] meta = ifaceMeta != null ? ifaceMeta.get(name) : null;
            String oper = meta != null ? meta[0] : "";
            int mtu = meta != null ? parseIntSafe(meta[1]) : 0;
            String mac = meta != null ? meta[2] : "";
            out.add(new NetIfaceStat(name, v[0], v[1], rxBps, txBps, phys, spd, ip, ip6, mac, oper, mtu,
                    rxDrop, txDrop, rxErr, txErr));
        }
        Collections.sort(out, (a, b) -> {
            if (a.physical != b.physical) return a.physical ? -1 : 1;
            int rateCmp = Long.compare(b.rxBps + b.txBps, a.rxBps + a.txBps);
            if (rateCmp != 0) return rateCmp;
            return a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    /** Returns {total, idle+iowait, user+nice, sys, iowait, irq+softirq, steal}, or null if invalid. */
    private static long[] parseProcStatLine(String line) {
        if (line == null || line.trim().isEmpty()) return null;
        String[] toks = line.trim().split("[ \\t]+");
        int start = 0;
        if (toks[0].startsWith("cpu")) start = 1;
        if (toks.length - start < 4) return null;
        long[] c = new long[8];
        for (int i = 0; i < 8 && (start + i) < toks.length; i++) {
            c[i] = parseLongSafe(toks[start + i]);
        }
        long user = c[0], nice = c[1], sys = c[2], idle = c[3];
        long iowait = c[4], irq = c[5], softirq = c[6], steal = c[7];
        long total = user + nice + sys + idle + iowait + irq + softirq + steal;
        if (total <= 0L) return null;
        long idleTotal = idle + iowait;
        long userTotal = user + nice;
        long irqTotal = irq + softirq;
        return new long[]{total, idleTotal, userTotal, sys, iowait, irqTotal, steal};
    }

    private static void parseNetIfLine(String line, Map<String, long[]> out) {
        String[] p = line.split("\\|");
        if (p.length < 4) return;
        String iface = p[1].trim();
        if (iface.isEmpty() || "lo".equals(iface)) return;
        long rx = Math.max(0L, parseLongSafe(p[2]));
        long tx = Math.max(0L, parseLongSafe(p[3]));
        if (p.length >= 8) {
            long rxErr = Math.max(0L, parseLongSafe(p[4]));
            long rxDrop = Math.max(0L, parseLongSafe(p[5]));
            long txErr = Math.max(0L, parseLongSafe(p[6]));
            long txDrop = Math.max(0L, parseLongSafe(p[7]));
            out.put(iface, new long[]{rx, tx, rxErr, rxDrop, txErr, txDrop});
        } else {
            out.put(iface, new long[]{rx, tx, 0L, 0L, 0L, 0L});
        }
    }

    private static long[] sumNetInterfaces(Map<String, long[]> map) {
        long rxReal = 0L, txReal = 0L;
        boolean anyReal = false;
        long rxAll = 0L, txAll = 0L;
        for (Map.Entry<String, long[]> e : map.entrySet()) {
            String name = e.getKey().toLowerCase(Locale.ROOT);
            long[] v = e.getValue();
            rxAll += v[0];
            txAll += v[1];
            if (isRealIfacePrefix(name)) {
                anyReal = true;
                rxReal += v[0];
                txReal += v[1];
            }
        }
        return anyReal ? new long[]{rxReal, txReal} : new long[]{rxAll, txAll};
    }

    private static boolean isRealIfacePrefix(String lowerName) {
        for (String pref : REAL_IFACE_PREFIXES) {
            if (lowerName.startsWith(pref)) return true;
        }
        return false;
    }

    static String formatUptime(long totalSeconds) {
        if (totalSeconds <= 0) return "-";
        long days = totalSeconds / 86400L;
        long hours = (totalSeconds % 86400L) / 3600L;
        long mins = (totalSeconds % 3600L) / 60L;
        if (days > 0) return days + "天 " + hours + "小时";
        if (hours > 0) return hours + "小时 " + mins + "分";
        return mins + "分钟";
    }

    static List<String> extractTags(String notes) {
        List<String> out = new ArrayList<>();
        if (notes == null || notes.trim().isEmpty()) return out;
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = TAG_PATTERN.matcher(notes);
        while (m.find()) {
            String t = m.group(1).trim();
            if (!t.isEmpty()) seen.add(t);
        }
        out.addAll(seen);
        return out;
    }

    private static int clampPct(int v) {
        return Math.max(0, Math.min(100, v));
    }

    private static double clampPctDouble(double v) {
        return Math.max(0.0, Math.min(100.0, v));
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private static long parseLongSafe(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0L; }
    }

    private static double parseDoubleSafe(String s) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return -1.0; }
    }
}
