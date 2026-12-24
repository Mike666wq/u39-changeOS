package local.u39.containers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * v4.2 Local interactive shell session for non-UML terminal types:
 * - ANDROID_SHELL: normal app-UID /system/bin/sh (never calls su)
 * - ANDROID_ROOT: explicit Android Host Root shell via RootManager selected backend,
 *   requiring an in-session uid=0 && euid=0 handshake BEFORE marking CONNECTED or sending user commands.
 * - DEBIAN_CHROOT: Debian Chroot shell via RootManager selected backend,
 *   requiring the same in-session uid=0 && euid=0 handshake BEFORE executing chroot.
 * Strictly isolated from UML Guest PTY sessions.
 */
final class LocalShellSession implements TerminalWriteQueue.ByteSink {
    enum HandshakeStage {
        IDLE("空闲"),
        REQUESTING_ROOT("请求宿主 Root"),
        VERIFYING_ANDROID_ROOT("核验 Android Root"),
        CHECKING_DEBIAN("检查 Debian 状态"),
        ENTERING_DEBIAN("进入 Debian 空间"),
        VERIFYING_DEBIAN("核验 Debian 身份"),
        CONNECTED("已连接"),
        FAILED("失败"),
        DISCONNECTED("已断开");

        final String label;
        HandshakeStage(String label) { this.label = label; }
    }

    interface StageListener {
        void onStage(HandshakeStage stage, String detail);
    }

    interface Listener {
        void onData(byte[] data, int length);
        void onClose();
    }

    static final class DebianIdentityInfo {
        final boolean verified;
        final String osId;
        final String prettyName;
        final String debianVersion;
        final String userLine;
        final boolean nonRootUser;
        final String reason;

        DebianIdentityInfo(boolean verified, String osId, String prettyName, String debianVersion,
                           String userLine, boolean nonRootUser, String reason) {
            this.verified = verified;
            this.osId = osId == null ? "" : osId;
            this.prettyName = prettyName == null ? "" : prettyName;
            this.debianVersion = debianVersion == null ? "" : debianVersion;
            this.userLine = userLine == null ? "" : userLine;
            this.nonRootUser = nonRootUser;
            this.reason = reason == null ? "" : reason;
        }

        String formatSummary() {
            String os = !prettyName.isEmpty() ? prettyName : (!debianVersion.isEmpty() ? "Debian " + debianVersion : "Debian");
            return os + (userLine.isEmpty() ? "" : (" · " + userLine));
        }
    }

    /**
     * Structured failure thrown when an Android Root / Debian Chroot session fails
     * in-session identity verification (denial, timeout, non-root, partial privilege, Debian failure, or early exit).
     */
    static final class HandshakeException extends IOException {
        final int exitCode;
        final boolean timedOut;
        final boolean permissionDenied;
        final String rawOutput;
        final RootManager.IdentityInfo identity;
        final HandshakeStage failedStage;

        HandshakeException(String message, int exitCode, boolean timedOut, boolean permissionDenied,
                           String rawOutput, RootManager.IdentityInfo identity) {
            this(message, exitCode, timedOut, permissionDenied, rawOutput, identity, HandshakeStage.VERIFYING_ANDROID_ROOT);
        }

        HandshakeException(String message, int exitCode, boolean timedOut, boolean permissionDenied,
                           String rawOutput, RootManager.IdentityInfo identity, HandshakeStage failedStage) {
            super(message);
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.permissionDenied = permissionDenied;
            this.rawOutput = rawOutput == null ? "" : rawOutput;
            this.identity = identity;
            this.failedStage = failedStage == null ? HandshakeStage.FAILED : failedStage;
        }
    }

    private final Process process;
    private final OutputStream out;
    private final boolean ptyMode;
    private final RootManager.IdentityInfo verifiedIdentity;
    private final DebianIdentityInfo verifiedDebian;
    private volatile boolean closed;

