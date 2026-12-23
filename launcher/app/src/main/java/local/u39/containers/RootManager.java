package local.u39.containers;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * v3.1: Multi-backend RootManager abstraction for U39 Linux.
 *
 * Strictly separates:
 * 1) Passive read-only inspection (NEVER invokes su, checks binary paths, init.svc.sudaemon, ro.adb.secure,
 *    and dual-root coexistence risks).
 * 2) Explicit user-triggered UID verification (verifies real "uid=0(" output rather than trusting file existence
 *    or exit code alone; cleanly distinguishes denied vs timeout vs missing binary).
 *
 * UML Alpine Linux continues to run under untrusted_app UID independently of Android host Root.
 */
final class RootManager {

    enum Backend {
        PHH_ROOT("PHH Root"),
        MAGISK("Magisk Root"),
        KERNELSU("KernelSU（预留）"),
        UNKNOWN_SU("其他 su 后端"),
        NONE("无 Root（纯沙箱）");

        final String label;
        Backend(String label) { this.label = label; }
    }

    enum RootStatus {
        VERIFIED_UID0("已验证 uid=0"),
        BINARY_FOUND_UNVERIFIED("已检测到（未提权验证）"),
        DAEMON_STOPPED("服务未运行"),
        DENIED("授权被拒绝（可恢复）"),
        TIMEOUT("授权超时（可重试）"),
        ABSENT("未检测到 Root");

        final String label;
        RootStatus(String label) { this.label = label; }
    }

    interface PathChecker {
        boolean existsFile(String path);
    }

    static final PathChecker DEFAULT_PATH_CHECKER = path -> {
        if (path == null || path.trim().isEmpty()) return false;
        File f = new File(path);
        return f.exists() && f.isFile();
    };

    static final List<String> DEFAULT_CANDIDATES = Collections.unmodifiableList(Arrays.asList(
            "/system/bin/phh-su",
            "/system/xbin/su",
            "/system/bin/su",
            "/sbin/su",
            "/vendor/bin/su"
    ));

    static final class RootSnapshot {
        final Backend primaryBackend;
        final String suBinary;
        final List<String> detectedCandidates;
        final String daemonState;
        final String adbSecure;
        final boolean adbSecureRisk;
        final boolean coexistenceWarning;
        final RootStatus status;
        final String verifiedUidLine;
        final String detail;
        final String recoveryHint;
        final long checkedAtMs;

