package local.u39.containers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * v7.6.0 Pure-Java ServerBox Full Server Ops Toolbox (zero Android dependencies).
 * Covers:
 * A. Safe Remote Power Controls (reboot / shutdown / suspend)
 * B. Systemd journalctl logs & enable/disable
 * C. Top 40 Processes & Safe Signal (SIGTERM / SIGKILL, PID > 1 guard)
 * D. Crontab read/write (<= 64 KiB, atomic base64)
 * E. Firewall Inspector & quick port allow/deny (ufw / firewalld / iptables)
 * F. Package Updates checker & interactive upgrade command (apt / dnf / yum / apk / pacman)
 * G. Deep Hardware Snapshot (thermal sensors, disk mounts, interface IPs, TCP states)
 * H. File chmod & bounded 4 MiB chunked upload / streaming download protocol
 */
final class ServerOpsToolbox {
    static final int MAX_TRANSFER_BYTES = 4 * 1024 * 1024;
    static final int TRANSFER_CHUNK_BYTES = 24 * 1024;
    static final int MAX_CRONTAB_BYTES = 65536;

    private static final Pattern SAFE_SYSTEMD_UNIT = Pattern.compile("^[A-Za-z0-9@._:-]{1,160}$");
    private static final Pattern SAFE_CHMOD = Pattern.compile("^[0-7]{3,4}$");
    private static final Pattern SAFE_SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern SAFE_TMUX_SESSION = Pattern.compile("^[A-Za-z0-9._-]{1,32}$");
    static final String DEFAULT_TMUX_SESSION = "u39";

    private ServerOpsToolbox() { }

    // =========================================================================
    // A. REMOTE POWER CONTROLS
    // =========================================================================

    enum PowerAction {
        REBOOT("重启主机"),
        SHUTDOWN("关闭电源"),
        SUSPEND("挂起休眠");

        final String label;
        PowerAction(String label) { this.label = label; }
    }

    static String rawPowerScript(PowerAction action) {
        if (action == null) throw new IllegalArgumentException("电源操作不能为空");
        switch (action) {
            case REBOOT:
                return "(systemctl reboot 2>&1 || sudo -n systemctl reboot 2>&1 || reboot 2>&1 || sudo -n reboot 2>&1)";
            case SHUTDOWN:
                return "(systemctl poweroff 2>&1 || sudo -n systemctl poweroff 2>&1 || poweroff 2>&1 || sudo -n poweroff 2>&1)";
            case SUSPEND:
                return "(systemctl suspend 2>&1 || sudo -n systemctl suspend 2>&1)";
            default:
                throw new IllegalArgumentException("不支持的电源操作: " + action);
        }
    }