    private LocalShellSession(Process process, InputStream in, Listener listener,
                              String banner, boolean ptyMode, RootManager.IdentityInfo verifiedIdentity,
                              DebianIdentityInfo verifiedDebian) {
        this.process = process;
        this.out = process.getOutputStream();
        this.ptyMode = ptyMode;
        this.verifiedIdentity = verifiedIdentity;
        this.verifiedDebian = verifiedDebian;
        if (banner != null && !banner.isEmpty() && listener != null) {
            byte[] b = banner.getBytes(StandardCharsets.UTF_8);
            listener.onData(b, b.length);
        }
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[4096];
            try {
                int n;
                while (!closed && (n = in.read(buf)) >= 0) {
                    if (n > 0 && listener != null) {
                        listener.onData(buf, n);
                    }
                }
            } catch (IOException ignored) {
            } finally {
                closed = true;
                try { in.close(); } catch (IOException ignored) {}
                if (listener != null) listener.onClose();
            }
        }, "u39-local-shell");
        reader.setDaemon(true);
        reader.start();
    }

    RootManager.IdentityInfo getVerifiedIdentity() {
        return verifiedIdentity;
    }

    DebianIdentityInfo getVerifiedDebian() {
        return verifiedDebian;
    }

    boolean isPty() {
        return ptyMode;
    }

    private static boolean hasExecutablePtyHelper(String ptyHelperPath) {
        if (ptyHelperPath == null || ptyHelperPath.trim().isEmpty()) return false;
        java.io.File f = new java.io.File(ptyHelperPath);
        return f.isFile() && f.canExecute();
    }

    private static void writeFramedBytes(OutputStream out, byte[] bytes) throws IOException {
        int offset = 0;
        while (offset < bytes.length) {
            int chunk = Math.min(4096, bytes.length - offset);
            out.write(0x00);
            out.write((chunk >>> 8) & 0xff);
            out.write(chunk & 0xff);
            out.write(bytes, offset, chunk);
            offset += chunk;
        }
        out.flush();
    }

    static LocalShellSession open(TerminalSessionManager.Kind kind,
                                  int cols,
                                  int rows,
                                  String suPath,
                                  String backendLabel,
                                  String chrootDir,
                                  Listener listener) throws IOException {
        return open(kind, cols, rows, suPath, backendLabel, chrootDir,
                RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, null, listener);
    }

    static LocalShellSession open(TerminalSessionManager.Kind kind,
                                  int cols,
                                  int rows,
                                  String suPath,
                                  String backendLabel,
                                  String chrootDir,
                                  long handshakeTimeoutMs,
                                  Listener listener) throws IOException {
        return open(kind, cols, rows, suPath, backendLabel, chrootDir,
                handshakeTimeoutMs, null, listener);
    }

    static LocalShellSession open(TerminalSessionManager.Kind kind,
                                  int cols,
                                  int rows,
                                  String suPath,
                                  String backendLabel,
                                  String chrootDir,
                                  long handshakeTimeoutMs,
                                  String ptyHelperPath,
                                  Listener listener) throws IOException {
        return open(kind, cols, rows, suPath, backendLabel, chrootDir,
                handshakeTimeoutMs, ptyHelperPath, null, listener);
    }

    static LocalShellSession open(TerminalSessionManager.Kind kind,
                                  int cols,
                                  int rows,
                                  String suPath,
                                  String backendLabel,
                                  String chrootDir,
                                  long handshakeTimeoutMs,
                                  String ptyHelperPath,
                                  StageListener stageListener,
                                  Listener listener) throws IOException {
        boolean usePty = hasExecutablePtyHelper(ptyHelperPath);
        int effCols = Math.max(40, cols);
        int effRows = Math.max(12, rows);

        if (kind == TerminalSessionManager.Kind.ANDROID_SHELL) {
            ProcessBuilder pb = usePty
                    ? new ProcessBuilder(ptyHelperPath, String.valueOf(effCols), String.valueOf(effRows), "/system/bin/sh", "-i")
                    : new ProcessBuilder("/system/bin/sh");
            configureEnv(pb, effCols, effRows);
            Process proc = pb.start();
            String banner = usePty
                    ? "\u001b[32m[Android 本地终端 · 真 PTY · 支持 Tab 补全 / 历史 / Ctrl+C]\u001b[0m\r\n"
                    : "\u001b[36m[Android 普通应用终端 · 非 Root · 管道模式]\u001b[0m\r\n";
            notifyStage(stageListener, HandshakeStage.CONNECTED, "Android 普通");
            LocalShellSession session = new LocalShellSession(proc, proc.getInputStream(), listener, banner, usePty, null, null);
            if (!usePty) {
                session.write("id; pwd\n");
            }
            return session;
        }

        if (kind != TerminalSessionManager.Kind.ANDROID_ROOT
                && kind != TerminalSessionManager.Kind.DEBIAN_CHROOT) {
            throw new IOException("不支持的本地会话类型: " + kind);
        }

        if (suPath == null || suPath.trim().isEmpty()) {
            throw new IOException(kind == TerminalSessionManager.Kind.DEBIAN_CHROOT
                    ? "进入 Debian Chroot 需要可用的 Android 宿主 Root 后端"
                    : "未检测到可用的 Android Root 后端（su 路径为空）");
        }

        // Stage 1: REQUESTING_ROOT
        notifyStage(stageListener, HandshakeStage.REQUESTING_ROOT, backendLabel);
        ProcessBuilder pb = usePty
                ? new ProcessBuilder(ptyHelperPath, String.valueOf(effCols), String.valueOf(effRows), suPath)
                : new ProcessBuilder(suPath);
        configureEnv(pb, effCols, effRows);
        Process proc = pb.start();
        InputStream in = proc.getInputStream();
        OutputStream out = proc.getOutputStream();

        // Stage 2: VERIFYING_ANDROID_ROOT
        notifyStage(stageListener, HandshakeStage.VERIFYING_ANDROID_ROOT, "uid=0/euid=0");
        String nonce = Long.toHexString(System.nanoTime());
        String endMarker = "U39_HS_END_" + nonce;
        String probeCmd = "echo U39_HS_BEGIN_''" + nonce
                + "; echo U39_ID_LINE=$(id 2>/dev/null)"
                + "; echo U39_RU=$(id -ru 2>/dev/null || echo '')"
                + "; echo U39_EU=$(id -u 2>/dev/null || echo '')"
                + "; echo U39_HS_END_''" + nonce + "\n";

        byte[] probeBytes = probeCmd.getBytes(StandardCharsets.UTF_8);
        if (!usePty) {
            try {
                out.write(probeBytes);
                out.flush();
            } catch (IOException writeErr) {
                // Process may have exited immediately with Permission denied; still drain output below
            }
        }

        long effTimeout = handshakeTimeoutMs > 0 ? handshakeTimeoutMs : RootManager.INTERACTIVE_AUTH_TIMEOUT_MS;
        HandshakeReadResult hs = readUntilMarkerOrClose(proc, in, out, probeBytes, usePty, endMarker, effTimeout);

        RootManager.IdentityInfo idInfo = verifyHandshakeBlock(
                hs.text, nonce, hs.exitCode, hs.timedOut, hs.permissionDenied);

        if (hs.timedOut || hs.permissionDenied || !idInfo.isFullRoot() || !proc.isAlive()) {
            destroyQuietly(proc, in, out);
            notifyStage(stageListener, HandshakeStage.FAILED, "Android Root 核验未通过");
            String msg;
            if (hs.timedOut) {
                msg = "Android Root 会话握手超时（已等待 " + (effTimeout / 1000) + " 秒，未收到 uid=0/euid=0 确认，已中止）";
            } else if (hs.permissionDenied || idInfo.status == RootManager.IdentityStatus.DENIED) {
                msg = "Android Root 授权被拒绝（exit=" + hs.exitCode + "）：" + safeSummary(hs.text);
            } else if (!idInfo.isFullRoot()) {
                msg = "会话身份核验未通过（" + idInfo.status.label + "）：" + idInfo.reason;
            } else {
                msg = "Root 会话在握手阶段异常退出（exit=" + hs.exitCode + "）";
            }
            throw new HandshakeException(msg, hs.exitCode, hs.timedOut,
                    hs.permissionDenied || idInfo.status == RootManager.IdentityStatus.DENIED,
                    hs.text, idInfo, HandshakeStage.VERIFYING_ANDROID_ROOT);
        }

        // Host Root Handshake PASSED with real uid=0 && euid=0 in this exact process!
        if (kind == TerminalSessionManager.Kind.DEBIAN_CHROOT) {
            String dir = (chrootDir == null || chrootDir.isEmpty())
                    ? EnvironmentHub.DEBIAN_ROOT_PATH : chrootDir;
            String ctl = EnvironmentHub.DEBIAN_CTL_PATH;

            // Stage 3: CHECKING_DEBIAN (via u39ctl, never bare chroot)
            notifyStage(stageListener, HandshakeStage.CHECKING_DEBIAN, ctl);
            String chkNonce = Long.toHexString(System.nanoTime() ^ 0x5a5a5a5aL);
            String chkEnd = "U39_DCHK_END_" + chkNonce;
            String chkCmd = "echo U39_DCHK_BEGIN_''" + chkNonce
                    + "; if [ -x '" + ctl + "' ]; then echo U39_DCHK_CTL=OK; echo U39_DCHK_ST=$(/system/bin/sh '" + ctl + "' status deb13 2>/dev/null); "
                    + "else echo U39_DCHK_CTL=MISSING; fi"
                    + "; echo U39_DCHK_END_''" + chkNonce + "\n";
            writeRawHandshake(out, chkCmd.getBytes(StandardCharsets.UTF_8), usePty);
            HandshakeReadResult chkRes = readUntilMarkerOrClose(proc, in, out, null, false, chkEnd, 8000L);
            String chkErr = verifyDebianPrecheckBlock(chkRes.text, chkNonce, chkRes.timedOut);
            if (chkErr != null || !proc.isAlive()) {
                destroyQuietly(proc, in, out);
                notifyStage(stageListener, HandshakeStage.FAILED, chkErr != null ? chkErr : "Debian 状态检查中断");
                throw new HandshakeException(chkErr != null ? chkErr : "Debian 状态检查时会话意外退出",
                        chkRes.exitCode, chkRes.timedOut, false, chkRes.text, idInfo, HandshakeStage.CHECKING_DEBIAN);
            }

            // Stage 4: ENTERING_DEBIAN (exec u39ctl run deb13; never silently remain in Android Root)
            notifyStage(stageListener, HandshakeStage.ENTERING_DEBIAN, dir);
            String enterCmd = "exec /system/bin/sh '" + ctl + "' run deb13\n";
            writeRawHandshake(out, enterCmd.getBytes(StandardCharsets.UTF_8), usePty);
            try { Thread.sleep(450L); } catch (InterruptedException ignored) {}

            // Stage 5: VERIFYING_DEBIAN (in-session distro + user identity verification)
            notifyStage(stageListener, HandshakeStage.VERIFYING_DEBIAN, "/etc/os-release + id");
            String debNonce = Long.toHexString(System.nanoTime() ^ 0x3c3c3c3cL);
            String debEnd = "U39_DEB_END_" + debNonce;
            String debProbe = "echo U39_DEB_BEGIN_''" + debNonce
                    + "; echo U39_DEB_OS=$(grep -E '^(ID|PRETTY_NAME)=' /etc/os-release 2>/dev/null | tr '\\n' ';')"
                    + "; echo U39_DEB_VER=$(cat /etc/debian_version 2>/dev/null)"
                    + "; echo U39_DEB_ID=$(id 2>/dev/null)"
                    + "; echo U39_DEB_ANDROID=$([ -f /system/build.prop ] && echo YES || echo NO)"
                    + "; echo U39_DEB_END_''" + debNonce + "\n";
            writeRawHandshake(out, debProbe.getBytes(StandardCharsets.UTF_8), usePty);
            HandshakeReadResult debRes = readUntilMarkerOrClose(proc, in, out, null, false, debEnd, 10000L);
            DebianIdentityInfo debInfo = verifyDebianHandshakeBlock(debRes.text, debNonce, debRes.exitCode, debRes.timedOut);
            if (!debInfo.verified || !proc.isAlive()) {
                // CRITICAL: destroy session immediately so we NEVER silently remain in Android Root Shell
                destroyQuietly(proc, in, out);
                notifyStage(stageListener, HandshakeStage.FAILED, debInfo.reason);
                throw new HandshakeException("Debian 空间身份核验未通过（已强制关闭宿主 Root 会话）：" + debInfo.reason,
                        debRes.exitCode, debRes.timedOut, false, debRes.text, idInfo, HandshakeStage.VERIFYING_DEBIAN);
            }

            notifyStage(stageListener, HandshakeStage.CONNECTED, debInfo.formatSummary());
            String banner = "\u001b[35m[Debian 13 终端 · " + (usePty ? "真 PTY · Tab 补全就绪" : "管道模式")
                    + " · " + debInfo.formatSummary() + " · " + dir + "]\u001b[0m\r\n";
            return new LocalShellSession(proc, in, listener, banner, usePty, idInfo, debInfo);
        } else {
            notifyStage(stageListener, HandshakeStage.CONNECTED, idInfo.formatSummary());
            String banner = "\u001b[33m[Android 宿主 Root 终端 · " + (usePty ? "真 PTY · Tab 补全就绪" : "管道模式")
                    + " · " + idInfo.formatSummary() + "]\u001b[0m\r\n";
            LocalShellSession session = new LocalShellSession(proc, in, listener, banner, usePty, idInfo, null);
            if (!usePty) {
                session.write("pwd\n");
            }
            return session;
        }
    }

    private static void notifyStage(StageListener l, HandshakeStage stage, String detail) {
        if (l != null) l.onStage(stage, detail == null ? "" : detail);
    }

    private static void writeRawHandshake(OutputStream out, byte[] bytes, boolean usePty) {
        try {
            if (usePty) writeFramedBytes(out, bytes);
            else { out.write(bytes); out.flush(); }
        } catch (IOException ignored) {}
    }

    static String verifyDebianPrecheckBlock(String rawOutput, String nonce, boolean timedOut) {
        if (timedOut) return "检查 Debian 运行状态超时（u39ctl 无响应）";
        String text = rawOutput == null ? "" : rawOutput.replace("\r", "");
        String b = "U39_DCHK_BEGIN_" + nonce;
        String e = "U39_DCHK_END_" + nonce;
        int bi = text.indexOf(b);
        int ei = bi >= 0 ? text.indexOf(e, bi + b.length()) : -1;
        if (bi < 0 || ei <= bi) return "未收到 Debian 状态预检标记（已阻止进入）";
        String block = text.substring(bi + b.length(), ei);
        if (block.contains("U39_DCHK_CTL=MISSING")) {
            return "未找到 " + EnvironmentHub.DEBIAN_CTL_PATH + "，已阻止裸 chroot 以保护挂载完整性";
        }
        String st = extractKv(block, "U39_DCHK_ST=");
        if (!"RUNNING".equals(st)) {
            return "Debian 13 当前未运行（状态：" + (st.isEmpty() ? "未知" : st) + "），请先在「环境 → 跨环境入口」启动 Debian 13";
        }
        return null;
    }

    /**
     * Pure-Java Debian in-session identity verifier (unit-testable).
     * Guarantees the live shell actually switched into Debian userspace and did NOT silently remain in Android Root.
     */
    static DebianIdentityInfo verifyDebianHandshakeBlock(String rawOutput, String nonce, int exitCode, boolean timedOut) {
        if (timedOut) {
            return new DebianIdentityInfo(false, "", "", "", "", false,
                    "Debian 空间内身份核验超时，未确认已切换至 Debian 用户空间");
        }
        String text = rawOutput == null ? "" : rawOutput.replace("\r", "");
        String b = "U39_DEB_BEGIN_" + nonce;
        String e = "U39_DEB_END_" + nonce;
        int bi = text.indexOf(b);
        int ei = bi >= 0 ? text.indexOf(e, bi + b.length()) : -1;
        if (bi < 0 || ei <= bi) {
            return new DebianIdentityInfo(false, "", "", "", "", false,
                    "未收到 Debian 空间核验标记（exit=" + exitCode + "，可能进入失败或进程提前退出）");
        }
        String block = text.substring(bi + b.length(), ei);
        String isAndroid = extractKv(block, "U39_DEB_ANDROID=");
        String osLine = extractKv(block, "U39_DEB_OS=");
        String debVer = extractKv(block, "U39_DEB_VER=");
        String idLine = extractKv(block, "U39_DEB_ID=");

        if ("YES".equalsIgnoreCase(isAndroid)) {
            return new DebianIdentityInfo(false, "android", "", debVer, idLine, false,
                    "检测到仍在 Android 宿主空间（/system/build.prop 存在），拒绝伪装为 Debian 终端");
        }
        String osId = "";
        String pretty = "";
        for (String part : osLine.split(";")) {
            String t = part.trim();
            if (t.startsWith("ID=")) osId = t.substring(3).replace("\"", "").trim();
            else if (t.startsWith("PRETTY_NAME=")) pretty = t.substring(12).replace("\"", "").trim();
        }
        boolean looksDebian = "debian".equalsIgnoreCase(osId) || !debVer.isEmpty();
        if (!looksDebian) {
            return new DebianIdentityInfo(false, osId, pretty, debVer, idLine, false,
                    "未检测到 Debian 发行版特征（/etc/os-release 与 /etc/debian_version 均缺失）");
        }
        if (!idLine.contains("uid=")) {
            return new DebianIdentityInfo(false, osId, pretty, debVer, idLine, false,
                    "Debian 空间内未返回有效的 id 身份信息");
        }
        boolean nonRoot = !idLine.contains("uid=0(");
        return new DebianIdentityInfo(true, osId.isEmpty() ? "debian" : osId, pretty, debVer, idLine, nonRoot, "OK");
    }

    private static String extractKv(String block, String key) {
        for (String line : block.split("\n")) {
            String t = line.trim();
            if (t.startsWith(key)) return t.substring(key.length()).trim();
        }
        return "";
    }

    /**
     * Pure static handshake block verifier (unit-testable without spawning processes).
     * Extracts content between U39_HS_BEGIN_<nonce> and U39_HS_END_<nonce> and runs strict uid=0/euid=0 parsing.
     */
    static RootManager.IdentityInfo verifyHandshakeBlock(String rawOutput,
                                                         String nonce,
                                                         int exitCode,
                                                         boolean timedOut,
                                                         boolean permissionDenied) {
        if (timedOut) {
            return RootManager.parseIdentityOutput(exitCode, true, false, rawOutput);
        }
        boolean permDenied = permissionDenied || RootManager.isLikelyAuthDenial(exitCode, false, rawOutput);
        if (permDenied) {
            return RootManager.parseIdentityOutput(exitCode, false, true, rawOutput);
        }
        String text = rawOutput == null ? "" : rawOutput.replace("\r", "");
        String beginMarker = "U39_HS_BEGIN_" + nonce;
        String endMarker = "U39_HS_END_" + nonce;
        int bIdx = text.indexOf(beginMarker);
        int eIdx = bIdx >= 0 ? text.indexOf(endMarker, bIdx + beginMarker.length()) : -1;
        if (bIdx < 0 || eIdx < 0 || eIdx <= bIdx) {
            return new RootManager.IdentityInfo(
                    RootManager.IdentityStatus.UNPARSEABLE, null, "", null, "", null, "", null, "",
                    safeSummary(text), exitCode, "未收到完整的会话身份握手标记（拒绝假连接）");
        }
        String block = text.substring(bIdx + beginMarker.length(), eIdx);
        return RootManager.parseIdentityOutput(0, false, false, block);
    }

    private static final class HandshakeReadResult {
        final String text;
        final int exitCode;
        final boolean timedOut;
        final boolean permissionDenied;

        HandshakeReadResult(String text, int exitCode, boolean timedOut, boolean permissionDenied) {
            this.text = text;
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.permissionDenied = permissionDenied;
        }
    }

    private static HandshakeReadResult readUntilMarkerOrClose(Process proc, InputStream in,
                                                              OutputStream out, byte[] probeBytes,
                                                              boolean usePty,
                                                              String endMarker, long timeoutMs) {
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        final boolean[] markerSeen = {false};
        final boolean[] eofReached = {false};
        final long[] firstOutputNs = {0L};
        final Object lock = new Object();

        Thread hsReader = new Thread(() -> {
            try {
                int b;
                while ((b = in.read()) >= 0) {
                    synchronized (lock) {
                        if (firstOutputNs[0] == 0L) {
                            firstOutputNs[0] = System.nanoTime();
                            lock.notifyAll();
                        }
                        collected.write(b);
                        if (b == '\n' || b == '\r') {
                            String cur = collected.toString("UTF-8");
                            if (cur.contains(endMarker)) {
                                markerSeen[0] = true;
                                lock.notifyAll();
                                return;
                            }
                        }
                    }
                    // Also check without newline if stream stalls after marker
                    if (in.available() == 0) {
                        synchronized (lock) {
                            String cur = collected.toString("UTF-8");
                            if (cur.contains(endMarker)) {
                                markerSeen[0] = true;
                                lock.notifyAll();
                                return;
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
            } finally {
                synchronized (lock) {
                    eofReached[0] = true;
                    lock.notifyAll();
                }
            }
        }, "u39-root-handshake");
        hsReader.setDaemon(true);
        hsReader.start();

        long startNs = System.nanoTime();
        long deadline = startNs + timeoutMs * 1_000_000L;
        // PTY mode: interactive mksh calls tcsetattr(..., TCSAFLUSH) after phh-su grants Root,
        // discarding any bytes written while the PHH Superuser dialog is waiting for user approval.
        // Wait for the shell prompt (first output byte + 150ms settle) before sending the probe,
        // with one speculative probe at 1.2s for silent-PS1 shells and bounded retries after output.
        boolean sentSpeculative = false;
        boolean sentAfterFirstOutput = false;
        long lastPostOutputProbeNs = 0L;
        int postOutputProbes = 0;

        synchronized (lock) {
            while (!markerSeen[0] && !eofReached[0]) {
                long now = System.nanoTime();
                long remainMs = (deadline - now) / 1_000_000L;
                if (remainMs <= 0) break;

                if (usePty && probeBytes != null && proc.isAlive()) {
                    boolean shouldSend = false;
                    if (!sentAfterFirstOutput && firstOutputNs[0] > 0L
                            && (now - firstOutputNs[0]) >= 150_000_000L) {
                        sentAfterFirstOutput = true;
                        lastPostOutputProbeNs = now;
                        postOutputProbes++;
                        shouldSend = true;
                    } else if (sentAfterFirstOutput && postOutputProbes < 6
                            && (now - lastPostOutputProbeNs) >= 1_500_000_000L) {
                        lastPostOutputProbeNs = now;
                        postOutputProbes++;
                        shouldSend = true;
                    } else if (!sentSpeculative && firstOutputNs[0] == 0L
                            && (now - startNs) >= 1_200_000_000L) {
                        sentSpeculative = true;
                        shouldSend = true;
                    }
                    if (shouldSend) {
                        try {
                            writeFramedBytes(out, probeBytes);
                        } catch (IOException ignored) {
                            // Process may have exited (e.g. Permission denied); reader thread will hit EOF
                        }
                    }
                }

                try {
                    lock.wait(Math.min(remainMs, 100L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        String text;
        try {
            synchronized (lock) {
                text = collected.toString("UTF-8");
            }
        } catch (Exception e) {
            text = "";
        }

        boolean timedOut = !markerSeen[0] && !eofReached[0];
        int exitCode = 0;
        if (!proc.isAlive()) {
            try { exitCode = proc.exitValue(); } catch (Exception ignored) { exitCode = 1; }
        } else if (eofReached[0] && !markerSeen[0]) {
            try {
                if (proc.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    exitCode = proc.exitValue();
                } else {
                    exitCode = 1;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                exitCode = 1;
            }
        } else if (timedOut) {
            exitCode = -1;
        }
        boolean permDenied = RootManager.isLikelyAuthDenial(exitCode, false, text);
        return new HandshakeReadResult(text, exitCode, timedOut, permDenied);
    }

    private static void configureEnv(ProcessBuilder pb, int cols, int rows) {
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("TERM", "xterm-256color");
        env.put("COLUMNS", String.valueOf(Math.max(40, cols)));
        env.put("LINES", String.valueOf(Math.max(12, rows)));
    }

    private static void destroyQuietly(Process proc, InputStream in, OutputStream out) {
        try { out.close(); } catch (Exception ignored) {}
        try { in.close(); } catch (Exception ignored) {}
        try { proc.destroy(); } catch (Exception ignored) {}
        try { if (proc.isAlive()) proc.destroyForcibly(); } catch (Exception ignored) {}
    }

    private static String safeSummary(String s) {
        if (s == null) return "";
        String t = RootManager.redactSensitive(s).replace('\r', ' ').replace('\n', ' ').trim();
        return t.length() <= 140 ? t : t.substring(0, 140) + "…";
    }

    @Override
    public synchronized void writeAll(byte[] data) throws IOException {
        if (data == null || data.length == 0) return;
        if (isClosed()) throw new IOException("本地终端会话已关闭");
        try {
            if (ptyMode) {
                writeFramedBytes(out, data);
            } else {
                String text = new String(data, StandardCharsets.UTF_8);
                String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
                out.write(normalized.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    synchronized void write(String text) {
        if (text == null || text.isEmpty()) return;
        try { writeAll(text.getBytes(StandardCharsets.UTF_8)); } catch (IOException ignored) {}
    }

    synchronized void resize(int cols, int rows) {
        if (closed || !ptyMode) return;
        try {
            out.write(0x01);
            out.write((cols >>> 8) & 0xff);
            out.write(cols & 0xff);
            out.write((rows >>> 8) & 0xff);
            out.write(rows & 0xff);
            out.flush();
        } catch (IOException e) {
            close();
        }
    }

    @Override public boolean isClosed() { return closed || !process.isAlive(); }

    void close() {
        closed = true;
        try { out.close(); } catch (IOException ignored) {}
        try { process.destroy(); } catch (Exception ignored) {}
    }
}
