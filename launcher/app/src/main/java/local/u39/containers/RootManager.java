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
    /** Interactive authorization timeout (covers PHH Superuser 2-3s anti-tapjacking delay + user decision). */
    static final long INTERACTIVE_AUTH_TIMEOUT_MS = 45_000L;
    /** Normal non-interactive Root command execution timeout after authorization. */
    static final long COMMAND_TIMEOUT_MS = 8_000L;
    static final long READONLY_PROP_TIMEOUT_MS = 2_500L;
    private static final int MAX_DIAG_LOGS = 40;

    interface MonotonicClock {
        long elapsedRealtimeMs();
    }

    static final MonotonicClock DEFAULT_MONOTONIC_CLOCK = () -> System.nanoTime() / 1_000_000L;

    enum ManagerState {
        INSTALLED_LAUNCHABLE("已安装（可打开）"),
        INSTALLED_NOT_LAUNCHABLE("已安装（无启动入口）"),
        MISSING("未安装"),
        UNKNOWN("未检测"),
        NOT_APPLICABLE("不适用");

        final String label;
        ManagerState(String label) { this.label = label; }
    }

    interface ManagerChecker {
        ManagerState check(String packageName);
    }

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
     * Unified Root authorization lifecycle state (v4.2).
     * Strictly distinguishes missing authorization manager, stopped daemon, user denial,
     * policy/SELinux denial, revocation, unknown denial, timeout, stale cache, and verified Root.
     */
    enum AuthLifecycleState {
        UNCHECKED("未检测"),
        NO_SU("未安装 Root"),
        BACKEND_FOUND("已发现后端（未验证）"),
        DAEMON_STOPPED("服务已停止"),
        MANAGER_MISSING("缺少授权管理器"),
        MANAGER_UNAVAILABLE("授权管理器不可用"),
        AUTH_PENDING("等待用户授权"),
        AWAITING_AUTH("等待用户授权"),
        VERIFIED("当前已验证"),
        STALE("已过期（需重验）"),
        RECENTLY_VERIFIED_STALE("最近验证成功（已过期，需重验）"),
        USER_DENIED("用户已拒绝"),
        POLICY_DENIED("策略/SELinux 拒绝"),
        DENIED_UNKNOWN("授权被拒绝（原因未明）"),
        DENIED("已拒绝"),
        REVOKED("授权已撤销"),
        TIMEOUT("已超时"),
        SERVICE_UNAVAILABLE("服务不可用"),
        IDENTITY_FAILED("身份验证失败"),
        ERROR("执行错误"),
        ABSENT("未安装 Root");

        final String label;
        AuthLifecycleState(String label) { this.label = label; }

        boolean isDeniedFamily() {
            return this == USER_DENIED || this == POLICY_DENIED || this == DENIED_UNKNOWN
                    || this == DENIED || this == REVOKED;
        }

        boolean isAwaiting() {
            return this == AWAITING_AUTH || this == AUTH_PENDING;
        }

        boolean isStale() {
            return this == STALE || this == RECENTLY_VERIFIED_STALE;
        }

        boolean isAbsent() {
            return this == ABSENT || this == NO_SU;
        }

        boolean isDaemonDown() {
            return this == DAEMON_STOPPED || this == SERVICE_UNAVAILABLE;
        }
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
        MANAGER_MISSING("缺少授权管理器"),
        MANAGER_UNAVAILABLE("授权管理器不可用"),
        DENIED("已拒绝（可恢复）"),
        REVOKED("授权已撤销"),
        TIMEOUT("已超时（可重试）"),
        IDENTITY_FAILED("身份验证失败"),
        ERROR("执行错误"),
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
        final ManagerState managerState;
        final AuthLifecycleState lifecycleState;
        final RootStatus status;
        final IdentityInfo identity;
        final String verifiedUidLine;
        final String detail;
        final String recoveryHint;
        final long checkedAtMs;
        final long lastVerifiedAtMs;
        final boolean verifiedInCurrentSession;
        final long verifiedMonoMs;

        RootSnapshot(Backend primaryBackend, String suBinary, String canonicalSuPath,
                     String backendVersion, List<String> detectedCandidates,
                     List<BackendCandidate> backendCandidates,
                     String daemonState, String selinuxMode, String adbSecure, boolean adbSecureRisk,
                     boolean coexistenceWarning, ManagerState managerState,
                     AuthLifecycleState lifecycleState, RootStatus status,
                     IdentityInfo identity, String verifiedUidLine,
                     String detail, String recoveryHint, long checkedAtMs,
                     long lastVerifiedAtMs, boolean verifiedInCurrentSession, long verifiedMonoMs) {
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
            this.managerState = managerState == null ? ManagerState.UNKNOWN : managerState;
            this.lifecycleState = lifecycleState == null ? AuthLifecycleState.UNCHECKED : lifecycleState;
            this.status = status == null ? mapToRootStatus(this.lifecycleState) : status;
            this.identity = identity == null ? IdentityInfo.notVerified() : identity;
            this.verifiedUidLine = verifiedUidLine == null ? "" : verifiedUidLine;
            this.detail = detail == null ? "" : detail;
            this.recoveryHint = recoveryHint == null ? "" : recoveryHint;
            this.checkedAtMs = checkedAtMs;
            this.lastVerifiedAtMs = lastVerifiedAtMs;
            this.verifiedInCurrentSession = verifiedInCurrentSession;
            this.verifiedMonoMs = verifiedMonoMs;
        }

        RootSnapshot(Backend primaryBackend, String suBinary, String canonicalSuPath,
                     String backendVersion, List<String> detectedCandidates,
                     List<BackendCandidate> backendCandidates,
                     String daemonState, String selinuxMode, String adbSecure, boolean adbSecureRisk,
                     boolean coexistenceWarning, AuthLifecycleState lifecycleState, RootStatus status,
                     IdentityInfo identity, String verifiedUidLine,
                     String detail, String recoveryHint, long checkedAtMs,
                     long lastVerifiedAtMs, boolean verifiedInCurrentSession) {
            this(primaryBackend, suBinary, canonicalSuPath, backendVersion, detectedCandidates,
                    backendCandidates, daemonState, selinuxMode, adbSecure, adbSecureRisk,
                    coexistenceWarning, ManagerState.UNKNOWN, lifecycleState, status,
                    identity, verifiedUidLine, detail, recoveryHint, checkedAtMs,
                    lastVerifiedAtMs, verifiedInCurrentSession, 0L);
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
                    coexistenceWarning, ManagerState.UNKNOWN, mapToLifecycle(status), status,
                    IdentityInfo.notVerified(), verifiedUidLine, detail, recoveryHint,
                    checkedAtMs, status == RootStatus.VERIFIED_UID0 ? checkedAtMs : 0L,
                    status == RootStatus.VERIFIED_UID0, 0L);
        }

        RootSnapshot withLifecycle(AuthLifecycleState newLifecycle, String newDetail, String newHint, long nowMs) {
            return new RootSnapshot(
                    primaryBackend, suBinary, canonicalSuPath, backendVersion,
                    detectedCandidates, backendCandidates, daemonState, selinuxMode,
                    adbSecure, adbSecureRisk, coexistenceWarning, managerState,
                    newLifecycle, mapToRootStatus(newLifecycle),
                    identity, verifiedUidLine,
                    newDetail != null ? newDetail : detail,
                    newHint != null ? newHint : recoveryHint,
                    nowMs, lastVerifiedAtMs,
                    newLifecycle == AuthLifecycleState.VERIFIED && verifiedInCurrentSession,
                    newLifecycle == AuthLifecycleState.VERIFIED ? verifiedMonoMs : 0L);
        }
    }

    /**
     * Tracks an active interactive Android Root / Debian Chroot terminal session.
     * Clearly separates closing existing Root child sessions from revoking future system authorization.
     */
    static final class ActiveRootSession {
        final int sessionId;
        final String label;
        final String kind;
        final String suBinary;
        final long startedAtMs;
        final Runnable closeAction;

        ActiveRootSession(int sessionId, String label, String kind, String suBinary,
                          long startedAtMs, Runnable closeAction) {
            this.sessionId = sessionId;
            this.label = label == null ? "" : label;
            this.kind = kind == null ? "" : kind;
            this.suBinary = suBinary == null ? "" : suBinary;
            this.startedAtMs = startedAtMs;
            this.closeAction = closeAction;
        }
    }

    /**
     * Stateful lifecycle controller (shared across EnvironmentUi, RootManagerUi, and TerminalTabsUi).
     * Enforces monotonic request ordering, monotonic TTL expiry, real operation failure invalidation,
     * active Root session tracking, user-denial respect, and redacted diagnostic logging.
     */
    static final class StateController {
        private final AtomicLong seqGen = new AtomicLong(0);
        private final long ttlMs;
        private final MonotonicClock monoClock;
        private long lastAppliedSeq = 0;
        private RootSnapshot current;
        private Backend preferredBackend;
        private final Set<Backend> userDeniedBackends = new HashSet<>();
        private long persistedLastVerifiedAtMs = 0L;
        private long lastVerifiedMonoMs = 0L;
        private final List<String> diagLogs = new ArrayList<>();
        private final Map<Integer, ActiveRootSession> activeSessions = new LinkedHashMap<>();

        StateController() {
            this(DEFAULT_VERIFICATION_TTL_MS, DEFAULT_MONOTONIC_CLOCK);
        }

        StateController(long ttlMs) {
            this(ttlMs, DEFAULT_MONOTONIC_CLOCK);
        }

        StateController(long ttlMs, MonotonicClock monoClock) {
            this.ttlMs = ttlMs > 0 ? ttlMs : DEFAULT_VERIFICATION_TTL_MS;
            this.monoClock = monoClock != null ? monoClock : DEFAULT_MONOTONIC_CLOCK;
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
                    current = null;
                    lastVerifiedMonoMs = 0L;
                }
            }
            return true;
        }

        synchronized boolean canAutoFallbackToOtherBackend() {
            return userDeniedBackends.isEmpty();
        }

        synchronized boolean markAwaitingAuth(long seq, long nowMs) {
            if (seq < lastAppliedSeq) return false;
            lastAppliedSeq = seq;
            if (current != null) {
                current = current.withLifecycle(
                        AuthLifecycleState.AWAITING_AUTH,
                        "正在等待用户确认 Root 授权与身份核验（交互超时 45s）…",
                        "如系统弹出 Superuser 授权窗，请等待倒计时结束后手动允许或拒绝。",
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
            long nowMono = monoClock.elapsedRealtimeMs();
            RootSnapshot reconciled = reconcileReadOnly(current, freshReadOnly, nowMs, ttlMs,
                    persistedLastVerifiedAtMs, nowMono, lastVerifiedMonoMs);
            this.current = reconciled;
            if (reconciled.lifecycleState != AuthLifecycleState.VERIFIED) {
                this.lastVerifiedMonoMs = 0L;
            }
            appendLog(nowMs, "只读探测完成：后端=" + reconciled.primaryBackend.label
                    + " 状态=" + reconciled.lifecycleState.label
                    + " 管理器=" + reconciled.managerState.label
                    + " daemon=" + (reconciled.daemonState.isEmpty() ? "N/A" : reconciled.daemonState));
            return true;
        }

        synchronized boolean applyExplicitVerification(long seq, RootSnapshot verified, long nowMs) {
            if (verified == null || seq < lastAppliedSeq) {
                appendLog(nowMs, "忽略过期显式验证结果（seq=" + seq + " < " + lastAppliedSeq + "）");
                return false;
            }
            lastAppliedSeq = seq;
            long nowMono = monoClock.elapsedRealtimeMs();
            if (verified.lifecycleState == AuthLifecycleState.VERIFIED) {
                userDeniedBackends.remove(verified.primaryBackend);
                persistedLastVerifiedAtMs = verified.lastVerifiedAtMs > 0 ? verified.lastVerifiedAtMs : nowMs;
                lastVerifiedMonoMs = nowMono;
            } else {
                lastVerifiedMonoMs = 0L;
                if (verified.lifecycleState == AuthLifecycleState.USER_DENIED
                        || verified.lifecycleState == AuthLifecycleState.DENIED) {
                    userDeniedBackends.add(verified.primaryBackend);
                }
            }
            long effectiveLastVerified = verified.lifecycleState == AuthLifecycleState.VERIFIED
                    ? persistedLastVerifiedAtMs
                    : Math.max(verified.lastVerifiedAtMs, persistedLastVerifiedAtMs);
            this.current = new RootSnapshot(
                    verified.primaryBackend, verified.suBinary, verified.canonicalSuPath, verified.backendVersion,
                    verified.detectedCandidates, verified.backendCandidates,
                    verified.daemonState, verified.selinuxMode, verified.adbSecure, verified.adbSecureRisk,
                    verified.coexistenceWarning, verified.managerState,
                    verified.lifecycleState, verified.status,
                    verified.identity, verified.verifiedUidLine, verified.detail, verified.recoveryHint,
                    verified.checkedAtMs, effectiveLastVerified,
                    verified.lifecycleState == AuthLifecycleState.VERIFIED,
                    lastVerifiedMonoMs);
            appendLog(nowMs, "显式验证结果：后端=" + verified.primaryBackend.label
                    + " 状态=" + verified.lifecycleState.label
                    + " 身份=" + verified.identity.status.label);
            return true;
        }

        /**
         * Updates state when an actual interactive Root session completes in-session uid=0/euid=0 handshake.
         */
        synchronized RootSnapshot recordVerifiedSession(Backend backend, String suBinary,
                                                        IdentityInfo idInfo, long nowMs) {
            if (idInfo == null || !idInfo.isFullRoot()) return current;
            lastAppliedSeq = seqGen.incrementAndGet();
            long nowMono = monoClock.elapsedRealtimeMs();
            Backend effBackend = (backend != null && backend != Backend.NONE)
                    ? backend : (current != null ? current.primaryBackend : classifyBackend(suBinary, ""));
            userDeniedBackends.remove(effBackend);
            persistedLastVerifiedAtMs = nowMs;
            lastVerifiedMonoMs = nowMono;
            RootSnapshot base = current;
            this.current = new RootSnapshot(
                    effBackend,
                    suBinary != null ? suBinary : (base != null ? base.suBinary : null),
                    base != null ? base.canonicalSuPath : (suBinary != null ? suBinary : ""),
                    base != null ? base.backendVersion : "",
                    base != null ? base.detectedCandidates : Collections.emptyList(),
                    base != null ? base.backendCandidates : Collections.emptyList(),
                    base != null ? base.daemonState : "",
                    base != null ? base.selinuxMode : "",
                    base != null ? base.adbSecure : "",
                    base != null && base.adbSecureRisk,
                    base != null && base.coexistenceWarning,
                    base != null ? base.managerState : ManagerState.UNKNOWN,
                    AuthLifecycleState.VERIFIED, RootStatus.VERIFIED_UID0,
                    idInfo, idInfo.rawLine,
                    "终端会话内实测身份：" + idInfo.formatSummary(),
                    "已在真实会话内确认完整 Root（uid=0, euid=0）。",
                    nowMs, nowMs, true, nowMono);
            appendLog(nowMs, "终端会话握手验证通过：" + effBackend.label + " " + idInfo.formatSummary());
            return this.current;
        }

        /**
         * Reports the outcome of a real Root operation (Debian probe, modal Root command, or terminal handshake).
         * Immediately invalidates cached VERIFIED state on auth failure / revocation / timeout,
         * while preserving VERIFIED state when a normal business command simply returns a non-zero exit code.
         */
        synchronized RootSnapshot recordOperationOutcome(Backend backend, String suBinary,
                                                         int exitCode, boolean timedOut,
                                                         boolean permissionDenied, String output,
                                                         String sourceTag, long nowMs) {
            String tag = (sourceTag == null || sourceTag.isEmpty()) ? "Root操作" : sourceTag;
            if (!timedOut && exitCode == 0 && !permissionDenied) {
                appendLog(nowMs, tag + "执行成功（exit=0）");
                return current;
            }
            boolean authDenied = isLikelyAuthDenial(exitCode, permissionDenied, output);
            if (!timedOut && !authDenied) {
                // Normal business command non-zero exit (e.g. file not found, syntax error) — NOT an auth failure!
                appendLog(nowMs, tag + "业务命令非零退出（exit=" + exitCode + "，非授权失效，保持当前授权状态）");
                return current;
            }

            // Real auth failure or timeout -> invalidate VERIFIED state immediately
            lastAppliedSeq = seqGen.incrementAndGet();
            lastVerifiedMonoMs = 0L;
            RootSnapshot base = current;
            Backend effBackend = (backend != null && backend != Backend.NONE)
                    ? backend : (base != null ? base.primaryBackend : classifyBackend(suBinary, ""));
            ManagerState mgrState = base != null ? base.managerState : ManagerState.UNKNOWN;
            boolean wasVerified = base != null && base.verifiedInCurrentSession
                    && base.lifecycleState == AuthLifecycleState.VERIFIED;

            AuthLifecycleState nextState;
            String detail;
            String hint;
            if (timedOut) {
                nextState = AuthLifecycleState.TIMEOUT;
                detail = tag + "等待 Root 授权或执行超时（已中止并失效旧验证缓存）。";
                hint = "如系统弹出 Superuser 授权窗，请允许后重试。";
            } else {
                nextState = classifyDenialState(effBackend, mgrState, wasVerified, output);
                if (nextState == AuthLifecycleState.REVOKED) {
                    detail = tag + "触发授权失败（exit=" + exitCode + "），系统 Root 授权已被撤销或过期。";
                    hint = "已自动取消旧的已验证状态；如需恢复请在对应 Root 管理器重新授权后点击「显式验证 Root」。";
                } else if (nextState == AuthLifecycleState.MANAGER_MISSING) {
                    detail = tag + "无法完成 Root 授权：未检测到 " + effBackend.managerPackage + " 授权管理器应用。";
                    hint = "检测到 su 二进制但缺少配套授权管理器，导致无法弹出授权窗口；请先安装配套管理器。";
                } else if (nextState == AuthLifecycleState.POLICY_DENIED) {
                    detail = tag + "被系统安全策略/SELinux 拒绝（exit=" + exitCode + "）：" + truncate(redactSensitive(output), 140);
                    hint = "策略拒绝不是用户手动点击拒绝；请检查系统策略与 SELinux 约束。";
                } else if (nextState == AuthLifecycleState.USER_DENIED) {
                    userDeniedBackends.add(effBackend);
                    detail = tag + "被拒绝授权（exit=" + exitCode + "）：" + truncate(redactSensitive(output), 140);
                    hint = "已尊重拒绝决定，不会自动切换其他后端；如需恢复请在对应 Root 管理器重新允许。";
                } else {
                    detail = tag + "授权被拒绝（原因未明，exit=" + exitCode + "）：" + truncate(redactSensitive(output), 140);
                    hint = "请检查授权管理器状态与授权记录，确认后重新点击「显式验证 Root」。";
                }
            }

            IdentityInfo failId = timedOut
                    ? new IdentityInfo(IdentityStatus.TIMEOUT, null, "", null, "", null, "", null, "", "", exitCode, detail)
                    : new IdentityInfo(IdentityStatus.DENIED, null, "", null, "", null, "", null, "", "", exitCode, detail);

            this.current = new RootSnapshot(
                    effBackend,
                    suBinary != null ? suBinary : (base != null ? base.suBinary : null),
                    base != null ? base.canonicalSuPath : (suBinary != null ? suBinary : ""),
                    base != null ? base.backendVersion : "",
                    base != null ? base.detectedCandidates : Collections.emptyList(),
                    base != null ? base.backendCandidates : Collections.emptyList(),
                    base != null ? base.daemonState : "",
                    base != null ? base.selinuxMode : "",
                    base != null ? base.adbSecure : "",
                    base != null && base.adbSecureRisk,
                    base != null && base.coexistenceWarning,
                    mgrState,
                    nextState, mapToRootStatus(nextState),
                    failId, "", detail, hint,
                    nowMs, persistedLastVerifiedAtMs, false, 0L);
            appendLog(nowMs, tag + "导致授权状态失效 → " + nextState.label + "（exit=" + exitCode + "）");
            return this.current;
        }

        synchronized void registerActiveSession(int sessionId, String label, String kind,
                                                String suBinary, long startedAtMs, Runnable closeAction) {
            activeSessions.put(sessionId, new ActiveRootSession(sessionId, label, kind, suBinary, startedAtMs, closeAction));
            appendLog(startedAtMs, "已登记活动 Root 会话 #" + sessionId + "（" + label + "）");
        }

        synchronized void unregisterActiveSession(int sessionId) {
            ActiveRootSession removed = activeSessions.remove(sessionId);
            if (removed != null) {
                appendLog(System.currentTimeMillis(), "已注销活动 Root 会话 #" + sessionId + "（" + removed.label + "）");
            }
        }

        synchronized List<ActiveRootSession> listActiveSessions() {
            return Collections.unmodifiableList(new ArrayList<>(activeSessions.values()));
        }

        boolean closeActiveSession(int sessionId, long nowMs) {
            ActiveRootSession target;
            synchronized (this) {
                target = activeSessions.remove(sessionId);
                if (target != null) {
                    appendLog(nowMs, "主动关闭既有 Root 会话 #" + sessionId + "（不影响系统授权策略）");
                }
            }
            if (target != null && target.closeAction != null) {
                try { target.closeAction.run(); } catch (Exception ignored) {}
                return true;
            }
            return target != null;
        }

        int closeAllActiveSessions(long nowMs) {
            List<ActiveRootSession> toClose;
            synchronized (this) {
                toClose = new ArrayList<>(activeSessions.values());
                activeSessions.clear();
                if (!toClose.isEmpty()) {
                    appendLog(nowMs, "主动关闭全部既有 Root 会话（共 " + toClose.size() + " 个，不影响系统授权策略）");
                }
            }
            for (ActiveRootSession s : toClose) {
                if (s.closeAction != null) {
                    try { s.closeAction.run(); } catch (Exception ignored) {}
                }
            }
            return toClose.size();
        }

        synchronized void clearSavedVerification(long nowMs) {
            lastAppliedSeq = seqGen.incrementAndGet();
            persistedLastVerifiedAtMs = 0L;
            lastVerifiedMonoMs = 0L;
            userDeniedBackends.clear();
            preferredBackend = null;
            if (current != null && current.primaryBackend != Backend.NONE) {
                AuthLifecycleState resetState;
                if ("stopped".equalsIgnoreCase(current.daemonState) && current.primaryBackend == Backend.PHH_ROOT) {
                    resetState = AuthLifecycleState.SERVICE_UNAVAILABLE;
                } else if (current.managerState == ManagerState.MISSING && !current.primaryBackend.managerPackage.isEmpty()) {
                    resetState = AuthLifecycleState.MANAGER_MISSING;
                } else {
                    resetState = AuthLifecycleState.BACKEND_FOUND;
                }
                current = new RootSnapshot(
                        current.primaryBackend, current.suBinary, current.canonicalSuPath, current.backendVersion,
                        current.detectedCandidates, current.backendCandidates,
                        current.daemonState, current.selinuxMode, current.adbSecure, current.adbSecureRisk,
                        current.coexistenceWarning, current.managerState,
                        resetState, mapToRootStatus(resetState),
                        IdentityInfo.notVerified(), "",
                        "已清除本应用保存的 Root 验证缓存（不会终止已打开的 Root 会话，也不会撤销系统 PHH Superuser 授权）。",
                        "如需撤销未来授权，请点击「进入对应 Root 管理器」；如需终止既有终端，请关闭活动 Root 会话。",
                        nowMs, 0L, false, 0L);
            } else {
                current = null;
            }
            appendLog(nowMs, "用户清除了本应用保存的 Root 验证缓存");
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
        return inspectReadOnly(candidates, checker, runner, null, null, nowMs);
    }

    static RootSnapshot inspectReadOnly(List<String> candidates,
                                        PathChecker checker,
                                        EnvironmentHub.CommandRunner runner,
                                        Backend preferredBackend,
                                        long nowMs) {
        return inspectReadOnly(candidates, checker, runner, preferredBackend, null, nowMs);
    }

    static RootSnapshot inspectReadOnly(List<String> candidates,
                                        PathChecker checker,
                                        EnvironmentHub.CommandRunner runner,
                                        Backend preferredBackend,
                                        ManagerChecker managerChecker,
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
                READONLY_PROP_TIMEOUT_MS);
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
                    daemon, selinux, adbSecure, adbRisk, false, ManagerState.NOT_APPLICABLE,
                    AuthLifecycleState.ABSENT, RootStatus.ABSENT,
                    IdentityInfo.notVerified(), "", detail, hint, nowMs, 0L, false, 0L);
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

        ManagerState mgrState = checkManagerState(primaryCand.backend, managerChecker);
        boolean coexistence = hasDistinctRealBackends(deduped);
        boolean phhDaemonStopped = (primaryCand.backend == Backend.PHH_ROOT
                && ("stopped".equalsIgnoreCase(daemon) || "restarting".equalsIgnoreCase(daemon)));

        AuthLifecycleState lifecycle;
        if (phhDaemonStopped) {
            lifecycle = AuthLifecycleState.SERVICE_UNAVAILABLE;
        } else if (mgrState == ManagerState.MISSING && !primaryCand.backend.managerPackage.isEmpty()) {
            lifecycle = AuthLifecycleState.MANAGER_MISSING;
        } else if (mgrState == ManagerState.INSTALLED_NOT_LAUNCHABLE && !primaryCand.backend.managerPackage.isEmpty()) {
            lifecycle = AuthLifecycleState.MANAGER_UNAVAILABLE;
        } else {
            lifecycle = AuthLifecycleState.BACKEND_FOUND;
        }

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
        if (!primaryCand.backend.managerPackage.isEmpty() && mgrState != ManagerState.UNKNOWN) {
            detail.append(" · 管理器(").append(primaryCand.backend.managerPackage).append(")=").append(mgrState.label);
        }
        if (coexistence) {
            detail.append(" · 检测到多个不同实现共存（").append(deduped.size()).append(" 个）");
        }

        String hint;
        if (lifecycle == AuthLifecycleState.SERVICE_UNAVAILABLE) {
            hint = "检测到 phh-su 二进制，但 sudaemon 服务当前为 " + daemon + "；Root 服务不可用，请检查系统 Superuser 服务状态。";
        } else if (lifecycle == AuthLifecycleState.MANAGER_MISSING) {
            hint = "检测到 " + primaryCand.backend.label + " 二进制，但系统未安装配套授权管理器（"
                    + primaryCand.backend.managerPackage + "），普通应用无法弹出授权窗口（并非用户主动拒绝）。请先安装配套授权管理器。";
        } else if (lifecycle == AuthLifecycleState.MANAGER_UNAVAILABLE) {
            hint = "检测到授权管理器包（" + primaryCand.backend.managerPackage + "）已安装但无启动入口，可能已被停用或异常。";
        } else if (coexistence) {
            hint = "检测到多个不同实现的 Root 后端并存（已排除同路径符号链接），可能引发授权冲突，建议只保留单一主力 Root。";
        } else {
            hint = "已发现后端与授权管理器，默认不静默提权；如需确认实际授权与 uid=0/euid=0，请手动点击「显式验证 Root」。";
        }

        return new RootSnapshot(primaryCand.backend, primaryCand.path, primaryCand.canonicalPath,
                primaryCand.version, foundPaths, deduped,
                daemon, selinux, adbSecure, adbRisk, coexistence, mgrState,
                lifecycle, mapToRootStatus(lifecycle),
                IdentityInfo.notVerified(), "", detail.toString(), hint, nowMs, 0L, false, 0L);
    }

    static ManagerState checkManagerState(Backend backend, ManagerChecker checker) {
        if (backend == null || backend == Backend.NONE || backend.managerPackage.isEmpty()) {
            return ManagerState.NOT_APPLICABLE;
        }
        if (checker == null) return ManagerState.UNKNOWN;
        ManagerState st = checker.check(backend.managerPackage);
        return st == null ? ManagerState.UNKNOWN : st;
    }

    /**
     * Reconciles a previous snapshot with a fresh read-only probe.
     */
    static RootSnapshot reconcileReadOnly(RootSnapshot prev,
                                          RootSnapshot freshReadOnly,
                                          long nowMs,
                                          long ttlMs,
                                          long persistedLastVerifiedAtMs) {
        return reconcileReadOnly(prev, freshReadOnly, nowMs, ttlMs, persistedLastVerifiedAtMs, 0L, 0L);
    }

    static RootSnapshot reconcileReadOnly(RootSnapshot prev,
                                          RootSnapshot freshReadOnly,
                                          long nowMs,
                                          long ttlMs,
                                          long persistedLastVerifiedAtMs,
                                          long nowMonoMs,
                                          long lastVerifiedMonoMs) {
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
                    freshReadOnly.managerState,
                    AuthLifecycleState.ABSENT, RootStatus.ABSENT,
                    IdentityInfo.notVerified(), "",
                    freshReadOnly.detail, freshReadOnly.recoveryHint,
                    nowMs, effectiveLastVerified, false, 0L);
        }

        // 2. Service unavailable (e.g. PHH sudaemon stopped) -> IMMEDIATELY invalidate old verified state
        if (freshReadOnly.lifecycleState.isDaemonDown()) {
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    freshReadOnly.backendVersion, freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    freshReadOnly.managerState,
                    AuthLifecycleState.SERVICE_UNAVAILABLE, RootStatus.DAEMON_STOPPED,
                    IdentityInfo.notVerified(), "",
                    freshReadOnly.detail + (prev != null && prev.lifecycleState == AuthLifecycleState.VERIFIED
                            ? "（原已验证状态已因服务停止而失效）" : ""),
                    freshReadOnly.recoveryHint, nowMs, effectiveLastVerified, false, 0L);
        }

        // 2b. Authorization manager uninstalled/missing -> IMMEDIATELY invalidate old verified state
        if (freshReadOnly.lifecycleState == AuthLifecycleState.MANAGER_MISSING
                || freshReadOnly.lifecycleState == AuthLifecycleState.MANAGER_UNAVAILABLE) {
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    freshReadOnly.backendVersion, freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    freshReadOnly.managerState,
                    freshReadOnly.lifecycleState, mapToRootStatus(freshReadOnly.lifecycleState),
                    IdentityInfo.notVerified(), "",
                    freshReadOnly.detail, freshReadOnly.recoveryHint,
                    nowMs, effectiveLastVerified, false, 0L);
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
                    freshReadOnly.managerState,
                    freshReadOnly.lifecycleState, freshReadOnly.status,
                    IdentityInfo.notVerified(), "",
                    freshReadOnly.detail + restartNote, freshReadOnly.recoveryHint,
                    nowMs, effectiveLastVerified, false, 0L);
        }

        // 4. Same backend, same path, service & manager healthy: check prior verification state + monotonic/wall TTL
        if (prev.lifecycleState == AuthLifecycleState.VERIFIED && prev.verifiedInCurrentSession) {
            long wallAgeMs = nowMs - prev.lastVerifiedAtMs;
            long monoAgeMs = (nowMonoMs > 0 && lastVerifiedMonoMs > 0 && nowMonoMs >= lastVerifiedMonoMs)
                    ? (nowMonoMs - lastVerifiedMonoMs) : -1L;
            boolean expired = ttlMs > 0 && (
                    (monoAgeMs >= 0 && monoAgeMs > ttlMs)
                            || wallAgeMs > ttlMs
                            || (monoAgeMs < 0 && wallAgeMs < 0));
            if (expired) {
                return new RootSnapshot(
                        freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                        chooseVersion(prev.backendVersion, freshReadOnly.backendVersion),
                        freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                        freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                        freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                        freshReadOnly.managerState,
                        AuthLifecycleState.RECENTLY_VERIFIED_STALE, RootStatus.RECENTLY_VERIFIED_STALE,
                        prev.identity, prev.verifiedUidLine,
                        "上次验证已超过有效期，当前仅保留历史记录；请重新点击「显式验证 Root」确认实时授权。",
                        "授权状态已过期，点击「显式验证 Root」即可重新确认。",
                        nowMs, prev.lastVerifiedAtMs, false, 0L);
            }
            // Still valid in current session: update live daemon/selinux/adb/coexistence/manager metadata
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    chooseVersion(prev.backendVersion, freshReadOnly.backendVersion),
                    freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    freshReadOnly.managerState,
                    AuthLifecycleState.VERIFIED, RootStatus.VERIFIED_UID0,
                    prev.identity, prev.verifiedUidLine,
                    prev.detail, prev.recoveryHint,
                    nowMs, prev.lastVerifiedAtMs, true, lastVerifiedMonoMs);
        }

        // 5. Preserve terminal explicit outcomes on passive refresh as long as backend/path/service/manager are unchanged
        if (prev.lifecycleState.isDeniedFamily()
                || prev.lifecycleState == AuthLifecycleState.TIMEOUT
                || prev.lifecycleState == AuthLifecycleState.IDENTITY_FAILED
                || prev.lifecycleState == AuthLifecycleState.ERROR
                || prev.lifecycleState.isStale()) {
            return new RootSnapshot(
                    freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                    chooseVersion(prev.backendVersion, freshReadOnly.backendVersion),
                    freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                    freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                    freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                    freshReadOnly.managerState,
                    prev.lifecycleState, prev.status,
                    prev.identity, prev.verifiedUidLine,
                    prev.detail, prev.recoveryHint,
                    nowMs, effectiveLastVerified, false, 0L);
        }

        return new RootSnapshot(
                freshReadOnly.primaryBackend, freshReadOnly.suBinary, freshReadOnly.canonicalSuPath,
                freshReadOnly.backendVersion, freshReadOnly.detectedCandidates, freshReadOnly.backendCandidates,
                freshReadOnly.daemonState, freshReadOnly.selinuxMode,
                freshReadOnly.adbSecure, freshReadOnly.adbSecureRisk, freshReadOnly.coexistenceWarning,
                freshReadOnly.managerState,
                freshReadOnly.lifecycleState, freshReadOnly.status,
                IdentityInfo.notVerified(), "",
                freshReadOnly.detail, freshReadOnly.recoveryHint,
                nowMs, effectiveLastVerified, false, 0L);
    }

    /**
     * Explicit user-initiated read-only Root identity verification.
     * Uses INTERACTIVE_AUTH_TIMEOUT_MS (45s) by default to accommodate PHH Superuser's anti-tapjacking delay.
     * Strictly separates MANAGER_MISSING, POLICY_DENIED, USER_DENIED, REVOKED, and DENIED_UNKNOWN.
     */
    static RootSnapshot verifyExplicit(RootSnapshot base,
                                       EnvironmentHub.CommandRunner runner,
                                       long nowMs) {
        return verifyExplicit(base, runner, null, INTERACTIVE_AUTH_TIMEOUT_MS, nowMs);
    }

    static RootSnapshot verifyExplicit(RootSnapshot base,
                                       EnvironmentHub.CommandRunner runner,
                                       ManagerChecker managerChecker,
                                       long timeoutMs,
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
                    false, ManagerState.NOT_APPLICABLE,
                    AuthLifecycleState.ABSENT, RootStatus.ABSENT,
                    IdentityInfo.notVerified(), "",
                    "未检测到可用的 su 二进制文件。应用保持普通 UID 安全沙箱模式，不影响 UML Alpine Linux。",
                    "如需 Root 能力，请确认系统内置 PHH Root 是否启用。",
                    nowMs, base != null ? base.lastVerifiedAtMs : 0L, false, 0L);
        }

        ManagerState mgrState = managerChecker != null
                ? checkManagerState(base.primaryBackend, managerChecker)
                : base.managerState;

        if (base.lifecycleState.isDaemonDown()
                && base.primaryBackend == Backend.PHH_ROOT
                && "stopped".equalsIgnoreCase(base.daemonState)) {
            return new RootSnapshot(
                    base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, base.selinuxMode, base.adbSecure, base.adbSecureRisk,
                    base.coexistenceWarning, mgrState,
                    AuthLifecycleState.SERVICE_UNAVAILABLE, RootStatus.DAEMON_STOPPED,
                    IdentityInfo.notVerified(), "",
                    "PHH sudaemon 服务已停止，拒绝继续盲目提权。",
                    "请先确认系统 Superuser 服务恢复运行后再重新验证。",
                    nowMs, base.lastVerifiedAtMs, false, 0L);
        }

        if (mgrState == ManagerState.MISSING && !base.primaryBackend.managerPackage.isEmpty()) {
            return new RootSnapshot(
                    base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, base.selinuxMode, base.adbSecure, base.adbSecureRisk,
                    base.coexistenceWarning, mgrState,
                    AuthLifecycleState.MANAGER_MISSING, RootStatus.MANAGER_MISSING,
                    IdentityInfo.notVerified(), "",
                    "缺少配套授权管理器（" + base.primaryBackend.managerPackage + " 未安装），"
                            + base.primaryBackend.label + " 无法向普通应用弹出授权窗口（并非用户主动拒绝）。",
                    "请先安装配套的 " + base.primaryBackend.managerPackage + " 授权管理器后再重新验证。",
                    nowMs, base.lastVerifiedAtMs, false, 0L);
        }

        EnvironmentHub.CommandRunner r = runner != null ? runner : EnvironmentHub.DEFAULT_RUNNER;
        long effTimeout = timeoutMs > 0 ? timeoutMs : INTERACTIVE_AUTH_TIMEOUT_MS;
        EnvironmentHub.CmdResult res = r.run(Arrays.asList(base.suBinary, "-c",
                "echo U39_ID_LINE=$(id 2>/dev/null); "
                        + "echo U39_RU=$(id -ru 2>/dev/null || echo ''); "
                        + "echo U39_EU=$(id -u 2>/dev/null || echo ''); "
                        + "echo U39_SELINUX=$(getenforce 2>/dev/null || echo '')"),
                effTimeout);

        IdentityInfo idInfo = parseIdentityOutput(res.exitCode, res.timedOut, res.permissionDenied, res.output);
        String selinux = extractProp(res.output, "U39_SELINUX=");
        if (selinux.isEmpty()) selinux = base.selinuxMode;

        if (idInfo.status == IdentityStatus.TIMEOUT) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning, mgrState,
                    AuthLifecycleState.TIMEOUT, RootStatus.TIMEOUT,
                    idInfo, "",
                    "Root 身份核验超时（已等待 " + (effTimeout / 1000) + " 秒，可能授权弹窗未确认）。已安全中止并保持普通 UID 模式。",
                    "请在系统 Superuser 弹窗允许后重试；拒绝或忽略不影响 UML Alpine 运行。",
                    nowMs, base.lastVerifiedAtMs, false, 0L);
        }

        if (idInfo.status == IdentityStatus.DENIED || isLikelyAuthDenial(res.exitCode, res.permissionDenied, res.output)) {
            boolean wasVerified = base.verifiedInCurrentSession && base.lifecycleState == AuthLifecycleState.VERIFIED;
            AuthLifecycleState denialState = classifyDenialState(base.primaryBackend, mgrState, wasVerified, res.output);
            String detailMsg;
            String hintMsg;
            if (denialState == AuthLifecycleState.MANAGER_MISSING) {
                detailMsg = "授权失败（exit=" + res.exitCode + "）：缺少配套授权管理器 " + base.primaryBackend.managerPackage + "。";
                hintMsg = "请先安装配套授权管理器，切勿将缺少管理器误判为用户主动拒绝。";
            } else if (denialState == AuthLifecycleState.POLICY_DENIED) {
                detailMsg = "策略/SELinux 拒绝（exit=" + res.exitCode + "）：" + truncate(redactSensitive(res.output), 160);
                hintMsg = "检测到系统策略拒绝，请检查 SELinux 或 Root 策略配置。";
            } else if (denialState == AuthLifecycleState.REVOKED) {
                detailMsg = "Root 授权已被撤销（exit=" + res.exitCode + "）：" + truncate(redactSensitive(res.output), 160);
                hintMsg = "请前往对应 Root 管理器重新授予本应用权限后再点击「显式验证 Root」。";
            } else if (denialState == AuthLifecycleState.USER_DENIED) {
                detailMsg = "用户拒绝了 Root 授权（exit=" + res.exitCode + "）：" + truncate(redactSensitive(res.output), 160);
                hintMsg = "已尊重用户拒绝决定（可恢复），不会自动尝试其他后端绕过；如需恢复请在对应 Root 管理器重新授权后重试。";
            } else {
                detailMsg = "Root 授权被拒绝（原因未明，exit=" + res.exitCode + "）：" + truncate(redactSensitive(res.output), 160);
                hintMsg = "未确认是用户手动拒绝（可恢复）；请检查配套 Root 管理器是否已安装并正常运行，随后重试。";
            }
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning, mgrState,
                    denialState, mapToRootStatus(denialState),
                    new IdentityInfo(IdentityStatus.DENIED, null, "", null, "", null, "", null, "", "", res.exitCode, detailMsg),
                    "", detailMsg, hintMsg, nowMs, base.lastVerifiedAtMs, false, 0L);
        }

        if (!idInfo.isFullRoot()) {
            return new RootSnapshot(base.primaryBackend, base.suBinary, base.canonicalSuPath, base.backendVersion,
                    base.detectedCandidates, base.backendCandidates,
                    base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning, mgrState,
                    AuthLifecycleState.IDENTITY_FAILED, RootStatus.IDENTITY_FAILED,
                    idInfo, idInfo.rawLine,
                    "身份验证未通过（" + idInfo.status.label + "）：" + idInfo.reason
                            + (idInfo.rawLine.isEmpty() ? "" : "\n解析行：" + truncate(idInfo.rawLine, 140)),
                    "严格区分真实 UID 与有效 EUID，未将部分特权、普通用户或异常输出误判为完整 Root。",
                    nowMs, base.lastVerifiedAtMs, false, 0L);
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
                base.daemonState, selinux, base.adbSecure, base.adbSecureRisk, base.coexistenceWarning, mgrState,
                AuthLifecycleState.VERIFIED, RootStatus.VERIFIED_UID0,
                idInfo, idInfo.rawLine, detail, hint, nowMs, nowMs, true, 0L);
    }

    /**
     * Distinguishes real su/Root authorization denial from ordinary business command non-zero exit codes.
     */
    static boolean isLikelyAuthDenial(int exitCode, boolean permissionDenied, String output) {
        if (permissionDenied) return true;
        if (exitCode == 0 || output == null) return false;
        String low = output.toLowerCase(Locale.ROOT);
        return low.contains("permission denied")
                || low.contains("not allowed to su")
                || low.contains("su: access denied")
                || low.contains("avc: denied")
                || low.contains("must be suid")
                || low.contains("uid ") && low.contains(" not allowed");
    }

    static boolean isPolicyOrSelinuxDenial(String output) {
        if (output == null) return false;
        String low = output.toLowerCase(Locale.ROOT);
        return low.contains("avc: denied")
                || low.contains("selinux")
                || low.contains("not allowed to su")
                || low.contains("must be suid");
    }

    static AuthLifecycleState classifyDenialState(Backend backend, ManagerState mgrState,
                                                  boolean wasVerified, String output) {
        if (mgrState == ManagerState.MISSING && backend != null && !backend.managerPackage.isEmpty()) {
            return AuthLifecycleState.MANAGER_MISSING;
        }
        if (mgrState == ManagerState.INSTALLED_NOT_LAUNCHABLE && backend != null && !backend.managerPackage.isEmpty()) {
            return AuthLifecycleState.MANAGER_UNAVAILABLE;
        }
        if (isPolicyOrSelinuxDenial(output)) {
            return AuthLifecycleState.POLICY_DENIED;
        }
        if (wasVerified) {
            return AuthLifecycleState.REVOKED;
        }
        if (mgrState == ManagerState.INSTALLED_LAUNCHABLE) {
            return AuthLifecycleState.USER_DENIED;
        }
        return AuthLifecycleState.DENIED_UNKNOWN;
    }

    static String formatAdbWarning(RootSnapshot snap) {
        if (snap == null || !snap.adbSecureRisk) return "";
        return "安全提醒：检测到 ro.adb.secure=0（ADB 免授权直连且可能具备 Root）。请仅连接可信电脑，不要开启无线 ADB。";
    }

    static String redactSensitive(String text) {
        if (text == null) return "";
        return text.replaceAll("(?i)(password|token|secret|authorization)\\s*[:=]\\s*\\S+", "$1=***");
    }

    static RootStatus mapToRootStatus(AuthLifecycleState state) {
        if (state == null) return RootStatus.ABSENT;
        switch (state) {
            case VERIFIED: return RootStatus.VERIFIED_UID0;
            case STALE:
            case RECENTLY_VERIFIED_STALE: return RootStatus.RECENTLY_VERIFIED_STALE;
            case AUTH_PENDING:
            case AWAITING_AUTH: return RootStatus.AWAITING_AUTH;
            case DAEMON_STOPPED:
            case SERVICE_UNAVAILABLE: return RootStatus.DAEMON_STOPPED;
            case MANAGER_MISSING: return RootStatus.MANAGER_MISSING;
            case MANAGER_UNAVAILABLE: return RootStatus.MANAGER_UNAVAILABLE;
            case REVOKED: return RootStatus.REVOKED;
            case USER_DENIED:
            case POLICY_DENIED:
            case DENIED_UNKNOWN:
            case DENIED: return RootStatus.DENIED;
            case TIMEOUT: return RootStatus.TIMEOUT;
            case IDENTITY_FAILED: return RootStatus.IDENTITY_FAILED;
            case ERROR: return RootStatus.ERROR;
            case BACKEND_FOUND:
            case UNCHECKED: return RootStatus.BINARY_FOUND_UNVERIFIED;
            case NO_SU:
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
            case MANAGER_MISSING: return AuthLifecycleState.MANAGER_MISSING;
            case MANAGER_UNAVAILABLE: return AuthLifecycleState.MANAGER_UNAVAILABLE;
            case REVOKED: return AuthLifecycleState.REVOKED;
            case DENIED: return AuthLifecycleState.DENIED;
            case TIMEOUT: return AuthLifecycleState.TIMEOUT;
            case IDENTITY_FAILED: return AuthLifecycleState.IDENTITY_FAILED;
            case ERROR: return AuthLifecycleState.ERROR;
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