        RootSnapshot(Backend primaryBackend, String suBinary, List<String> detectedCandidates,
                     String daemonState, String adbSecure, boolean adbSecureRisk,
                     boolean coexistenceWarning, RootStatus status, String verifiedUidLine,
                     String detail, String recoveryHint, long checkedAtMs) {
            this.primaryBackend = primaryBackend == null ? Backend.NONE : primaryBackend;
            this.suBinary = suBinary;
            this.detectedCandidates = detectedCandidates == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(detectedCandidates));
            this.daemonState = daemonState == null ? "" : daemonState;
            this.adbSecure = adbSecure == null ? "" : adbSecure;
            this.adbSecureRisk = adbSecureRisk;
            this.coexistenceWarning = coexistenceWarning;
            this.status = status == null ? RootStatus.ABSENT : status;
            this.verifiedUidLine = verifiedUidLine == null ? "" : verifiedUidLine;
            this.detail = detail == null ? "" : detail;
            this.recoveryHint = recoveryHint == null ? "" : recoveryHint;
            this.checkedAtMs = checkedAtMs;
        }
    }

    static Backend classifyBackend(String suPath, String hint) {
        String p = suPath == null ? "" : suPath.toLowerCase(Locale.ROOT);
        String h = hint == null ? "" : hint.toLowerCase(Locale.ROOT);
        if (p.isEmpty() && h.isEmpty()) return Backend.NONE;
        if (p.contains("phh-su") || h.contains("phh")) return Backend.PHH_ROOT;
        if (p.contains("magisk") || h.contains("magisk")) return Backend.MAGISK;
        if (p.contains("ksu") || p.contains("kernelsu") || h.contains("kernelsu") || h.contains("ksu")) {
            return Backend.KERNELSU;
        }
        if (!p.isEmpty()) return Backend.UNKNOWN_SU;
        return Backend.NONE;
    }

    static boolean hasAdbSecureWarning(String adbSecure) {
        return adbSecure != null && "0".equals(adbSecure.trim());
    }

    static List<String> detectAllCandidates(List<String> candidates, PathChecker checker) {
        List<String> found = new ArrayList<>();
        if (candidates == null) return found;
        PathChecker c = checker != null ? checker : DEFAULT_PATH_CHECKER;
        for (String path : candidates) {
            if (path == null || path.trim().isEmpty()) continue;
            if (c.existsFile(path) && !found.contains(path)) {
                found.add(path);
            }
        }
        return found;
    }

    /**
     * Strictly read-only inspection. Never executes any su binary.
     */
    static RootSnapshot inspectReadOnly(List<String> candidates,
                                        PathChecker checker,
                                        EnvironmentHub.CommandRunner runner,
                                        long nowMs) {
        List<String> found = detectAllCandidates(
                candidates != null ? candidates : DEFAULT_CANDIDATES,
                checker != null ? checker : DEFAULT_PATH_CHECKER);
        EnvironmentHub.CommandRunner r = runner != null ? runner : EnvironmentHub.DEFAULT_RUNNER;
        EnvironmentHub.CmdResult props = r.run(Arrays.asList("/system/bin/sh", "-c",
                "echo SUDAEMON=$(getprop init.svc.sudaemon 2>/dev/null || echo ''); "
                        + "echo ADB_SECURE=$(getprop ro.adb.secure 2>/dev/null || echo '')"),
                2500);
        String daemon = extractProp(props.output, "SUDAEMON=");
        String adbSecure = extractProp(props.output, "ADB_SECURE=");
        boolean adbRisk = hasAdbSecureWarning(adbSecure);

        if (found.isEmpty()) {
            String detail = "未在标准路径发现 su 可执行文件。UML Alpine Linux 仍可通过普通应用 UID 正常运行。";
            String hint = adbRisk
                    ? "检测到 ro.adb.secure=0（ADB 免授权），请仅连接可信电脑，不要开启无线 ADB。"
                    : "纯非 Root 沙箱模式，安全性最高。";
            return new RootSnapshot(Backend.NONE, null, found, daemon, adbSecure, adbRisk, false,
                    RootStatus.ABSENT, "", detail, hint, nowMs);
        }

        String primaryPath = found.get(0);
        Backend primary = classifyBackend(primaryPath, "");
        boolean coexistence = hasDistinctBackends(found);
        RootStatus status = (primary == Backend.PHH_ROOT && "stopped".equalsIgnoreCase(daemon))
                ? RootStatus.DAEMON_STOPPED
                : RootStatus.BINARY_FOUND_UNVERIFIED;

        StringBuilder detail = new StringBuilder();
        detail.append("主候选：").append(primaryPath).append("（").append(primary.label).append("）");
        if (!daemon.isEmpty()) {
            detail.append(" · sudaemon=").append(daemon);
        }
        if (coexistence) {
            detail.append(" · 发现多个 Root 候选：").append(String.join(", ", found));
        }

        String hint;
        if (status == RootStatus.DAEMON_STOPPED) {
            hint = "检测到 phh-su 文件，但 sudaemon 服务当前为 stopped；请确认系统 Superuser 服务状态。";
        } else if (coexistence) {
            hint = "检测到多个不同路径的 su（可能存在 PHH 与 Magisk 并存冲突风险），建议只保留单一主力 Root。";
        } else {
            hint = "默认不自动提权；如需确认实际授权与 uid=0，请手动点击「显式验证 Root UID」。";
        }

        return new RootSnapshot(primary, primaryPath, found, daemon, adbSecure, adbRisk, coexistence,
                status, "", detail.toString(), hint, nowMs);
    }

    /**
     * Explicit user-initiated read-only Root UID verification.
     * Only marks VERIFIED_UID0 if output genuinely contains "uid=0(".
     */
    static RootSnapshot verifyExplicit(RootSnapshot base,
                                       EnvironmentHub.CommandRunner runner,
                                       long nowMs) {
        if (base == null || base.suBinary == null || base.suBinary.trim().isEmpty()) {
            return new RootSnapshot(
                    Backend.NONE,
                    null,
                    base != null ? base.detectedCandidates : Collections.emptyList(),
                    base != null ? base.daemonState : "",
                    base != null ? base.adbSecure : "",
                    base != null && base.adbSecureRisk,
                    false,
                    RootStatus.ABSENT,
                    "",
                    "未检测到可用的 su 二进制文件。应用保持普通 UID 安全沙箱模式，不影响 UML Alpine Linux。",
                    "如需 Root 能力，请确认系统内置 PHH Root 是否启用。",
                    nowMs);
        }
        EnvironmentHub.CommandRunner r = runner != null ? runner : EnvironmentHub.DEFAULT_RUNNER;
        EnvironmentHub.CmdResult res = r.run(Arrays.asList(base.suBinary, "-c",
                "echo '=== Android Root 只读身份核验 ==='; id; getenforce 2>&1 || true"), 4000);

        if (res.timedOut) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.detectedCandidates,
                    base.daemonState, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                    RootStatus.TIMEOUT, "",
                    "Root 身份核验超时（可能等待授权弹窗未确认）。已安全中止并保持普通 UID 模式。",
                    "请在系统 Superuser 弹窗允许后重试；拒绝或忽略不影响 UML Alpine 运行。", nowMs);
        }
        if (res.permissionDenied || res.exitCode != 0) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.detectedCandidates,
                    base.daemonState, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                    RootStatus.DENIED, "",
                    "Root 授权被拒绝（exit=" + res.exitCode + "）：" + truncate(res.output, 160),
                    "已安全回退至普通应用 UID 模式（可恢复）；如需授权请在系统 Superuser 允许后重试。", nowMs);
        }

        String uidLine = extractUidLine(res.output);
        if (!uidLine.contains("uid=0(")) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.detectedCandidates,
                    base.daemonState, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                    RootStatus.DENIED, uidLine,
                    "命令返回 exit=0 但未取得 uid=0（实际输出：" + truncate(res.output, 140) + "）。",
                    "未把普通 shell 误判为 Root；请检查 su 授权策略或服务状态。", nowMs);
        }

        Backend refined = classifyBackend(base.suBinary, res.output);
        String detail = "实测输出：" + res.output + "\n（仅执行只读身份核验，未修改 SELinux 或任何系统分区）";
        String hint = base.coexistenceWarning
                ? "已确认 uid=0，但仍检测到多个 su 路径并存，建议排查双 Root 冲突风险。"
                : "已确认 " + refined.label + " 可用；日常仍遵循默认免 Root、按需调用原则。";
        return new RootSnapshot(refined, base.suBinary, base.detectedCandidates,
                base.daemonState, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                RootStatus.VERIFIED_UID0, uidLine, detail, hint, nowMs);
    }

    static String formatAdbWarning(RootSnapshot snap) {
        if (snap == null || !snap.adbSecureRisk) return "";
        return "安全提醒：检测到 ro.adb.secure=0（ADB 免授权直连且可能具备 Root）。请仅连接可信电脑，不要开启无线 ADB。";
    }

    private static boolean hasDistinctBackends(List<String> found) {
        if (found.size() < 2) return false;
        Backend first = classifyBackend(found.get(0), "");
        for (int i = 1; i < found.size(); i++) {
            if (classifyBackend(found.get(i), "") != first) return true;
        }
        return false;
    }

    private static String extractProp(String text, String prefix) {
        if (text == null) return "";
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (t.startsWith(prefix)) {
                return t.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static String extractUidLine(String text) {
        if (text == null) return "";
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (t.contains("uid=")) return t;
        }
        return "";
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
