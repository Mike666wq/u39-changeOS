package local.u39.containers;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v3.2: Unified multi-backend RootManager with strict identity parsing,
 * canonical path deduplication, explicit authorization lifecycle, TTL expiry,
 * out-of-order async guard, and zero silent su invocation.
 *
 * Strictly separates:
 * 1) Backend detection (read-only path + canonical symlink deduplication + daemon/prop checks).
 * 2) Identity verification (strict parsing of uid, euid, gid, egid — never substring matching).
 * 3) Authorization lifecycle (UNCHECKED -> BACKEND_FOUND -> AWAITING_AUTH -> VERIFIED / DENIED /
 *    TIMEOUT / SERVICE_UNAVAILABLE / IDENTITY_FAILED / RECENTLY_VERIFIED_STALE).
 *
 * UML guest root is strictly isolated inside the UML VM and is NEVER conflated with Android Host Root.
 */
final class RootManager {

    static final long DEFAULT_VERIFICATION_TTL_MS = 10L * 60L * 1000L; // 10 minutes
    private static final int MAX_DIAG_LOGS = 40;

    enum Backend {
        PHH_ROOT("PHH Root", "me.phh.superuser"),
        MAGISK("Magisk", "com.topjohnwu.magisk"),
        KERNELSU("KernelSU", "me.weishu.kernelsu"),
        UNKNOWN_SU("未知 su 后端", ""),
        NONE("无 Root（纯沙箱）", "");

        final String label;
        final String managerPackage;

        Backend(String label, String managerPackage) {
            this.label = label;
            this.managerPackage = managerPackage;
        }
    }

    /**
     * Explicit identity verification outcome, strictly separated from backend detection.
     */
    enum IdentityStatus {
        FULL_ROOT("完整 Root (uid=0, euid=0)"),
        PARTIAL_PRIVILEGE("部分特权（非完整 Root）"),
        NON_ROOT("非 Root 身份"),
        UNPARSEABLE("身份格式异常"),
        EMPTY("空输出"),
        FAILED_EXIT("命令执行失败"),
        DENIED("授权被拒绝"),
        TIMEOUT("授权超时"),
        NOT_VERIFIED("未验证");

        final String label;
        IdentityStatus(String label) { this.label = label; }
    }

    /**
     * Unified Root authorization lifecycle state (v3.2).
     */
    enum AuthLifecycleState {
        UNCHECKED("未检测"),
        BACKEND_FOUND("已发现后端（未验证）"),
        AWAITING_AUTH("等待用户授权"),
        VERIFIED("当前已验证"),
        RECENTLY_VERIFIED_STALE("最近验证成功（已过期，需重验）"),
        DENIED("已拒绝"),
        TIMEOUT("已超时"),
        SERVICE_UNAVAILABLE("服务不可用"),
        IDENTITY_FAILED("身份验证失败"),
        ABSENT("未安装 Root");

        final String label;
        AuthLifecycleState(String label) { this.label = label; }
    }

    /**
     * Backward-compatible status alias kept for concise badge/summary mapping.
     */
    enum RootStatus {
        VERIFIED_UID0("当前已验证 (uid=0/euid=0)"),
        RECENTLY_VERIFIED_STALE("最近验证成功（需重验）"),
        BINARY_FOUND_UNVERIFIED("已发现后端（未验证）"),
        AWAITING_AUTH("等待用户授权"),
        DAEMON_STOPPED("服务不可用"),
        DENIED("已拒绝（可恢复）"),
        TIMEOUT("已超时（可重试）"),
        IDENTITY_FAILED("身份验证失败"),
        ABSENT("未安装 Root");

        final String label;
        RootStatus(String label) { this.label = label; }
    }

    interface PathChecker {
        boolean existsFile(String path);

        default String canonicalPath(String path) {
            if (path == null) return "";
            try {
                return new File(path).getCanonicalPath();
            } catch (IOException e) {
                return path;
            }
        }
    }

    static final PathChecker DEFAULT_PATH_CHECKER = new PathChecker() {
        @Override
        public boolean existsFile(String path) {
            if (path == null || path.trim().isEmpty()) return false;
            File f = new File(path);
            return f.exists() && f.isFile();
        }

        @Override
        public String canonicalPath(String path) {
            if (path == null) return "";
            try {
                return new File(path).getCanonicalPath();
            } catch (IOException e) {
                return path;
            }
        }
    };

    static final List<String> DEFAULT_CANDIDATES = Collections.unmodifiableList(Arrays.asList(
            "/system/bin/phh-su",
            "/system/xbin/su",
            "/system/bin/su",
            "/sbin/su",
            "/vendor/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/magisk/magisk"
    ));

    static final class BackendCandidate {
        final Backend backend;
        final String path;
        final String canonicalPath;
        final List<String> aliasPaths;
        final String version;

        BackendCandidate(Backend backend, String path, String canonicalPath,
                         List<String> aliasPaths, String version) {
            this.backend = backend == null ? Backend.NONE : backend;
            this.path = path == null ? "" : path;
            this.canonicalPath = (canonicalPath == null || canonicalPath.trim().isEmpty()) ? this.path : canonicalPath;
            this.aliasPaths = aliasPaths == null
                    ? Collections.singletonList(this.path)
                    : Collections.unmodifiableList(new ArrayList<>(aliasPaths));
            this.version = version == null ? "" : version.trim();
        }
    }

    static final class IdentityInfo {
        final IdentityStatus status;
        final Integer uid;
        final String uidName;
        final Integer euid;
        final String euidName;
        final Integer gid;
        final String gidName;
        final Integer egid;
        final String egidName;
        final String rawLine;
        final int exitCode;
        final String reason;

        IdentityInfo(IdentityStatus status, Integer uid, String uidName,
                     Integer euid, String euidName, Integer gid, String gidName,
                     Integer egid, String egidName, String rawLine, int exitCode, String reason) {
            this.status = status == null ? IdentityStatus.NOT_VERIFIED : status;
            this.uid = uid;
            this.uidName = uidName == null ? "" : uidName;
            this.euid = euid;
            this.euidName = euidName == null ? "" : euidName;
            this.gid = gid;
            this.gidName = gidName == null ? "" : gidName;
            this.egid = egid;
            this.egidName = egidName == null ? "" : egidName;
            this.rawLine = rawLine == null ? "" : rawLine;
            this.exitCode = exitCode;
            this.reason = reason == null ? "" : reason;
        }