    static String buildPowerCommand(Arm64BuildWorkflow.BuildNode node, PowerAction action) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawPowerScript(action));
    }

    // =========================================================================
    // B. SYSTEMD ENHANCED (JOURNALCTL LOGS & ENABLE/DISABLE)
    // =========================================================================

    static String rawServiceLogsScript(String unit, int lines) {
        String u = validateSystemdUnit(unit);
        int n = Math.max(10, Math.min(300, lines));
        String qu = FileGuard.shQuote(u);
        return "(journalctl -u " + qu + " -n " + n + " --no-pager 2>&1 "
                + "|| sudo -n journalctl -u " + qu + " -n " + n + " --no-pager 2>&1)";
    }

    static String buildServiceLogsCommand(Arm64BuildWorkflow.BuildNode node, String unit, int lines) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawServiceLogsScript(unit, lines));
    }

    static String rawServiceEnableScript(String unit, boolean enable) {
        String u = validateSystemdUnit(unit);
        String verb = enable ? "enable" : "disable";
        String qu = FileGuard.shQuote(u);
        return "(systemctl " + verb + " " + qu + " 2>&1 || sudo -n systemctl " + verb + " " + qu + " 2>&1)";
    }

    static String buildServiceEnableCommand(Arm64BuildWorkflow.BuildNode node, String unit, boolean enable) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawServiceEnableScript(unit, enable));
    }

    static String rawServiceResetFailedScript(String unit) {
        String u = validateSystemdUnit(unit);
        String qu = FileGuard.shQuote(u);
        return "(systemctl reset-failed " + qu + " 2>&1 || sudo -n systemctl reset-failed " + qu + " 2>&1)";
    }

    static String buildServiceResetFailedCommand(Arm64BuildWorkflow.BuildNode node, String unit) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawServiceResetFailedScript(unit));
    }

    private static String validateSystemdUnit(String unit) {
        String u = unit == null ? "" : unit.trim();
        if (!SAFE_SYSTEMD_UNIT.matcher(u).matches()) {
            throw new IllegalArgumentException("非法 systemd 服务名: " + unit);
        }
        return u;
    }

    // =========================================================================
    // C. PROCESS MANAGER & SAFE KILL
    // =========================================================================

    static String rawTopProcessesScript() {
        return "(ps -eo pid,pcpu,pmem,user,comm --sort=-%cpu 2>/dev/null || ps -eo pid,pcpu,pmem,user,comm) | head -n 41";
    }

    static String buildTopProcessesCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawTopProcessesScript());
    }

    static String rawKillProcessScript(int pid, boolean force) {
        if (pid <= 1) {
            throw new IllegalArgumentException("拒绝向系统关键进程 PID " + pid + " 发送信号");
        }
        String sig = force ? "-KILL" : "-TERM";
        return "(kill " + sig + " " + pid + " 2>&1 || sudo -n kill " + sig + " " + pid + " 2>&1)";
    }

    static String buildKillProcessCommand(Arm64BuildWorkflow.BuildNode node, int pid, boolean force) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawKillProcessScript(pid, force));
    }

    // =========================================================================
    // D. CRONTAB MANAGER
    // =========================================================================

    static final class CrontabSnapshot {
        final String userCrontab;
        final List<String> systemEntries;

        CrontabSnapshot(String userCrontab, List<String> systemEntries) {
            this.userCrontab = userCrontab == null ? "" : userCrontab;
            this.systemEntries = systemEntries == null ? Collections.emptyList() : systemEntries;
        }
    }

    static String rawReadCrontabScript() {
        return "echo U39_CRON_USER_BEGIN; "
                + "(crontab -l 2>/dev/null || true); "
                + "echo U39_CRON_USER_END; "
                + "echo U39_CRON_SYS_BEGIN; "
                + "(grep -v '^[[:space:]]*#' /etc/crontab 2>/dev/null | grep -v '^[[:space:]]*$' || true); "
                + "for f in /etc/cron.d/*; do [ -f \"$f\" ] && echo \"# $f\" && (grep -v '^[[:space:]]*#' \"$f\" 2>/dev/null | grep -v '^[[:space:]]*$' || true); done; "
                + "echo U39_CRON_SYS_END";
    }

    static String buildReadCrontabCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawReadCrontabScript());
    }

    static CrontabSnapshot parseCrontabOutput(String output) {
        if (output == null || output.isEmpty()) return new CrontabSnapshot("", Collections.emptyList());
        StringBuilder user = new StringBuilder();
        List<String> sys = new ArrayList<>();
        int section = 0; // 0=none, 1=user, 2=sys
        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            String t = raw.trim();
            if ("U39_CRON_USER_BEGIN".equals(t)) { section = 1; continue; }
            if ("U39_CRON_USER_END".equals(t)) { section = 0; continue; }
            if ("U39_CRON_SYS_BEGIN".equals(t)) { section = 2; continue; }
            if ("U39_CRON_SYS_END".equals(t)) { section = 0; continue; }
            if (section == 1) {
                if (user.length() > 0) user.append('\n');
                user.append(raw);
            } else if (section == 2 && !t.isEmpty()) {
                sys.add(t);
            }
        }
        return new CrontabSnapshot(user.toString().trim(), sys);
    }

    static String rawWriteCrontabScript(String userCrontab) {
        String content = userCrontab == null ? "" : userCrontab;
        if (content.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Crontab 内容包含非法 NUL 字符");
        }
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_CRONTAB_BYTES) {
            throw new IllegalArgumentException("Crontab 内容超过 64 KiB 上限");
        }
        if (content.trim().isEmpty()) {
            return "(crontab -r 2>/dev/null || true); echo U39_CRON_SAVED";
        }
        String normalized = content.endsWith("\n") ? content : (content + "\n");
        String b64 = Base64.getEncoder().encodeToString(normalized.getBytes(StandardCharsets.UTF_8));
        return "set -e; printf '%s' " + FileGuard.shQuote(b64) + " | base64 -d | crontab - && echo U39_CRON_SAVED";
    }

    static String buildWriteCrontabCommand(Arm64BuildWorkflow.BuildNode node, String userCrontab) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawWriteCrontabScript(userCrontab));
    }

    // =========================================================================
    // E. FIREWALL INSPECTOR & QUICK PORT RULE
    // =========================================================================

    static final class FirewallStatus {
        final String backend; // ufw | firewalld | iptables | none
        final boolean active;
        final String rawText;

        FirewallStatus(String backend, boolean active, String rawText) {
            this.backend = backend == null ? "none" : backend;
            this.active = active;
            this.rawText = rawText == null ? "" : rawText;
        }
    }

    static String rawFirewallStatusScript() {
        return "if command -v ufw >/dev/null 2>&1; then "
                + "echo U39_FW_BACKEND=ufw; "
                + "OUT=$(ufw status numbered 2>&1 || sudo -n ufw status numbered 2>&1 || true); "
                + "if echo \"$OUT\" | grep -qi 'Status: active'; then echo U39_FW_ACTIVE=1; else echo U39_FW_ACTIVE=0; fi; "
                + "printf '%s\\n' \"$OUT\"; "
                + "elif command -v firewall-cmd >/dev/null 2>&1; then "
                + "echo U39_FW_BACKEND=firewalld; "
                + "if (firewall-cmd --state >/dev/null 2>&1 || sudo -n firewall-cmd --state >/dev/null 2>&1); then "
                + "echo U39_FW_ACTIVE=1; (firewall-cmd --list-all 2>&1 || sudo -n firewall-cmd --list-all 2>&1 || true); "
                + "else echo U39_FW_ACTIVE=0; echo 'firewalld 未运行'; fi; "
                + "elif command -v iptables >/dev/null 2>&1; then "
                + "echo U39_FW_BACKEND=iptables; echo U39_FW_ACTIVE=1; "
                + "(iptables -L INPUT -n --line-numbers 2>&1 || sudo -n iptables -L INPUT -n --line-numbers 2>&1 || true) | head -n 60; "
                + "else echo U39_FW_BACKEND=none; echo U39_FW_ACTIVE=0; echo '未检测到 ufw / firewalld / iptables'; fi";
    }

    static String buildFirewallStatusCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawFirewallStatusScript());
    }

    static FirewallStatus parseFirewallStatus(String output) {
        if (output == null || output.trim().isEmpty()) {
            return new FirewallStatus("none", false, "");
        }
        String backend = "none";
        boolean active = false;
        StringBuilder body = new StringBuilder();
        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String t = raw.trim();
            if (t.startsWith("U39_FW_BACKEND=")) {
                backend = t.substring("U39_FW_BACKEND=".length()).trim().toLowerCase(Locale.ROOT);
            } else if (t.startsWith("U39_FW_ACTIVE=")) {
                active = "1".equals(t.substring("U39_FW_ACTIVE=".length()).trim());
            } else {
                if (body.length() > 0) body.append('\n');
                body.append(raw);
            }
        }
        return new FirewallStatus(backend, active, body.toString().trim());
    }

    static String rawFirewallPortRuleScript(String backend, boolean allow, int port, String proto) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("端口号无效（需 1-65535）");
        String pr = proto == null ? "" : proto.trim().toLowerCase(Locale.ROOT);
        if (!"tcp".equals(pr) && !"udp".equals(pr)) {
            throw new IllegalArgumentException("协议仅支持 tcp 或 udp");
        }
        String bk = backend == null ? "" : backend.trim().toLowerCase(Locale.ROOT);
        if ("ufw".equals(bk)) {
            String act = allow ? "allow" : "deny";
            String spec = port + "/" + pr;
            return "(ufw " + act + " " + spec + " 2>&1 || sudo -n ufw " + act + " " + spec + " 2>&1)";
        } else if ("firewalld".equals(bk)) {
            String flag = allow ? "--add-port=" : "--remove-port=";
            String spec = port + "/" + pr;
            return "(firewall-cmd --permanent " + flag + spec + " && firewall-cmd --reload) 2>&1 "
                    + "|| (sudo -n firewall-cmd --permanent " + flag + spec + " && sudo -n firewall-cmd --reload) 2>&1";
        }
        throw new IllegalArgumentException("当前防火墙后端不支持快捷规则: " + backend);
    }

    static String buildFirewallPortRuleCommand(Arm64BuildWorkflow.BuildNode node, String backend,
                                               boolean allow, int port, String proto) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawFirewallPortRuleScript(backend, allow, port, proto));
    }

    // =========================================================================
    // F. PACKAGE UPDATES
    // =========================================================================

    static final class PackageUpdates {
        final String manager; // apt | dnf | yum | apk | pacman | none
        final int upgradableCount;
        final List<String> items;
        final String rawOutput;

        PackageUpdates(String manager, int upgradableCount, List<String> items, String rawOutput) {
            this.manager = manager == null ? "none" : manager;
            this.upgradableCount = Math.max(0, upgradableCount);
            this.items = items == null ? Collections.emptyList() : items;
            this.rawOutput = rawOutput == null ? "" : rawOutput;
        }
    }

    static String rawCheckUpdatesScript() {
        return "if command -v apt >/dev/null 2>&1; then "
                + "echo U39_PKG_MGR=apt; "
                + "LST=$(apt list --upgradable 2>/dev/null | tail -n +2 | grep -v '^$' || true); "
                + "CNT=$(printf '%s\\n' \"$LST\" | grep -c . || true); "
                + "echo U39_PKG_COUNT=${CNT:-0}; "
                + "printf '%s\\n' \"$LST\" | head -n 40 | while IFS= read -r l; do [ -n \"$l\" ] && echo \"U39_PKG_ITEM|$l\"; done; "
                + "elif command -v dnf >/dev/null 2>&1; then "
                + "echo U39_PKG_MGR=dnf; "
                + "LST=$(dnf -q check-update 2>/dev/null | grep -v '^[[:space:]]*$' || true); "
                + "CNT=$(printf '%s\\n' \"$LST\" | grep -c . || true); "
                + "echo U39_PKG_COUNT=${CNT:-0}; "
                + "printf '%s\\n' \"$LST\" | head -n 40 | while IFS= read -r l; do [ -n \"$l\" ] && echo \"U39_PKG_ITEM|$l\"; done; "
                + "elif command -v yum >/dev/null 2>&1; then "
                + "echo U39_PKG_MGR=yum; "
                + "LST=$(yum -q check-update 2>/dev/null | grep -v '^[[:space:]]*$' || true); "
                + "CNT=$(printf '%s\\n' \"$LST\" | grep -c . || true); "
                + "echo U39_PKG_COUNT=${CNT:-0}; "
                + "printf '%s\\n' \"$LST\" | head -n 40 | while IFS= read -r l; do [ -n \"$l\" ] && echo \"U39_PKG_ITEM|$l\"; done; "
                + "elif command -v apk >/dev/null 2>&1; then "
                + "echo U39_PKG_MGR=apk; "
                + "LST=$(apk version -l '<' 2>/dev/null | tail -n +2 | grep -v '^$' || true); "
                + "CNT=$(printf '%s\\n' \"$LST\" | grep -c . || true); "
                + "echo U39_PKG_COUNT=${CNT:-0}; "
                + "printf '%s\\n' \"$LST\" | head -n 40 | while IFS= read -r l; do [ -n \"$l\" ] && echo \"U39_PKG_ITEM|$l\"; done; "
                + "elif command -v pacman >/dev/null 2>&1; then "
                + "echo U39_PKG_MGR=pacman; "
                + "LST=$(pacman -Qu 2>/dev/null || true); "
                + "CNT=$(printf '%s\\n' \"$LST\" | grep -c . || true); "
                + "echo U39_PKG_COUNT=${CNT:-0}; "
                + "printf '%s\\n' \"$LST\" | head -n 40 | while IFS= read -r l; do [ -n \"$l\" ] && echo \"U39_PKG_ITEM|$l\"; done; "
                + "else echo U39_PKG_MGR=none; echo U39_PKG_COUNT=0; fi";
    }

    static String buildCheckUpdatesCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawCheckUpdatesScript());
    }

    static PackageUpdates parseCheckUpdates(String output) {
        if (output == null || output.trim().isEmpty()) {
            return new PackageUpdates("none", 0, Collections.emptyList(), "");
        }
        String mgr = "none";
        int count = 0;
        List<String> items = new ArrayList<>();
        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String t = raw.trim();
            if (t.startsWith("U39_PKG_MGR=")) {
                mgr = t.substring("U39_PKG_MGR=".length()).trim().toLowerCase(Locale.ROOT);
            } else if (t.startsWith("U39_PKG_COUNT=")) {
                count = parseIntSafe(t.substring("U39_PKG_COUNT=".length()).trim());
            } else if (t.startsWith("U39_PKG_ITEM|")) {
                String it = t.substring("U39_PKG_ITEM|".length()).trim();
                if (!it.isEmpty()) items.add(it);
            }
        }
        if (count == 0 && !items.isEmpty()) count = items.size();
        return new PackageUpdates(mgr, count, items, output.trim());
    }

    static String rawUpgradeCommand(String manager) {
        String mgr = manager == null ? "" : manager.trim().toLowerCase(Locale.ROOT);
        switch (mgr) {
            case "apt": return "(sudo apt update && sudo apt upgrade) || (apt update && apt upgrade)";
            case "dnf": return "sudo dnf upgrade || dnf upgrade";
            case "yum": return "sudo yum update || yum update";
            case "apk": return "(sudo apk update && sudo apk upgrade) || (apk update && apk upgrade)";
            case "pacman": return "sudo pacman -Syu || pacman -Syu";
            default: throw new IllegalArgumentException("不支持的包管理器: " + manager);
        }
    }

    static String buildInteractiveUpgradeCommand(Arm64BuildWorkflow.BuildNode node, String manager) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapInteractive(node, rawUpgradeCommand(manager));
    }

    // =========================================================================
    // G. DEEP HARDWARE, PARTITIONS, INTERFACES & TCP SOCKET STATES
    // =========================================================================

    static final class TempSensor {
        final String label;
        final double celsius;

        TempSensor(String label, double celsius) {
            this.label = label == null ? "" : label;
            this.celsius = celsius;
        }
    }

    static final class DiskMount {
        final String mountPoint;
        final String fs;
        final String used;
        final String size;
        final String avail;
        final int pct;

        DiskMount(String mountPoint, String fs, String used, String size, String avail, int pct) {
            this.mountPoint = mountPoint == null ? "" : mountPoint;
            this.fs = fs == null ? "" : fs;
            this.used = used == null ? "" : used;
            this.size = size == null ? "" : size;
            this.avail = avail == null ? "" : avail;
            this.pct = Math.max(0, Math.min(100, pct));
        }
    }

    static final class NetIface {
        final String name;
        final String state;
        final String addrs;

        NetIface(String name, String state, String addrs) {
            this.name = name == null ? "" : name;
            this.state = state == null ? "" : state;
            this.addrs = addrs == null ? "" : addrs;
        }
    }

    static final class TcpSummary {
        final int estab;
        final int listen;
        final int timeWait;
        final int other;

        TcpSummary(int estab, int listen, int timeWait, int other) {
            this.estab = Math.max(0, estab);
            this.listen = Math.max(0, listen);
            this.timeWait = Math.max(0, timeWait);
            this.other = Math.max(0, other);
        }
    }

    static final class DeepHardwareSnapshot {
        final List<TempSensor> temps;
        final List<DiskMount> disks;
        final List<NetIface> ifaces;
        final TcpSummary tcp;

        DeepHardwareSnapshot(List<TempSensor> temps, List<DiskMount> disks,
                             List<NetIface> ifaces, TcpSummary tcp) {
            this.temps = temps == null ? Collections.emptyList() : temps;
            this.disks = disks == null ? Collections.emptyList() : disks;
            this.ifaces = ifaces == null ? Collections.emptyList() : ifaces;
            this.tcp = tcp == null ? new TcpSummary(0, 0, 0, 0) : tcp;
        }
    }

    static String rawDeepHardwareScript() {
        return "echo U39_HW_OK=1; "
                + "for z in /sys/class/thermal/thermal_zone*; do "
                + "[ -r \"$z/temp\" ] || continue; "
                + "ty=$(cat \"$z/type\" 2>/dev/null || basename \"$z\"); "
                + "tp=$(cat \"$z/temp\" 2>/dev/null || echo ''); "
                + "[ -n \"$tp\" ] && printf 'U39_HW_TEMP|%s|%s\\n' \"$ty\" \"$tp\"; "
                + "done | head -n 8; "
                + "df -hP 2>/dev/null | awk 'NR>1 && $1 !~ /^(tmpfs|devtmpfs|udev|overlay|shm|squashfs)$/ {printf \"U39_HW_DISK|%s|%s|%s|%s|%s|%s\\n\", $6, $1, $3, $2, $4, $5}' | head -n 12; "
                + "if command -v ip >/dev/null 2>&1; then "
                + "ip -br a 2>/dev/null | awk '$1 != \"lo\" {n=$1; st=$2; $1=$2=\"\"; sub(/^[ \\t]+/,\"\"); printf \"U39_HW_IFACE|%s|%s|%s\\n\", n, st, $0}' | head -n 12; "
                + "fi; "
                + "if command -v ss >/dev/null 2>&1; then "
                + "ss -tanH 2>/dev/null | awk '{if($1==\"ESTAB\")e++; else if($1==\"LISTEN\")l++; else if($1==\"TIME-WAIT\")tw++; else o++} END{printf \"U39_HW_TCP|%d|%d|%d|%d\\n\", e+0, l+0, tw+0, o+0}'; "
                + "elif [ -r /proc/net/tcp ]; then "
                + "awk 'NR>1 {if($4==\"01\")e++; else if($4==\"0A\")l++; else if($4==\"06\")tw++; else o++} END{printf \"U39_HW_TCP|%d|%d|%d|%d\\n\", e+0, l+0, tw+0, o+0}' /proc/net/tcp; "
                + "else echo 'U39_HW_TCP|0|0|0|0'; fi";
    }

    static String buildDeepHardwareCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.wrapExec(node, rawDeepHardwareScript());
    }

    static DeepHardwareSnapshot parseDeepHardware(String output) {
        if (output == null || !output.contains("U39_HW_OK=1")) return null;
        List<TempSensor> temps = new ArrayList<>();
        List<DiskMount> disks = new ArrayList<>();
        List<NetIface> ifaces = new ArrayList<>();
        TcpSummary tcp = new TcpSummary(0, 0, 0, 0);

        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String t = raw.trim();
            if (t.startsWith("U39_HW_TEMP|")) {
                String[] p = t.split("\\|", 3);
                if (p.length >= 3) {
                    try {
                        double val = Double.parseDouble(p[2].trim());
                        double celsius = val > 200.0 ? (val / 1000.0) : val;
                        if (celsius > -40.0 && celsius < 180.0) {
                            temps.add(new TempSensor(p[1].trim(), celsius));
                        }
                    } catch (NumberFormatException ignored) { }
                }
            } else if (t.startsWith("U39_HW_DISK|")) {
                String[] p = t.split("\\|", 7);
                if (p.length >= 7) {
                    int pct = parseIntSafe(p[6].replace("%", "").trim());
                    disks.add(new DiskMount(p[1].trim(), p[2].trim(), p[3].trim(),
                            p[4].trim(), p[5].trim(), pct));
                }
            } else if (t.startsWith("U39_HW_IFACE|")) {
                String[] p = t.split("\\|", 4);
                if (p.length >= 3 && !p[1].trim().isEmpty()) {
                    String addrs = p.length >= 4 ? p[3].trim() : "";
                    ifaces.add(new NetIface(p[1].trim(), p[2].trim(), addrs));
                }
            } else if (t.startsWith("U39_HW_TCP|")) {
                String[] p = t.split("\\|", 5);
                if (p.length >= 5) {
                    tcp = new TcpSummary(parseIntSafe(p[1]), parseIntSafe(p[2]),
                            parseIntSafe(p[3]), parseIntSafe(p[4]));
                }
            }
        }
        return new DeepHardwareSnapshot(temps, disks, ifaces, tcp);
    }

    // =========================================================================
    // H. FILE CHMOD & BOUNDED 4 MiB UPLOAD / STREAMING DOWNLOAD PROTOCOL
    // =========================================================================

    static final class TransferDownloadMeta {
        final long size;
        final String sha256;

        TransferDownloadMeta(long size, String sha256) {
            this.size = size;
            this.sha256 = sha256 == null ? "" : sha256;
        }
    }

    static String validateChmodMode(String raw) {
        if (raw == null) throw new IllegalArgumentException("权限模式不能为空");
        String m = raw.trim();
        if (!SAFE_CHMOD.matcher(m).matches()) {
            throw new IllegalArgumentException("权限模式仅允许 3-4 位八进制数字（如 644、755、0600）");
        }
        return m;
    }

    private static void requireWritableTargetPath(Arm64BuildWorkflow.BuildNode target, String path) {
        boolean remote = ClusterContext.isRemote(target);
        if (remote) {
            if (!LanClusterManager.isWritableRemotePath(path)) {
                throw new IllegalArgumentException("不允许修改系统虚拟目录或非法远端路径: " + path);
            }
        } else {
            if (FileManagerOps.isProtectedPath(path)) {
                throw new IllegalArgumentException("受保护系统路径禁止修改: " + path);
            }
        }
    }

    static String rawChmodScript(Arm64BuildWorkflow.BuildNode target, String path, String mode) {
        String safeMode = validateChmodMode(mode);
        requireWritableTargetPath(target, path);
        String q = FileGuard.shQuote(FileManagerOps.normalizePath(path));
        return "(chmod " + safeMode + " " + q + " 2>&1 || sudo -n chmod " + safeMode + " " + q + " 2>&1) && echo U39_CHMOD_OK";
    }

    static String buildChmodCommand(Arm64BuildWorkflow.BuildNode target, String path, String mode) {
        return ClusterContext.wrapExec(target, rawChmodScript(target, path, mode));
    }

    static String buildTransferUploadInitCommand(Arm64BuildWorkflow.BuildNode target, String tmpPath) {
        requireWritableTargetPath(target, tmpPath);
        String q = FileGuard.shQuote(FileManagerOps.normalizePath(tmpPath));
        String remote = "set -e; mkdir -p \"$(dirname " + q + ")\"; : > " + q + "; chmod 600 " + q + "; echo U39_XFER_INIT_OK";
        return ClusterContext.wrapExec(target, remote);
    }

    static String buildTransferUploadChunkCommand(Arm64BuildWorkflow.BuildNode target, String tmpPath, byte[] chunk) {
        requireWritableTargetPath(target, tmpPath);
        if (chunk == null || chunk.length == 0) {
            throw new IllegalArgumentException("上传分片不能为空");
        }
        if (chunk.length > TRANSFER_CHUNK_BYTES) {
            throw new IllegalArgumentException("上传分片超过上限: " + chunk.length);
        }
        String b64 = Base64.getEncoder().encodeToString(chunk);
        String q = FileGuard.shQuote(FileManagerOps.normalizePath(tmpPath));
        String remote = "set -e; printf '%s' " + FileGuard.shQuote(b64) + " | base64 -d >> " + q;
        return ClusterContext.wrapExec(target, remote);
    }

    static String buildTransferUploadCommitCommand(Arm64BuildWorkflow.BuildNode target,
                                                   String tmpPath, String destPath, String expectedSha256) {
        requireWritableTargetPath(target, tmpPath);
        requireWritableTargetPath(target, destPath);
        String sha = expectedSha256 == null ? "" : expectedSha256.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_SHA256.matcher(sha).matches()) {
            throw new IllegalArgumentException("无效的 SHA-256 校验值");
        }
        String qt = FileGuard.shQuote(FileManagerOps.normalizePath(tmpPath));
        String qd = FileGuard.shQuote(FileManagerOps.normalizePath(destPath));
        String remote = "set -e; got=$(sha256sum " + qt + " | cut -d' ' -f1); "
                + "if [ \"$got\" != " + FileGuard.shQuote(sha) + " ]; then rm -f " + qt + "; echo U39_XFER_SHA_FAIL; exit 1; fi; "
                + "mv -f " + qt + " " + qd + "; sync; echo U39_XFER_OK";
        return ClusterContext.wrapExec(target, remote);
    }

    static String buildTransferDownloadCommand(Arm64BuildWorkflow.BuildNode target, String path) {
        boolean remoteTarget = ClusterContext.isRemote(target);
        if (remoteTarget) {
            if (!LanClusterManager.isSafeRemotePath(path)) {
                throw new IllegalArgumentException("非法远端路径: " + path);
            }
        } else {
            String norm = FileManagerOps.normalizePath(path);
            if (norm.isEmpty() || !norm.startsWith("/")) {
                throw new IllegalArgumentException("非法文件路径: " + path);
            }
        }
        String q = FileGuard.shQuote(FileManagerOps.normalizePath(path));
        String remote = "p=" + q + "; "
                + "if [ ! -e \"$p\" ]; then echo U39_DL_ERR:not_found; exit 1; fi; "
                + "if [ -d \"$p\" ]; then echo U39_DL_ERR:is_dir; exit 1; fi; "
                + "if [ ! -r \"$p\" ]; then echo U39_DL_ERR:unreadable; exit 1; fi; "
                + "sz=$(stat -c '%s' \"$p\" 2>/dev/null || wc -c < \"$p\"); "
                + "if [ \"$sz\" -gt " + MAX_TRANSFER_BYTES + " ]; then echo U39_DL_ERR:too_large; exit 1; fi; "
                + "sha=$(sha256sum \"$p\" | cut -d' ' -f1); "
                + "echo \"U39_DL_META|$sz|$sha\"; "
                + "echo U39_DL_BEGIN; "
                + "base64 \"$p\"; "
                + "echo U39_DL_END";
        return ClusterContext.wrapExec(target, remote);
    }

    static TransferDownloadMeta parseTransferDownloadMeta(String line) {
        if (line == null) return null;
        String t = line.trim();
        if (!t.startsWith("U39_DL_META|")) return null;
        String[] p = t.split("\\|", 3);
        if (p.length < 3) return null;
        long sz = parseLongSafe(p[1].trim());
        String sha = p[2].trim().toLowerCase(Locale.ROOT);
        if (sz < 0 || !SAFE_SHA256.matcher(sha).matches()) return null;
        return new TransferDownloadMeta(sz, sha);
    }

    // =========================================================================
    // I. TMUX PERSISTENT SESSIONS
    // =========================================================================

    static String validateTmuxSessionName(String raw) {
        if (raw == null || raw.trim().isEmpty()) return DEFAULT_TMUX_SESSION;
        String s = raw.trim();
        if (".".equals(s) || "..".equals(s) || !SAFE_TMUX_SESSION.matcher(s).matches()) {
            throw new IllegalArgumentException("Tmux 会话名仅允许 1-32 位字母/数字/._-");
        }
        return s;
    }

    static String rawTmuxAttachOrCreateScript(String sessionName) {
        String s = validateTmuxSessionName(sessionName);
        String qs = FileGuard.shQuote(s);
        return "if command -v tmux >/dev/null 2>&1; then tmux new-session -A -s " + qs
                + "; else echo '[u39] 未检测到 tmux，已保持普通终端（可安装：sudo apt install -y tmux）'; fi";
    }

    static String rawTmuxListSessionsScript() {
        return "(tmux list-sessions 2>/dev/null || echo 'NO_TMUX_SESSIONS')";
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private static long parseLongSafe(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0L; }
    }
}
