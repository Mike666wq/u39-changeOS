package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 1.7 (1.6 completion): Cross-environment unified hub for UML Alpine, Debian Chroot,
 * and Android Host / Root identity separation with recoverable permission-denied handling.
 *
 * Strictly read-only by default; NEVER silently invokes su or modifies SELinux/system files.
 */
final class EnvironmentHub {
    static final String DEBIAN_CTL_PATH = "/data/local/u39ctl";
    static final String DEBIAN_ROOT_PATH = "/data/local/linux/deb13";
    static final String DEBIAN_SHARED_PATH = "/storage/emulated/0/U39-Shared";
    static final String PKG_DEBIAN_MANAGER = "local.u39.manager";
    static final String PKG_TERMUX = "com.termux";

    static final List<String> DEFAULT_SU_CANDIDATES = RootManager.DEFAULT_CANDIDATES;

    enum EnvId {
        UML_ALPINE,
        DEBIAN_CHROOT,
        ANDROID_HOST
    }

    enum AccessState {
        READY("运行中 / 可用"),
        STOPPED("已停机"),
        PERMISSION_DENIED("权限受限（可恢复）"),
        ABSENT("未部署"),
        ERROR("探测异常"),
        UNKNOWN("未知");

        final String label;
        AccessState(String label) { this.label = label; }
    }

    static final class CmdResult {
        final int exitCode;
        final String output;
        final boolean timedOut;
        final boolean permissionDenied;