        static IdentityInfo notVerified() {
            return new IdentityInfo(IdentityStatus.NOT_VERIFIED, null, "", null, "",
                    null, "", null, "", "", 0, "尚未执行显式 Root 身份验证");
        }

        boolean isFullRoot() {
            return status == IdentityStatus.FULL_ROOT
                    && uid != null && uid == 0
                    && euid != null && euid == 0;
        }

        String formatSummary() {
            if (status == IdentityStatus.NOT_VERIFIED) return "尚未验证";
            if (uid == null && euid == null) {
                return status.label + (reason.isEmpty() ? "" : "（" + reason + "）");
            }
            StringBuilder sb = new StringBuilder();
            if (uid != null) {
                sb.append("uid=").append(uid);
                if (!uidName.isEmpty()) sb.append("(").append(uidName).append(")");
            } else {
                sb.append("uid=未知");
            }
            sb.append(" euid=");
            if (euid != null) {
                sb.append(euid);
                if (!euidName.isEmpty()) sb.append("(").append(euidName).append(")");
            } else {
                sb.append("未知");
            }
            if (gid != null) {
                sb.append(" gid=").append(gid);
                if (!gidName.isEmpty()) sb.append("(").append(gidName).append(")");
            }
            if (egid != null && !egid.equals(gid)) {
                sb.append(" egid=").append(egid);
                if (!egidName.isEmpty()) sb.append("(").append(egidName).append(")");
            }
            return sb.toString();
        }
    }

    static final class RootSnapshot {
        final Backend primaryBackend;
        final String suBinary;
        final String canonicalSuPath;
        final String backendVersion;
        final List<String> detectedCandidates;
        final List<BackendCandidate> backendCandidates;
        final String daemonState;
        final String selinuxMode;
        final String adbSecure;
        final boolean adbSecureRisk;
        final boolean coexistenceWarning;
        final AuthLifecycleState lifecycleState;
        final RootStatus status;
        final IdentityInfo identity;
        final String verifiedUidLine;
        final String detail;
        final String recoveryHint;
        final long checkedAtMs;
        final long lastVerifiedAtMs;
        final boolean verifiedInCurrentSession;