        CmdResult(int exitCode, String output, boolean timedOut, boolean permissionDenied) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.timedOut = timedOut;
            this.permissionDenied = permissionDenied;
        }
    }

    interface CommandRunner {
        CmdResult run(List<String> cmd, long timeoutMs);
    }

    static final class EnvSnapshot {
        final EnvId id;
        final String title;
        final String identity;
        final String realPath;
        final AccessState state;
        final String statusText;
        final String detail;
        final String recoveryHint;
        final long checkedAtMs;

        EnvSnapshot(EnvId id, String title, String identity, String realPath,
                    AccessState state, String statusText, String detail,
                    String recoveryHint, long checkedAtMs) {
            this.id = id;
            this.title = title;
            this.identity = identity;
            this.realPath = realPath;
            this.state = state;
            this.statusText = statusText;
            this.detail = detail;
            this.recoveryHint = recoveryHint;
            this.checkedAtMs = checkedAtMs;
        }
    }

    static final CommandRunner DEFAULT_RUNNER = (cmd, timeoutMs) -> {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            final Process pRef = proc;
            Thread reader = new Thread(() -> {
                try (InputStream is = pRef.getInputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    int total = 0;
                    while ((n = is.read(buf)) != -1) {
                        if (total < 16384) {
                            int take = Math.min(n, 16384 - total);
                            baos.write(buf, 0, take);
                            total += take;
                        }
                    }
                } catch (IOException ignored) {}
            }, "u39-env-probe");
            reader.start();
            boolean finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(300);
                return new CmdResult(-1, new String(baos.toByteArray(), StandardCharsets.UTF_8).trim(), true, false);
            }
            reader.join(500);
            int code = proc.exitValue();
            String out = new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
            boolean denied = isPermissionDenied(code, out);
            return new CmdResult(code, out, false, denied);
        } catch (SecurityException e) {
            return new CmdResult(126, "Permission denied: " + e.getMessage(), false, true);
        } catch (IOException e) {
            String msg = e.getMessage() == null ? "IO error" : e.getMessage();
            return new CmdResult(126, msg, false, isPermissionDenied(126, msg));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (proc != null) proc.destroyForcibly();
            return new CmdResult(-1, "Interrupted", true, false);
        }
    };

    static boolean isPermissionDenied(int exitCode, String output) {
        String low = output == null ? "" : output.toLowerCase(Locale.ROOT);
        return exitCode == 126
                || low.contains("permission denied")
                || low.contains("error permission")
                || low.contains("operation not permitted")
                || low.contains("not allowed")
                || low.contains("access denied")
                || low.contains("unauthorized")
                || low.contains("denied");
    }

    static String detectSuBinary(List<String> candidates) {
        if (candidates == null) return null;
        for (String path : candidates) {
            if (path == null || path.trim().isEmpty()) continue;
            File f = new File(path);
            if (f.exists() && f.isFile()) return path;
        }
        return null;
    }

    static EnvSnapshot probeUml(File homeDir, long diskBytes, boolean running, boolean ready,
                                boolean ptyReady, int cpus, int memMb, String appUid, long nowMs) {
        String homePath = homeDir == null ? "files" : homeDir.getAbsolutePath();
        String diskText = diskBytes > 0 ? String.format(Locale.US, "%.1f GiB", diskBytes / (1024.0 * 1024.0 * 1024.0)) : "未初始化";
        String identity = "宿主普通应用 (" + safeStr(appUid, "untrusted_app") + ") → UML 客体内部 Root (root@u39-uml，与 Android 宿主 Root 隔离)";
        String realPath = homePath + "/data.img（" + diskText + "）→ 客体 /persist";
        AccessState state;
        String statusText;
        String detail;
        String recovery;
        if (running && ready) {
            state = AccessState.READY;
            statusText = "UML 运行中 · " + cpus + " 核 / " + memMb + " MiB · " + (ptyReady ? "PTY 就绪" : "控制通道连接中");
            detail = "普通应用 UID 启动，不依赖 Android Root，不修改 SELinux。";
            recovery = "";
        } else if (running) {
            state = AccessState.READY;
            statusText = "UML 启动/状态切换中 · " + cpus + " 核 / " + memMb + " MiB";
            detail = "等待客体 Docker 与 PTY 就绪。";
            recovery = "";
        } else {
            state = AccessState.STOPPED;
            statusText = "UML 已关机（配置 " + cpus + " 核 / " + memMb + " MiB）";
            detail = "停机态可安全执行数据盘扩容、离线检查与完整备份。";
            recovery = "点击下方「启动 Linux」即可免 Root 启动隔离 Alpine + Docker 环境。";
        }
        return new EnvSnapshot(EnvId.UML_ALPINE, "UML Alpine Linux（本应用托管 · 免 Root）",
                identity, realPath, state, statusText, detail, recovery, nowMs);
    }

    static EnvSnapshot probeAndroid(File appFilesDir, String suBinary, boolean hasDebianManagerApp,
                                    boolean hasTermuxApp, CommandRunner runner, long nowMs) {
        CommandRunner r = runner != null ? runner : DEFAULT_RUNNER;
        CmdResult res = r.run(Arrays.asList("/system/bin/sh", "-c",
                "echo UID=$(id -u 2>/dev/null || echo ?); echo ID=$(id 2>/dev/null || echo ?); "
                        + "echo KERNEL=$(uname -r 2>/dev/null || echo ?); "
                        + "echo SELINUX=$(getenforce 2>/dev/null || echo Enforcing/Restricted)"), 3000);
        String uidLine = extractField(res.output, "ID=", "untrusted_app");
        String kernel = extractField(res.output, "KERNEL=", "Linux 4.4");
        String selinux = extractField(res.output, "SELINUX=", "Enforcing");
        String suStatus = suBinary != null
                ? ("检测到 " + suBinary + "（默认未提权）")
                : "未检测到 su（纯非 Root 模式）";
        String companion = "协同工具："
                + (hasDebianManagerApp ? "U39-Console 已安装" : "U39-Console 未安装")
                + " · "
                + (hasTermuxApp ? "Termux 已安装" : "Termux 未安装");

        String identity = "Android 应用沙箱: " + uidLine + " | 宿主 Root: " + suStatus;
        String realPath = "应用私有目录: " + (appFilesDir != null ? appFilesDir.getAbsolutePath() : "N/A")
                + " · 共享目录: /storage/emulated/0";
        String statusText = "Android 宿主正常 · 内核 " + kernel + " · SELinux " + selinux;
        String detail = companion + "。本应用绝不自动提权或修改 SELinux / 系统代理 / 宿主内核。";
        String recovery = suBinary != null
                ? "如需核验 Root 权限，请手动点击下方「按需测试 Root 身份」；拒绝授权后会自动保持安全沙箱模式。"
                : "当前以标准非 Root 沙箱运行，UML Alpine 全部功能可正常使用。";
        return new EnvSnapshot(EnvId.ANDROID_HOST, "Android 宿主环境与身份隔离",
                identity, realPath, AccessState.READY, statusText, detail, recovery, nowMs);
    }

    static EnvSnapshot probeDebian(boolean allowRootProbe, String suBinary,
                                   boolean hasDebianManagerApp, CommandRunner runner, long nowMs) {
        return probeDebian(allowRootProbe, suBinary, hasDebianManagerApp, runner,
                RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, null, nowMs);
    }

    static EnvSnapshot probeDebian(boolean allowRootProbe, String suBinary,
                                   boolean hasDebianManagerApp, CommandRunner runner,
                                   long timeoutMs, RootManager.StateController rootController, long nowMs) {
        CommandRunner r = runner != null ? runner : DEFAULT_RUNNER;
        String identity = "Debian Chroot root（独立挂载命名空间，经 u39ctl 管理，与 UML/Android 隔离）";
        String realPath = DEBIAN_ROOT_PATH + "（控制脚本 " + DEBIAN_CTL_PATH + " · 共享 " + DEBIAN_SHARED_PATH + "）";

        if (!allowRootProbe) {
            // Safe non-root probe: check if /data/local/u39ctl or /data/local/linux/deb13 is readable by app UID.
            CmdResult nonRoot = r.run(Arrays.asList("/system/bin/sh", "-c",
                    "ls -ld " + DEBIAN_CTL_PATH + " " + DEBIAN_ROOT_PATH + " 2>&1"), 2500);
            if (nonRoot.permissionDenied || nonRoot.exitCode != 0) {
                String out = nonRoot.output.isEmpty() ? "Permission denied (/data/local 受 SELinux 保护)" : nonRoot.output;
                String hint = "普通应用 UID 无权直接访问 /data/local；"
                        + (suBinary != null ? "可点击「按需 Root 探测状态」通过 " + suBinary + " 只读查询 u39ctl，" : "")
                        + (hasDebianManagerApp ? "或点击「打开原 Debian 管理器」切换至 " + PKG_DEBIAN_MANAGER + "。" : "亦可继续使用免 Root 的 UML Alpine 环境。");
                return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                        identity, realPath, AccessState.PERMISSION_DENIED,
                        "普通应用沙箱无权直接读取 /data/local（预期隔离）",
                        "只读探测输出：" + truncate(out, 180),
                        hint, nowMs);
            }
            return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                    identity, realPath, AccessState.UNKNOWN,
                    "检测到 Debian 路径存在（尚未执行 Root 状态查询）",
                    truncate(nonRoot.output, 180),
                    "点击「按需 Root 探测状态」可只读查询 deb13 运行状态。", nowMs);
        }

        // Explicit user-requested read-only Root probe
        if (suBinary == null || suBinary.trim().isEmpty()) {
            return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                    identity, realPath, AccessState.PERMISSION_DENIED,
                    "未找到可用的 su 二进制，无法执行 Root 探测",
                    "已安全回退至普通 UID 模式，不影响 UML Alpine Linux 使用。",
                    hasDebianManagerApp ? "可尝试直接打开原 Debian 管理器（" + PKG_DEBIAN_MANAGER + "）。"
                            : "如需免 Root Linux 容器，请直接使用 UML Alpine 环境。", nowMs);
        }

        long effTimeout = timeoutMs > 0 ? timeoutMs : RootManager.INTERACTIVE_AUTH_TIMEOUT_MS;
        CmdResult rootRes = r.run(Arrays.asList(suBinary, "-c",
                "if [ -x " + DEBIAN_CTL_PATH + " ]; then /system/bin/sh " + DEBIAN_CTL_PATH
                        + " status deb13 2>&1; else echo NO_U39CTL; fi; "
                        + "ls -d /data/local/linux/deb13 /data/local/linux/deb12 /data/local/linux/ubu22 2>/dev/null || true"),
                effTimeout);
        if (rootController != null) {
            rootController.recordOperationOutcome(
                    RootManager.classifyBackend(suBinary, ""), suBinary,
                    rootRes.exitCode, rootRes.timedOut, rootRes.permissionDenied,
                    rootRes.output, "Debian Root探测", nowMs);
        }
        if (rootRes.timedOut) {
            return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                    identity, realPath, AccessState.PERMISSION_DENIED,
                    "Root 探测超时（可能等待授权未确认）",
                    "已自动取消探测并恢复安全状态，无残留进程。",
                    "如弹出 Superuser 授权窗请点击允许后重试，或直接打开原 Debian 管理器。", nowMs);
        }
        if (rootRes.permissionDenied || rootRes.exitCode != 0) {
            return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                    identity, realPath, AccessState.PERMISSION_DENIED,
                    "Root 授权被拒绝（已安全回退，可恢复）",
                    "返回码=" + rootRes.exitCode + " · " + truncate(rootRes.output, 160),
                    "未获得 Root 授权不影响 UML Linux；可在系统 PHH Superuser 授予本应用权限后重试，或使用原 Debian 管理器。", nowMs);
        }

        String out = rootRes.output;
        List<String> foundDistros = new ArrayList<>();
        for (String line : out.split("\\r?\\n")) {
            String t = line.trim();
            if (t.startsWith("/data/local/linux/")) foundDistros.add(t);
        }
        String distrosDesc = foundDistros.isEmpty() ? "未发现 /data/local/linux/* 目录" : "已发现根目录：" + String.join(", ", foundDistros);

        if (out.contains("RUNNING")) {
            return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                    identity, realPath, AccessState.READY,
                    "Debian 13 (deb13) 运行中",
                    distrosDesc + " · u39ctl status=RUNNING",
                    hasDebianManagerApp ? "可点击「打开原 Debian 管理器」进入完整 Debian 控制台。" : "", nowMs);
        }
        if (out.contains("STOPPED")) {
            return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                    identity, realPath, AccessState.STOPPED,
                    "Debian 13 (deb13) 已停止",
                    distrosDesc + " · u39ctl status=STOPPED",
                    hasDebianManagerApp ? "保留原有 Debian 环境；需要时可通过原 Debian 管理器启动。" : "", nowMs);
        }
        if (out.contains("ABSENT") || out.contains("NO_U39CTL")) {
            return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                    identity, realPath, AccessState.ABSENT,
                    "未检测到已安装的 Debian Chroot（" + (out.contains("NO_U39CTL") ? "缺少 u39ctl" : "ABSENT") + "）",
                    distrosDesc,
                    "当前设备可直接使用免 Root 的 UML Alpine Linux 容器环境。", nowMs);
        }
        return new EnvSnapshot(EnvId.DEBIAN_CHROOT, "Debian Chroot 环境",
                identity, realPath, AccessState.UNKNOWN,
                "已获取只读输出（状态未匹配标准关键字）",
                truncate(out, 200),
                "请检查 /data/local/u39ctl 或通过原 Debian 管理器核实。", nowMs);
    }

    static String runAndroidSandboxDiag(CommandRunner runner) {
        CommandRunner r = runner != null ? runner : DEFAULT_RUNNER;
        CmdResult res = r.run(Arrays.asList("/system/bin/sh", "-c",
                "echo '=== Android 应用沙箱（免 Root）==='; id; pwd; uname -a; getenforce 2>&1 || true; df -h /data 2>/dev/null | head -n 3"),
                3000);
        if (res.timedOut) return "宿主只读自检超时（已安全中止）。";
        return res.output.isEmpty() ? ("exit=" + res.exitCode) : res.output;
    }

    static String probeAndroidRootExplicit(String suBinary, CommandRunner runner) {
        RootManager.Backend b = RootManager.classifyBackend(suBinary, "");
        RootManager.RootSnapshot base = new RootManager.RootSnapshot(
                b, suBinary,
                (suBinary == null || suBinary.trim().isEmpty())
                        ? Collections.emptyList()
                        : Collections.singletonList(suBinary),
                "", "", false, false,
                (suBinary == null || suBinary.trim().isEmpty())
                        ? RootManager.RootStatus.ABSENT
                        : RootManager.RootStatus.BINARY_FOUND_UNVERIFIED,
                "", "", "", System.currentTimeMillis());
        RootManager.RootSnapshot verified = RootManager.verifyExplicit(base, runner, System.currentTimeMillis());
        if (verified.lifecycleState == RootManager.AuthLifecycleState.VERIFIED) {
            return verified.detail;
        }
        return verified.lifecycleState.label + "\n" + verified.detail
                + (verified.recoveryHint.isEmpty() ? "" : "\n建议：" + verified.recoveryHint);
    }

    enum DebianAction {
        START("启动 Debian 13"),
        STOP("停止 Debian 13"),
        HEALTH("挂载点健康检查");

        final String label;
        DebianAction(String label) { this.label = label; }
    }

    static final class DebianActionResult {
        final DebianAction action;
        final boolean ok;
        final AccessState state;
        final String summary;
        final String rawOutput;
        final boolean timedOut;
        final boolean permissionDenied;

        DebianActionResult(DebianAction action, boolean ok, AccessState state, String summary,
                           String rawOutput, boolean timedOut, boolean permissionDenied) {
            this.action = action;
            this.ok = ok;
            this.state = state;
            this.summary = summary == null ? "" : summary;
            this.rawOutput = rawOutput == null ? "" : rawOutput;
            this.timedOut = timedOut;
            this.permissionDenied = permissionDenied;
        }
    }

    enum MemLevel {
        OK("充裕"),
        WARN("偏紧"),
        CRITICAL("告急"),
        UNKNOWN("未知");

        final String label;
        MemLevel(String label) { this.label = label; }
    }

    static final class HostMemorySnapshot {
        final long totalKb;
        final long availableKb;
        final long freeKb;
        final long cachedKb;
        final MemLevel level;

        HostMemorySnapshot(long totalKb, long availableKb, long freeKb, long cachedKb, MemLevel level) {
            this.totalKb = totalKb;
            this.availableKb = availableKb;
            this.freeKb = freeKb;
            this.cachedKb = cachedKb;
            this.level = level;
        }

        int totalMb() { return totalKb > 0 ? (int) (totalKb / 1024L) : 0; }
        int availableMb() { return availableKb > 0 ? (int) (availableKb / 1024L) : 0; }

        String formatSummary() {
            if (totalKb <= 0) return "宿主内存：未读取";
            double availGiB = availableKb / (1024.0 * 1024.0);
            double totalGiB = totalKb / (1024.0 * 1024.0);
            return String.format(Locale.US, "宿主可用内存：%.2f / %.2f GiB [%s]", availGiB, totalGiB, level.label);
        }
    }

    static HostMemorySnapshot parseMemInfo(String text) {
        if (text == null || text.trim().isEmpty()) {
            return new HostMemorySnapshot(0, 0, 0, 0, MemLevel.UNKNOWN);
        }
        long total = extractKb(text, "MemTotal:");
        long avail = extractKb(text, "MemAvailable:");
        long free = extractKb(text, "MemFree:");
        long cached = extractKb(text, "Cached:");
        if (avail <= 0 && (free > 0 || cached > 0)) avail = free + cached;
        if (total <= 0) return new HostMemorySnapshot(0, 0, 0, 0, MemLevel.UNKNOWN);
        long availMb = avail / 1024L;
        MemLevel level = availMb < 512 ? MemLevel.CRITICAL
                : (availMb < 1024 ? MemLevel.WARN : MemLevel.OK);
        return new HostMemorySnapshot(total, avail, free, cached, level);
    }

    static HostMemorySnapshot readHostMemory() {
        File f = new File("/proc/meminfo");
        if (!f.exists() || !f.canRead()) return new HostMemorySnapshot(0, 0, 0, 0, MemLevel.UNKNOWN);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            int count = 0;
            while ((line = br.readLine()) != null && count < 12) {
                sb.append(line).append('\n');
                count++;
            }
            return parseMemInfo(sb.toString());
        } catch (IOException e) {
            return new HostMemorySnapshot(0, 0, 0, 0, MemLevel.UNKNOWN);
        }
    }

    private static long extractKb(String text, String key) {
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (t.startsWith(key)) {
                String rest = t.substring(key.length()).trim();
                String[] parts = rest.split("\\s+");
                if (parts.length > 0) {
                    try { return Long.parseLong(parts[0]); } catch (NumberFormatException ignored) {}
                }
            }
        }
        return 0L;
    }

    /**
     * v4.3 Controlled Debian 13 Chroot actions via existing /data/local/u39ctl (fixed actions only).
     * Reports Root auth outcomes back to rootController to prevent stale VERIFIED caches.
     */
    static DebianActionResult controlDebian(DebianAction action, String suBinary,
                                            CommandRunner runner, long timeoutMs,
                                            RootManager.StateController rootController, long nowMs) {
        CommandRunner r = runner != null ? runner : DEFAULT_RUNNER;
        if (suBinary == null || suBinary.trim().isEmpty()) {
            return new DebianActionResult(action, false, AccessState.PERMISSION_DENIED,
                    "未检测到可用 Android Root 后端，无法执行 " + action.label, "", false, true);
        }
        String cmd;
        long effTimeout;
        if (action == DebianAction.START) {
            cmd = "if [ -x " + DEBIAN_CTL_PATH + " ]; then /system/bin/sh " + DEBIAN_CTL_PATH + " start deb13 2>&1; else echo NO_U39CTL; exit 2; fi";
            effTimeout = Math.max(timeoutMs, 18_000L);
        } else if (action == DebianAction.STOP) {
            cmd = "if [ -x " + DEBIAN_CTL_PATH + " ]; then /system/bin/sh " + DEBIAN_CTL_PATH + " stop deb13 2>&1; else echo NO_U39CTL; exit 2; fi";
            effTimeout = Math.max(timeoutMs, 18_000L);
        } else {
            cmd = "echo STATUS=$(if [ -x " + DEBIAN_CTL_PATH + " ]; then /system/bin/sh " + DEBIAN_CTL_PATH + " status deb13 2>&1; else echo NO_U39CTL; fi); "
                    + "echo LIVE=$(cat /data/local/.u39-deb13/live 2>/dev/null || echo NONE); "
                    + "echo DIR=$(ls -ld " + DEBIAN_ROOT_PATH + " 2>/dev/null || echo MISSING); "
                    + "echo SHARED=$(ls -ld " + DEBIAN_SHARED_PATH + " 2>/dev/null || echo MISSING); "
                    + "echo MOUNTS=$(awk '$5 ~ \"deb13\" {print $5}' /proc/mounts 2>/dev/null | tr '\\n' ' '); "
                    + "echo DF=$(df -h /data 2>/dev/null | tail -n 1)";
            effTimeout = timeoutMs > 0 ? timeoutMs : RootManager.COMMAND_TIMEOUT_MS;
        }
        CmdResult res = r.run(Arrays.asList(suBinary, "-c", cmd), effTimeout);
        if (rootController != null) {
            rootController.recordOperationOutcome(
                    RootManager.classifyBackend(suBinary, ""), suBinary,
                    res.exitCode, res.timedOut, res.permissionDenied,
                    res.output, "Debian " + action.label, nowMs);
        }
        if (res.timedOut) {
            return new DebianActionResult(action, false, AccessState.PERMISSION_DENIED,
                    action.label + "超时（已中止，请确认是否弹出授权窗）", res.output, true, false);
        }
        if (res.permissionDenied || res.exitCode != 0) {
            return new DebianActionResult(action, false,
                    res.permissionDenied ? AccessState.PERMISSION_DENIED : AccessState.ERROR,
                    action.label + "失败（exit=" + res.exitCode + "）：" + truncate(res.output, 160),
                    res.output, false, res.permissionDenied);
        }
        String out = res.output;
        if (action == DebianAction.START) {
            boolean running = out.contains("RUNNING");
            return new DebianActionResult(action, running, running ? AccessState.READY : AccessState.ERROR,
                    running ? "Debian 13 (deb13) 已启动并在独立挂载命名空间运行" : ("启动输出异常：" + truncate(out, 160)),
                    out, false, false);
        }
        if (action == DebianAction.STOP) {
            boolean stopped = out.contains("STOPPED");
            return new DebianActionResult(action, stopped, stopped ? AccessState.STOPPED : AccessState.ERROR,
                    stopped ? "Debian 13 (deb13) 已安全停止并清理命名空间进程" : ("停止输出异常：" + truncate(out, 160)),
                    out, false, false);
        }
        String status = extractField(out, "STATUS=", "UNKNOWN");
        String live = extractField(out, "LIVE=", "NONE");
        String dir = extractField(out, "DIR=", "MISSING");
        String shared = extractField(out, "SHARED=", "MISSING");
        String mounts = extractField(out, "MOUNTS=", "");
        String df = extractField(out, "DF=", "");
        AccessState st = status.contains("RUNNING") ? AccessState.READY
                : (status.contains("STOPPED") ? AccessState.STOPPED
                : (status.contains("ABSENT") || status.contains("NO_U39CTL") ? AccessState.ABSENT : AccessState.UNKNOWN));
        String summary = "状态=" + status
                + " | Keeper=" + live
                + "\n根目录=" + dir
                + "\n共享目录=" + shared
                + (mounts.isEmpty() ? "\n命名空间外无残留 deb13 挂载（符合 private 隔离预期）" : ("\n挂载点=" + mounts))
                + (df.isEmpty() ? "" : ("\n/data 空间=" + df));
        return new DebianActionResult(action, true, st, summary, out, false, false);
    }

    private static String extractField(String text, String prefix, String fallback) {
        if (text == null) return fallback;
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (t.startsWith(prefix)) {
                String v = t.substring(prefix.length()).trim();
                if (!v.isEmpty()) return v;
            }
        }
        return fallback;
    }

    private static String safeStr(String s, String fallback) {
        return (s == null || s.trim().isEmpty()) ? fallback : s.trim();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