        RootSnapshot(Backend primaryBackend, String suBinary, String canonicalSuPath,
                     String backendVersion, List<String> detectedCandidates,
                     List<BackendCandidate> backendCandidates,
                     String daemonState, String selinuxMode, String adbSecure, boolean adbSecureRisk,
                     boolean coexistenceWarning, AuthLifecycleState lifecycleState, RootStatus status,
                     IdentityInfo identity, String verifiedUidLine,
                     String detail, String recoveryHint, long checkedAtMs,
                     long lastVerifiedAtMs, boolean verifiedInCurrentSession) {
            this.primaryBackend = primaryBackend == null ? Backend.NONE : primaryBackend;
            this.suBinary = suBinary;
            this.canonicalSuPath = canonicalSuPath == null ? (suBinary == null ? "" : suBinary) : canonicalSuPath;
            this.backendVersion = backendVersion == null ? "" : backendVersion;
            this.detectedCandidates = detectedCandidates == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(detectedCandidates));
            this.backendCandidates = backendCandidates == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(backendCandidates));
            this.daemonState = daemonState == null ? "" : daemonState;
            this.selinuxMode = selinuxMode == null ? "" : selinuxMode;
            this.adbSecure = adbSecure == null ? "" : adbSecure;
            this.adbSecureRisk = adbSecureRisk;
            this.coexistenceWarning = coexistenceWarning;
            this.lifecycleState = lifecycleState == null ? AuthLifecycleState.UNCHECKED : lifecycleState;
            this.status = status == null ? mapToRootStatus(this.lifecycleState) : status;
            this.identity = identity == null ? IdentityInfo.notVerified() : identity;
            this.verifiedUidLine = verifiedUidLine == null ? "" : verifiedUidLine;
            this.detail = detail == null ? "" : detail;
            this.recoveryHint = recoveryHint == null ? "" : recoveryHint;
            this.checkedAtMs = checkedAtMs;
            this.lastVerifiedAtMs = lastVerifiedAtMs;
            this.verifiedInCurrentSession = verifiedInCurrentSession;
        }

        /**
         * Compatibility constructor for callers migrating from v3.1.
         */
        RootSnapshot(Backend primaryBackend, String suBinary, List<String> detectedCandidates,
                     String daemonState, String adbSecure, boolean adbSecureRisk,
                     boolean coexistenceWarning, RootStatus status, String verifiedUidLine,
                     String detail, String recoveryHint, long checkedAtMs) {
            this(primaryBackend, suBinary, suBinary, "", detectedCandidates,
                    Collections.emptyList(), daemonState, "", adbSecure, adbSecureRisk,
                    coexistenceWarning, mapToLifecycle(status), status,
                    IdentityInfo.notVerified(), verifiedUidLine, detail, recoveryHint,
                    checkedAtMs, status == RootStatus.VERIFIED_UID0 ? checkedAtMs : 0L,
                    status == RootStatus.VERIFIED_UID0);
        }

        RootSnapshot withLifecycle(AuthLifecycleState newLifecycle, String newDetail, String newHint, long nowMs) {
            return new RootSnapshot(
                    primaryBackend, suBinary, canonicalSuPath, backendVersion,
                    detectedCandidates, backendCandidates, daemonState, selinuxMode,
                    adbSecure, adbSecureRisk, coexistenceWarning,
                    newLifecycle, mapToRootStatus(newLifecycle),
                    identity, verifiedUidLine,
                    newDetail != null ? newDetail : detail,
                    newHint != null ? newHint : recoveryHint,
                    nowMs, lastVerifiedAtMs,
                    newLifecycle == AuthLifecycleState.VERIFIED && verifiedInCurrentSession);
        }
    }

    /**
     * Stateful lifecycle controller (shared between EnvironmentUi & RootManagerUi, and fully unit-testable).
     * Enforces monotonic request ordering (prevents out-of-order async overwrite), user-denial respect,
     * TTL expiry, app-restart re-verification, and redacted diagnostic logging.
     */
    static final class StateController {
        private final AtomicLong seqGen = new AtomicLong(0);
        private final long ttlMs;
        private long lastAppliedSeq = 0;
        private RootSnapshot current;
        private Backend preferredBackend;
        private final Set<Backend> userDeniedBackends = new HashSet<>();
        private long persistedLastVerifiedAtMs = 0L;
        private final List<String> diagLogs = new ArrayList<>();

        StateController() {
            this(DEFAULT_VERIFICATION_TTL_MS);
        }

        StateController(long ttlMs) {
            this.ttlMs = ttlMs > 0 ? ttlMs : DEFAULT_VERIFICATION_TTL_MS;
        }

        synchronized void loadPersistedLastVerified(long tsMs) {
            if (tsMs > 0) {
                this.persistedLastVerifiedAtMs = tsMs;
                appendLog(tsMs, "载入上次保存的验证时间（应用重启后不会直接视为当前已验证）");
            }
        }

        synchronized long getPersistedLastVerifiedAtMs() {
            return persistedLastVerifiedAtMs;
        }

        long nextRequestSeq() {
            return seqGen.incrementAndGet();
        }

        synchronized RootSnapshot getCurrent() {
            return current;
        }

        synchronized Backend getPreferredBackend() {
            return preferredBackend;
        }

        synchronized boolean isUserDenied(Backend backend) {
            return backend != null && userDeniedBackends.contains(backend);
        }

        /**
         * User explicitly selects an installed backend. Clears cached verified state if backend changes.
         */
        synchronized boolean selectBackend(Backend target, long nowMs) {
            if (target == null || target == Backend.NONE) return false;
            if (current != null && !current.backendCandidates.isEmpty()) {
                boolean installed = false;
                for (BackendCandidate c : current.backendCandidates) {
                    if (c.backend == target) {
                        installed = true;
                        break;
                    }
                }
                if (!installed) return false;
            }
            if (this.preferredBackend != target) {
                this.preferredBackend = target;
                appendLog(nowMs, "用户切换目标 Root 后端为：" + target.label);
                if (current != null && current.primaryBackend != target) {
                    current = null; // Force clean re-evaluation on next read-only refresh
                }
            }
            return true;
        }

        /**
         * Returns false whenever user explicitly denied the active backend:
         * callers MUST NOT auto-fallback to another backend to bypass user refusal.
         */
        synchronized boolean canAutoFallbackToOtherBackend() {
            return userDeniedBackends.isEmpty();
        }

        synchronized boolean markAwaitingAuth(long seq, long nowMs) {
            if (seq < lastAppliedSeq) return false;
            lastAppliedSeq = seq;
            if (current != null) {
                current = current.withLifecycle(
                        AuthLifecycleState.AWAITING_AUTH,
                        "正在等待用户确认 Root 授权与身份核验…",
                        "如系统弹出 Superuser 授权窗，请手动允许或拒绝。",
                        nowMs);
            }
            appendLog(nowMs, "发起显式 Root 验证（seq=" + seq + "）");
            return true;
        }

        synchronized boolean applyReadOnly(long seq, RootSnapshot freshReadOnly, long nowMs) {
            if (freshReadOnly == null || seq < lastAppliedSeq) {
                appendLog(nowMs, "忽略过期只读探测结果（seq=" + seq + " < " + lastAppliedSeq + "）");
                return false;
            }
            lastAppliedSeq = seq;
            RootSnapshot reconciled = reconcileReadOnly(current, freshReadOnly, nowMs, ttlMs, persistedLastVerifiedAtMs);
            this.current = reconciled;
            appendLog(nowMs, "只读探测完成：后端=" + reconciled.primaryBackend.label
                    + " 状态=" + reconciled.lifecycleState.label
                    + " daemon=" + (reconciled.daemonState.isEmpty() ? "N/A" : reconciled.daemonState));
            return true;
        }

        synchronized boolean applyExplicitVerification(long seq, RootSnapshot verified, long nowMs) {
            if (verified == null || seq < lastAppliedSeq) {
                appendLog(nowMs, "忽略过期显式验证结果（seq=" + seq + " < " + lastAppliedSeq + "）");
                return false;
            }
            lastAppliedSeq = seq;
            if (verified.lifecycleState == AuthLifecycleState.VERIFIED) {
                userDeniedBackends.remove(verified.primaryBackend);
                persistedLastVerifiedAtMs = verified.lastVerifiedAtMs > 0 ? verified.lastVerifiedAtMs : nowMs;
            } else if (verified.lifecycleState == AuthLifecycleState.DENIED) {
                userDeniedBackends.add(verified.primaryBackend);
            }
            // Carry forward persisted lastVerifiedAtMs if this explicit check failed/timed out/denied
            long effectiveLastVerified = verified.lifecycleState == AuthLifecycleState.VERIFIED
                    ? persistedLastVerifiedAtMs
                    : Math.max(verified.lastVerifiedAtMs, persistedLastVerifiedAtMs);
            this.current = new RootSnapshot(
                    verified.primaryBackend, verified.suBinary, verified.canonicalSuPath, verified.backendVersion,
                    verified.detectedCandidates, verified.backendCandidates,
                    verified.daemonState, verified.selinuxMode, verified.adbSecure, verified.adbSecureRisk,
                    verified.coexistenceWarning, verified.lifecycleState, verified.status,
                    verified.identity, verified.verifiedUidLine, verified.detail, verified.recoveryHint,
                    verified.checkedAtMs, effectiveLastVerified,
                    verified.lifecycleState == AuthLifecycleState.VERIFIED);
            appendLog(nowMs, "显式验证结果：后端=" + verified.primaryBackend.label
                    + " 状态=" + verified.lifecycleState.label
                    + " 身份=" + verified.identity.status.label);
            return true;
        }

        synchronized void clearSavedVerification(long nowMs) {
            lastAppliedSeq = seqGen.incrementAndGet();
            persistedLastVerifiedAtMs = 0L;
            userDeniedBackends.clear();
            preferredBackend = null;
            if (current != null && current.primaryBackend != Backend.NONE) {
                AuthLifecycleState resetState = "stopped".equalsIgnoreCase(current.daemonState)
                        && current.primaryBackend == Backend.PHH_ROOT
                        ? AuthLifecycleState.SERVICE_UNAVAILABLE
                        : AuthLifecycleState.BACKEND_FOUND;
                current = new RootSnapshot(
                        current.primaryBackend, current.suBinary, current.canonicalSuPath, current.backendVersion,
                        current.detectedCandidates, current.backendCandidates,
                        current.daemonState, current.selinuxMode, current.adbSecure, current.adbSecureRisk,
                        current.coexistenceWarning, resetState, mapToRootStatus(resetState),
                        IdentityInfo.notVerified(), "",
                        "已清除本应用保存的 Root 验证状态与拒绝记录。",
                        "如需确认当前授权状态，请手动点击「显式验证 Root」。",
                        nowMs, 0L, false);
            } else {
                current = null;
            }
            appendLog(nowMs, "用户清除了本应用保存的 Root 验证状态");
        }

        synchronized String getRedactedDiagLog() {
            if (diagLogs.isEmpty()) return "暂无 Root 诊断记录。";
            StringBuilder sb = new StringBuilder();
            for (String line : diagLogs) {
                sb.append(line).append('\n');
            }
            return sb.toString().trim();
        }

        private void appendLog(long tsMs, String msg) {
            String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(tsMs > 0 ? tsMs : System.currentTimeMillis()));
            String clean = redactSensitive(msg);
            diagLogs.add("[" + ts + "] " + clean);
            while (diagLogs.size() > MAX_DIAG_LOGS) {
                diagLogs.remove(0);
            }
        }
    }

    // Strict token pattern for `id` output lines:
    // Accepts only valid POSIX/Android `id` fields: uid=..., euid=..., gid=..., egid=..., groups=..., context=...
    private static final Pattern STRICT_ID_LINE_PATTERN = Pattern.compile(
            "^(?:(?:uid|euid|gid|egid)=\\d+(?:\\([^()\\s]*\\))?|groups=\\d+(?:\\([^()\\s]*\\))?(?:,\\d+(?:\\([^()\\s]*\\))?)*|context=\\S+)"
                    + "(?:\\s+(?:(?:uid|euid|gid|egid)=\\d+(?:\\([^()\\s]*\\))?|groups=\\d+(?:\\([^()\\s]*\\))?(?:,\\d+(?:\\([^()\\s]*\\))?)*|context=\\S+))*$");

    private static final Pattern ID_FIELD_PATTERN = Pattern.compile(
            "(?:^|\\s)(uid|euid|gid|egid)=(\\d+)(?:\\(([^()\\s]*)\\))?");

    /**
     * Strictly parses command output from `id` (or our structured probe).
     * Never accepts arbitrary text containing "uid=0(" as Root.
     * Distinguishes real uid, effective euid, real gid, effective egid,
     * empty output, non-zero exit code, permission denied, timeout, and malformed/ambiguous multi-line output.
     */
    static IdentityInfo parseIdentityOutput(int exitCode, boolean timedOut, boolean permissionDenied, String rawOutput) {
        if (timedOut) {
            return new IdentityInfo(IdentityStatus.TIMEOUT, null, "", null, "", null, "", null, "",
                    "", exitCode, "身份探测超时（可能等待授权弹窗未确认）");
        }
        if (permissionDenied) {
            return new IdentityInfo(IdentityStatus.DENIED, null, "", null, "", null, "", null, "",
                    "", exitCode, "Root 授权被拒绝");
        }
        if (exitCode != 0) {
            return new IdentityInfo(IdentityStatus.FAILED_EXIT, null, "", null, "", null, "", null, "",
                    "", exitCode, "命令非零退出（exit=" + exitCode + "）");
        }
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return new IdentityInfo(IdentityStatus.EMPTY, null, "", null, "", null, "", null, "",
                    "", exitCode, "命令输出为空");
        }

        // Check for our structured explicit probe markers first (U39_ID_LINE=...)
        List<String> candidateIdLines = new ArrayList<>();
        String[] lines = rawOutput.split("\\r?\\n");
        boolean hasStructuredMarker = false;
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("U39_ID_LINE=")) {
                hasStructuredMarker = true;
                String payload = t.substring("U39_ID_LINE=".length()).trim();
                if (!payload.isEmpty() && STRICT_ID_LINE_PATTERN.matcher(payload).matches()) {
                    candidateIdLines.add(payload);
                } else {
                    return new IdentityInfo(IdentityStatus.UNPARSEABLE, null, "", null, "", null, "", null, "",
                            payload, exitCode, "结构化身份输出格式异常");
                }
            }
        }

        if (!hasStructuredMarker) {
            for (String line : lines) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (STRICT_ID_LINE_PATTERN.matcher(t).matches()) {
                    // Must contain at least uid= or euid=
                    if (t.contains("uid=") || t.contains("euid=")) {
                        candidateIdLines.add(t);
                    }
                }
            }
        }

        if (candidateIdLines.isEmpty()) {
            return new IdentityInfo(IdentityStatus.UNPARSEABLE, null, "", null, "", null, "", null, "",
                    truncate(rawOutput.trim(), 120), exitCode, "输出不包含合法的 id 身份行（拒绝子串误判）");
        }
        if (candidateIdLines.size() > 1) {
            // Multiple identity lines in output: reject if they are not identical
            String first = candidateIdLines.get(0);
            for (int i = 1; i < candidateIdLines.size(); i++) {
                if (!first.equals(candidateIdLines.get(i))) {
                    return new IdentityInfo(IdentityStatus.UNPARSEABLE, null, "", null, "", null, "", null, "",
                            first, exitCode, "多行输出包含相互冲突的身份记录，拒绝判定为 Root");
                }
            }
        }

        String idLine = candidateIdLines.get(0);
        Integer uid = null, euid = null, gid = null, egid = null;
        String uidName = "", euidName = "", gidName = "", egidName = "";

        Matcher m = ID_FIELD_PATTERN.matcher(idLine);
        while (m.find()) {
            String key = m.group(1);
            int val;
            try {
                val = Integer.parseInt(m.group(2));
            } catch (NumberFormatException e) {
                return new IdentityInfo(IdentityStatus.UNPARSEABLE, null, "", null, "", null, "", null, "",
                        idLine, exitCode, "UID/GID 数值解析失败");
            }
            String name = m.group(3) == null ? "" : m.group(3);
            if ("uid".equals(key)) {
                uid = val;
                uidName = name;
            } else if ("euid".equals(key)) {
                euid = val;
                euidName = name;
            } else if ("gid".equals(key)) {
                gid = val;
                gidName = name;
            } else if ("egid".equals(key)) {
                egid = val;
                egidName = name;
            }
        }

        // Case 1: Only euid=... without real uid=... -> cannot confirm real UID is 0 -> PARTIAL_PRIVILEGE or NON_ROOT
        if (uid == null && euid != null) {
            IdentityStatus st = (euid == 0) ? IdentityStatus.PARTIAL_PRIVILEGE : IdentityStatus.NON_ROOT;
            String reason = (euid == 0)
                    ? "仅检测到有效 euid=0，缺少真实 uid，不能判定为完整 Root"
                    : "仅检测到非 Root 的 euid=" + euid;
            return new IdentityInfo(st, null, "", euid, euidName, gid, gidName, egid, egidName,
                    idLine, exitCode, reason);
        }
        if (uid == null) {
            return new IdentityInfo(IdentityStatus.UNPARSEABLE, null, "", null, "", gid, gidName, egid, egidName,
                    idLine, exitCode, "缺少 uid 字段");
        }

        // Per POSIX/toybox `id`: when euid is omitted, effective UID equals real UID.
        int effectiveUid = (euid != null) ? euid : uid;
        String effectiveUidName = (euid != null) ? euidName : uidName;
        Integer effectiveGid = (egid != null) ? egid : gid;
        String effectiveGidName = (egid != null) ? egidName : gidName;

        // Also cross-check structured U39_RU / U39_EU markers if present
        Integer markerRu = parseIntMarker(rawOutput, "U39_RU=");
        Integer markerEu = parseIntMarker(rawOutput, "U39_EU=");
        if (markerRu != null && !markerRu.equals(uid)) {
            return new IdentityInfo(IdentityStatus.UNPARSEABLE, uid, uidName, effectiveUid, effectiveUidName,
                    gid, gidName, effectiveGid, effectiveGidName, idLine, exitCode,
                    "id 与 id -ru 输出不一致（" + uid + " vs " + markerRu + "）");
        }
        if (markerEu != null && !markerEu.equals(effectiveUid)) {
            return new IdentityInfo(IdentityStatus.UNPARSEABLE, uid, uidName, effectiveUid, effectiveUidName,
                    gid, gidName, effectiveGid, effectiveGidName, idLine, exitCode,
                    "id 与 id -u 输出不一致（" + effectiveUid + " vs " + markerEu + "）");
        }

        if (uid == 0 && effectiveUid == 0) {
            return new IdentityInfo(IdentityStatus.FULL_ROOT, uid, uidName, effectiveUid, effectiveUidName,
                    gid, gidName, effectiveGid, effectiveGidName, idLine, exitCode,
                    "真实 UID=0 且有效 EUID=0");
        }
        if (uid == 0 || effectiveUid == 0) {
            return new IdentityInfo(IdentityStatus.PARTIAL_PRIVILEGE, uid, uidName, effectiveUid, effectiveUidName,
                    gid, gidName, effectiveGid, effectiveGidName, idLine, exitCode,
                    "真实 UID=" + uid + " 与有效 EUID=" + effectiveUid + " 不一致（部分特权，非完整 Root）");
        }
        return new IdentityInfo(IdentityStatus.NON_ROOT, uid, uidName, effectiveUid, effectiveUidName,
                gid, gidName, effectiveGid, effectiveGidName, idLine, exitCode,
                "普通非 Root 身份（uid=" + uid + ", euid=" + effectiveUid + "）");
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
     * Deduplicates candidate SU paths by their canonical path (resolving symlinks)
     * so multiple symlinks to the same binary are NOT misreported as a multi-backend conflict.
     */
    static List<BackendCandidate> detectDeduplicatedBackends(List<String> candidates,
                                                             PathChecker checker,
                                                             Map<Backend, String> knownVersions) {
        List<String> rawFound = detectAllCandidates(candidates, checker);
        PathChecker c = checker != null ? checker : DEFAULT_PATH_CHECKER;
        Map<String, List<String>> byCanonical = new LinkedHashMap<>();
        for (String path : rawFound) {
            String canon = c.canonicalPath(path);
            if (canon == null || canon.trim().isEmpty()) canon = path;
            List<String> aliases = byCanonical.get(canon);
            if (aliases == null) {
                aliases = new ArrayList<>();
                byCanonical.put(canon, aliases);
            }
            if (!aliases.contains(path)) aliases.add(path);
        }

        List<BackendCandidate> result = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byCanonical.entrySet()) {
            String canon = entry.getKey();
            List<String> aliases = entry.getValue();
            String displayPath = aliases.get(0);
            // Prefer classification from canonical path first, then aliases
            Backend b = classifyBackend(canon, "");
            if (b == Backend.UNKNOWN_SU) {
                for (String a : aliases) {
                    Backend ab = classifyBackend(a, "");
                    if (ab != Backend.UNKNOWN_SU && ab != Backend.NONE) {
                        b = ab;
                        displayPath = a;
                        break;
                    }
                }
            }
            String ver = knownVersions != null ? knownVersions.getOrDefault(b, "") : "";
            result.add(new BackendCandidate(b, displayPath, canon, aliases, ver));
        }
        return result;
    }

    /**
     * Strictly read-only inspection. NEVER executes any su binary.
     */
    static RootSnapshot inspectReadOnly(List<String> candidates,
                                        PathChecker checker,
                                        EnvironmentHub.CommandRunner runner,
                                        long nowMs) {
        return inspectReadOnly(candidates, checker, runner, null, nowMs);
    }

    static RootSnapshot inspectReadOnly(List<String> candidates,
                                        PathChecker checker,
                                        EnvironmentHub.CommandRunner runner,
                                        Backend preferredBackend,
                                        long nowMs) {
        List<String> candList = candidates != null ? candidates : DEFAULT_CANDIDATES;
        PathChecker pathChecker = checker != null ? checker : DEFAULT_PATH_CHECKER;
        EnvironmentHub.CommandRunner r = runner != null ? runner : EnvironmentHub.DEFAULT_RUNNER;

        // Read-only system property + non-elevating version check (NEVER invokes su!)
        EnvironmentHub.CmdResult props = r.run(Arrays.asList("/system/bin/sh", "-c",
                "echo SUDAEMON=$(getprop init.svc.sudaemon 2>/dev/null || echo ''); "
                        + "echo ADB_SECURE=$(getprop ro.adb.secure 2>/dev/null || echo ''); "
                        + "echo SELINUX=$(getenforce 2>/dev/null || echo Enforcing/Restricted); "
                        + "if [ -x /sbin/magisk ]; then echo MAGISK_VER=$(/sbin/magisk -v 2>/dev/null || echo ''); "
                        + "elif [ -x /system/bin/magisk ]; then echo MAGISK_VER=$(/system/bin/magisk -v 2>/dev/null || echo ''); fi; "
                        + "if [ -x /data/adb/ksud ]; then echo KSU_VER=$(/data/adb/ksud -V 2>/dev/null || echo ''); fi"),
                2500);
        String daemon = extractProp(props.output, "SUDAEMON=");
        String adbSecure = extractProp(props.output, "ADB_SECURE=");
        String selinux = extractProp(props.output, "SELINUX=");
        String magiskVer = extractProp(props.output, "MAGISK_VER=");
        String ksuVer = extractProp(props.output, "KSU_VER=");
        boolean adbRisk = hasAdbSecureWarning(adbSecure);

        Map<Backend, String> versions = new HashMap<>();
        if (!magiskVer.isEmpty()) versions.put(Backend.MAGISK, magiskVer);
        if (!ksuVer.isEmpty()) versions.put(Backend.KERNELSU, ksuVer);

        List<BackendCandidate> deduped = detectDeduplicatedBackends(candList, pathChecker, versions);
        List<String> foundPaths = new ArrayList<>();
        for (BackendCandidate bc : deduped) foundPaths.add(bc.path);

        if (deduped.isEmpty()) {
            String detail = "未在标准路径发现 su 可执行文件。普通 Android 终端与 UML Alpine Linux 均不受影响，可正常运行。";
            String hint = adbRisk
                    ? "检测到 ro.adb.secure=0（ADB 免授权），请仅连接可信电脑，不要开启无线 ADB。"
                    : "当前为纯非 Root 沙箱模式，安全性最高。";
            return new RootSnapshot(Backend.NONE, null, "", "", foundPaths, deduped,
                    daemon, selinux, adbSecure, adbRisk, false,
                    AuthLifecycleState.ABSENT, RootStatus.ABSENT,
                    IdentityInfo.notVerified(), "", detail, hint, nowMs, 0L, false);
        }

        // Select preferred backend if actually installed, otherwise first detected
        BackendCandidate primaryCand = deduped.get(0);
        if (preferredBackend != null && preferredBackend != Backend.NONE) {
            for (BackendCandidate bc : deduped) {
                if (bc.backend == preferredBackend) {
                    primaryCand = bc;
                    break;
                }
            }
        }

        boolean coexistence = hasDistinctRealBackends(deduped);
        boolean phhDaemonStopped = (primaryCand.backend == Backend.PHH_ROOT
                && ("stopped".equalsIgnoreCase(daemon) || "restarting".equalsIgnoreCase(daemon)));
        AuthLifecycleState lifecycle = phhDaemonStopped
                ? AuthLifecycleState.SERVICE_UNAVAILABLE
                : AuthLifecycleState.BACKEND_FOUND;

        StringBuilder detail = new StringBuilder();
        detail.append("当前后端：").append(primaryCand.backend.label)
                .append(" · 路径：").append(primaryCand.path);
        if (!primaryCand.canonicalPath.equals(primaryCand.path)) {
            detail.append(" → ").append(primaryCand.canonicalPath);
        }
        if (!primaryCand.version.isEmpty()) {
            detail.append(" · 版本：").append(primaryCand.version);
        }
        if (!daemon.isEmpty()) {
            detail.append(" · sudaemon=").append(daemon);
        }
        if (coexistence) {
            detail.append(" · 检测到多个不同实现共存（").append(deduped.size()).append(" 个）");
        }

        String hint;
        if (lifecycle == AuthLifecycleState.SERVICE_UNAVAILABLE) {
            hint = "检测到 phh-su 二进制，但 sudaemon 服务当前为 " + daemon + "；Root 服务不可用，请检查系统 Superuser 服务状态。";
        } else if (coexistence) {
            hint = "检测到多个不同实现的 Root 后端并存（已排除同路径符号链接），可能引发授权冲突，建议只保留单一主力 Root。";
        } else {
            hint = "已发现后端但默认不静默提权；如需确认实际授权与 uid=0/euid=0，请手动点击「显式验证 Root」。";
        }

        return new RootSnapshot(primaryCand.backend, primaryCand.path, primaryCand.canonicalPath,
                primaryCand.version, foundPaths, deduped,
                daemon, selinux, adbSecure, adbRisk, coexistence,
                lifecycle, mapToRootStatus(lifecycle),
                IdentityInfo.notVerified(), "", detail.toString(), hint, nowMs, 0L, false);
    }

    /**
     * Reconciles a previous snapshot with a fresh read-only probe.
     * Strictly invalidates cached verification when:
     * - Backend changed
     * - SU binary disappeared or path changed
     * - PHH daemon stopped (SERVICE_UNAVAILABLE)
     * - Verification TTL expired (transitions to RECENTLY_VERIFIED_STALE)
     * - Fresh process restart (verifiedInCurrentSession == false)
     */
    static RootSnapshot reconcileReadOnly(RootSnapshot prev,
                                          RootSnapshot freshReadOnly,
                                          long nowMs,
                                          long ttlMs,
                                          long persistedLastVerifiedAtMs) {
        if (freshReadOnly == null) return prev;
        long effectiveLastVerified = Math.max(
                prev != null ? prev.lastVerifiedAtMs : 0L,
                persistedLastVerifiedAtMs);

        // 1. SU disappeared / no backend
        if (freshReadOnly.primaryBackend == Backend.NONE || freshReadOnly.suBinary == null) {
            return new RootSnapshot(
                    Backend.NONE, null, "", "",
                    freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, false,
                    AuthLifecycleState.ABSENT, RootStatus.ABSENT,
                    IdentityInfo.notVerified(), "",
                    freshReadOnly.detail, freshReadOnly.recoveryHint,
                    nowMs, effectiveLastVerified, false);
        }

        // 2. Service unavailable (e.g. PHH sudaemon stopped) -> IMMEDIATELY invalidate old verified state
        if (freshReadOnly.lifecycleState == AuthLifecycleState.SERVICE_UNAVAILABLE) {
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    freshReadOnly.backendVersion, freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    AuthLifecycleState.SERVICE_UNAVAILABLE, RootStatus.DAEMON_STOPPED,
                    IdentityInfo.notVerified(), "",
                    freshReadOnly.detail + (prev != null && prev.lifecycleState == AuthLifecycleState.VERIFIED
                            ? "（原已验证状态已因服务停止而失效）" : ""),
                    freshReadOnly.recoveryHint, nowMs, effectiveLastVerified, false);
        }

        // 3. No prior snapshot in this process (app restart) or backend/path changed -> invalidate
        boolean sameBackendAndPath = prev != null
                && prev.primaryBackend == freshReadOnly.primaryBackend
                && prev.suBinary != null && prev.suBinary.equals(freshReadOnly.suBinary)
                && prev.canonicalSuPath.equals(freshReadOnly.canonicalSuPath);

        if (!sameBackendAndPath) {
            String restartNote = (prev == null && effectiveLastVerified > 0)
                    ? "（存在历史验证记录，应用重启后需重新验证）"
                    : (prev != null && prev.lifecycleState == AuthLifecycleState.VERIFIED
                    ? "（后端或路径已变更，旧验证状态已取消）" : "");
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    freshReadOnly.backendVersion, freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    freshReadOnly.lifecycleState, freshReadOnly.status,
                    IdentityInfo.notVerified(), "",
                    freshReadOnly.detail + restartNote, freshReadOnly.recoveryHint,
                    nowMs, effectiveLastVerified, false);
        }

        // 4. Same backend, same path, service healthy: check prior verification state + TTL
        if (prev.lifecycleState == AuthLifecycleState.VERIFIED && prev.verifiedInCurrentSession) {
            long ageMs = nowMs - prev.lastVerifiedAtMs;
            if (ttlMs > 0 && ageMs > ttlMs) {
                return new RootSnapshot(
                        freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                        chooseVersion(prev.backendVersion, freshReadOnly.backendVersion),
                        freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                        freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                        freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                        AuthLifecycleState.RECENTLY_VERIFIED_STALE, RootStatus.RECENTLY_VERIFIED_STALE,
                        prev.identity, prev.verifiedUidLine,
                        "上次验证已超过有效期，当前仅保留历史记录；请重新点击「显式验证 Root」确认实时授权。",
                        "授权状态已过期，点击「显式验证 Root」即可重新确认。",
                        nowMs, prev.lastVerifiedAtMs, false);
            }
            // Still valid in current session: update live daemon/selinux/adb/coexistence metadata
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    chooseVersion(prev.backendVersion, freshReadOnly.backendVersion),
                    freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    AuthLifecycleState.VERIFIED, RootStatus.VERIFIED_UID0,
                    prev.identity, prev.verifiedUidLine,
                    prev.detail, prev.recoveryHint,
                    nowMs, prev.lastVerifiedAtMs, true);
        }

        // 5. Preserve terminal explicit outcomes (DENIED / TIMEOUT / IDENTITY_FAILED / STALE) on passive refresh
        //    as long as backend/path/service are unchanged (never silently re-prompting).
        if (prev.lifecycleState == AuthLifecycleState.DENIED
                || prev.lifecycleState == AuthLifecycleState.TIMEOUT
                || prev.lifecycleState == AuthLifecycleState.IDENTITY_FAILED
                || prev.lifecycleState == AuthLifecycleState.RECENTLY_VERIFIED_STALE) {
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    chooseVersion(prev.backendVersion, freshReadOnly.backendVersion),
                    freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    prev.lifecycleState, prev.status,
                    prev.identity, prev.verifiedUidLine,
                    prev.detail, prev.recoveryHint,
                    nowMs, effectiveLastVerified, false);
        }

        return new RootSnapshot(
                freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                freshReadOnly.backendVersion, freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                freshReadOnly.lifecycleState, freshReadOnly.status,
                IdentityInfo.notVerified(), "",
                freshReadOnly.detail, freshReadOnly.recoveryHint,
                nowMs, effectiveLastVerified, false);
    }

    /**
     * Explicit user-initiated read-only Root identity verification.
     * Uses structured identity markers (`id`, `id -ru`, `id -u`) and strict parsing.
     * Never silently falls back to another backend if the selected backend is denied.
     */
    static RootSnapshot verifyExplicit(RootSnapshot base,
                                       EnvironmentHub.CommandRunner runner,
                                       long nowMs) {
        if (base == null || base.suBinary == null || base.suBinary.trim().isEmpty()) {
            return new RootSnapshot(
                    Backend.NONE, null, "", "",
                    base != null ? base.detectedCandidates : Collections.emptyList(),
                    base != null ? base.backendCandidates : Collections.emptyList(),
                    base != null ? base.daemonState : "",
                    base != null ? base.selinuxMode : "",
                    base != null ? base.adbSecure : "",
                    base != null && base.adbSecureRisk,
                    false,
                    AuthLifecycleState.ABSENT, RootStatus.ABSENT,
                    IdentityInfo.notVerified(), "",
                    "未检测到可用的 su 二进制文件。应用保持普通 UID 安全沙箱模式，不影响 UML Alpine Linux。",
                    "如需 Root 能力，请确认系统内置 PHH Root 是否启用。",
                    nowMs, base != null ? base.lastVerifiedAtMs : 0L, false);
        }

        if (base.lifecycleState == AuthLifecycleState.SERVICE_UNAVAILABLE
                && base.primaryBackend == Backend.PHH_ROOT
                && "stopped".equalsIgnoreCase(base.daemonState)) {
            return new RootSnapshot(
                    base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, base.selinuxMode, base.adbSecure, base.adbSecureRisk,
                    base.coexistenceWarning,
                    AuthLifecycleState.SERVICE_UNAVAILABLE, RootStatus.DAEMON_STOPPED,
                    IdentityInfo.notVerified(), "",
                    "PHH sudaemon 服务已停止，拒绝继续盲目提权。",
                    "请先确认系统 Superuser 服务恢复运行后再重新验证。",
                    nowMs, base.lastVerifiedAtMs, false);
        }

        EnvironmentHub.CommandRunner r = runner != null ? runner : EnvironmentHub.DEFAULT_RUNNER;
        EnvironmentHub.CmdResult res = r.run(Arrays.asList(base.suBinary, "-c",
                "echo U39_ID_LINE=$(id 2>/dev/null); "
                        + "echo U39_RU=$(id -ru 2>/dev/null || echo ''); "
                        + "echo U39_EU=$(id -u 2>/dev/null || echo ''); "
                        + "echo U39_SELINUX=$(getenforce 2>/dev/null || echo '')"),
                4000);

        IdentityInfo idInfo = parseIdentityOutput(res.exitCode, res.timedOut, res.permissionDenied, res.output);
        String selinux = extractProp(res.output, "U39_SELINUX=");
        if (selinux.isEmpty()) selinux = base.selinuxMode;

        if (idInfo.status == IdentityStatus.TIMEOUT) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                    AuthLifecycleState.TIMEOUT, RootStatus.TIMEOUT,
                    idInfo, "",
                    "Root 身份核验超时（可能等待授权弹窗未确认）。已安全中止并保持普通 UID 模式。",
                    "请在系统 Superuser 弹窗允许后重试；拒绝或忽略不影响 UML Alpine 运行。",
                    nowMs, base.lastVerifiedAtMs, false);
        }

        if (idInfo.status == IdentityStatus.DENIED) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                    AuthLifecycleState.DENIED, RootStatus.DENIED,
                    idInfo, "",
                    "Root 授权被拒绝（exit=" + res.exitCode + "）：" + truncate(redactSensitive(res.output), 160),
                    "已尊重用户拒绝决定（可恢复），不会自动尝试其他后端绕过；如需恢复请在对应 Root 管理器重新授权后重试。",
                    nowMs, base.lastVerifiedAtMs, false);
        }

        if (!idInfo.isFullRoot()) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                    AuthLifecycleState.IDENTITY_FAILED, RootStatus.IDENTITY_FAILED,
                    idInfo, idInfo.rawLine,
                    "身份验证未通过（" + idInfo.status.label + "）：" + idInfo.reason
                            + (idInfo.rawLine.isEmpty() ? "" : "\n解析行：" + truncate(idInfo.rawLine, 140)),
                    "严格区分真实 UID 与有效 EUID，未将部分特权、普通用户或异常输出误判为完整 Root。",
                    nowMs, base.lastVerifiedAtMs, false);
        }

        Backend refined = classifyBackend(base.suBinary, res.output);
        if (refined == Backend.UNKNOWN_SU && base.primaryBackend != Backend.NONE) {
            refined = base.primaryBackend;
        }
        String detail = "实测身份：" + idInfo.formatSummary()
                + (selinux.isEmpty() ? "" : " · SELinux=" + selinux)
                + "\n（仅执行只读身份核验，未修改 SELinux 或任何系统分区）";
        String hint = base.coexistenceWarning
                ? "已确认完整 Root（uid=0, euid=0），但仍检测到多个不同 Root 实现共存，建议排查冲突风险。"
                : "已确认 " + refined.label + " 完整 Root 可用；日常仍遵循默认免 Root、按需调用原则。";
        return new RootSnapshot(refined, base.suBinary, base.canonicalSuPath, base.backendVersion,
                base.detectedCandidates, base.backendCandidates,
                base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning,
                AuthLifecycleState.VERIFIED, RootStatus.VERIFIED_UID0,
                idInfo, idInfo.rawLine, detail, hint, nowMs, nowMs, true);
    }

    static String formatAdbWarning(RootSnapshot snap) {
        if (snap == null || !snap.adbSecureRisk) return "";
        return "安全提醒：检测到 ro.adb.secure=0（ADB 免授权直连且可能具备 Root）。请仅连接可信电脑，不要开启无线 ADB。";
    }

    static String redactSensitive(String text) {
        if (text == null) return "";
        // Strip bearer/token/password patterns if ever present in command output
        return text.replaceAll("(?i)(password|token|secret|authorization)\\s*[:=]\\s*\\S+", "$1=***");
    }

    static RootStatus mapToRootStatus(AuthLifecycleState state) {
        if (state == null) return RootStatus.ABSENT;
        switch (state) {
            case VERIFIED: return RootStatus.VERIFIED_UID0;
            case RECENTLY_VERIFIED_STALE: return RootStatus.RECENTLY_VERIFIED_STALE;
            case AWAITING_AUTH: return RootStatus.AWAITING_AUTH;
            case SERVICE_UNAVAILABLE: return RootStatus.DAEMON_STOPPED;
            case DENIED: return RootStatus.DENIED;
            case TIMEOUT: return RootStatus.TIMEOUT;
            case IDENTITY_FAILED: return RootStatus.IDENTITY_FAILED;
            case BACKEND_FOUND:
            case UNCHECKED: return RootStatus.BINARY_FOUND_UNVERIFIED;
            case ABSENT:
            default: return RootStatus.ABSENT;
        }
    }

    static AuthLifecycleState mapToLifecycle(RootStatus status) {
        if (status == null) return AuthLifecycleState.ABSENT;
        switch (status) {
            case VERIFIED_UID0: return AuthLifecycleState.VERIFIED;
            case RECENTLY_VERIFIED_STALE: return AuthLifecycleState.RECENTLY_VERIFIED_STALE;
            case AWAITING_AUTH: return AuthLifecycleState.AWAITING_AUTH;
            case DAEMON_STOPPED: return AuthLifecycleState.SERVICE_UNAVAILABLE;
            case DENIED: return AuthLifecycleState.DENIED;
            case TIMEOUT: return AuthLifecycleState.TIMEOUT;
            case IDENTITY_FAILED: return AuthLifecycleState.IDENTITY_FAILED;
            case BINARY_FOUND_UNVERIFIED: return AuthLifecycleState.BACKEND_FOUND;
            case ABSENT:
            default: return AuthLifecycleState.ABSENT;
        }
    }

    private static boolean hasDistinctRealBackends(List<BackendCandidate> deduped) {
        if (deduped == null || deduped.size() < 2) return false;
        Set<Backend> distinct = new HashSet<>();
        for (BackendCandidate bc : deduped) {
            if (bc.backend != Backend.NONE) distinct.add(bc.backend);
        }
        return distinct.size() >= 2;
    }

    private static String chooseVersion(String prevVer, String freshVer) {
        if (freshVer != null && !freshVer.isEmpty()) return freshVer;
        return prevVer == null ? "" : prevVer;
    }

    private static Integer parseIntMarker(String text, String prefix) {
        String v = extractProp(text, prefix);
        if (v.isEmpty()) return null;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return null;
        }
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

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
