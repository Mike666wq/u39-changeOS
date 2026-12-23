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
final class LocalShellSession {
    interface Listener {
        void onData(byte[] data, int length);
        void onClose();
    }

    /**
     * Structured failure thrown when an Android Root / Debian Chroot session fails
     * in-session identity verification (denial, timeout, non-root, partial privilege, or early exit).
     */
    static final class HandshakeException extends IOException {
        final int exitCode;
        final boolean timedOut;
        final boolean permissionDenied;
        final String rawOutput;
        final RootManager.IdentityInfo identity;

        HandshakeException(String message, int exitCode, boolean timedOut, boolean permissionDenied,
                           String rawOutput, RootManager.IdentityInfo identity) {
            super(message);
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.permissionDenied = permissionDenied;
            this.rawOutput = rawOutput == null ? "" : rawOutput;
            this.identity = identity;
        }
    }

    private final Process process;
    private final OutputStream out;
    private final boolean ptyMode;
    private final RootManager.IdentityInfo verifiedIdentity;
    private volatile boolean closed;

    private LocalShellSession(Process process, InputStream in, Listener listener,
                              String banner, boolean ptyMode, RootManager.IdentityInfo verifiedIdentity) {
        this.process = process;
        this.out = process.getOutputStream();
        this.ptyMode = ptyMode;
        this.verifiedIdentity = verifiedIdentity;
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
            LocalShellSession session = new LocalShellSession(proc, proc.getInputStream(), listener, banner, usePty, null);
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

        // Spawn su process (wrapped in real PTY when libu39pty.so is present) and perform strict in-session identity handshake BEFORE marking CONNECTED
        ProcessBuilder pb = usePty
                ? new ProcessBuilder(ptyHelperPath, String.valueOf(effCols), String.valueOf(effRows), suPath)
                : new ProcessBuilder(suPath);
        configureEnv(pb, effCols, effRows);
        Process proc = pb.start();
        InputStream in = proc.getInputStream();
        OutputStream out = proc.getOutputStream();

        String nonce = Long.toHexString(System.nanoTime());
        String endMarker = "U39_HS_END_" + nonce;
        // Split-quote markers so PTY local echo never matches the literal executed marker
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
                    hs.text, idInfo);
        }

        // Handshake PASSED with real uid=0 && euid=0 in this exact process!
        String banner;
        if (kind == TerminalSessionManager.Kind.DEBIAN_CHROOT) {
            String dir = (chrootDir == null || chrootDir.isEmpty())
                    ? EnvironmentHub.DEBIAN_ROOT_PATH : chrootDir;
            banner = "\u001b[35m[Debian 13 终端 · " + (usePty ? "真 PTY · Tab 补全就绪" : "管道模式")
                    + " · " + idInfo.formatSummary() + " · " + dir + "]\u001b[0m\r\n";
            LocalShellSession session = new LocalShellSession(proc, in, listener, banner, usePty, idInfo);
            String ctl = EnvironmentHub.DEBIAN_CTL_PATH;
            String enterCmd = "if [ -x '" + ctl + "' ]; then "
                    + "ST=$(/system/bin/sh '" + ctl + "' status deb13 2>/dev/null); "
                    + "if [ \"$ST\" = \"RUNNING\" ]; then exec /system/bin/sh '" + ctl + "' run deb13; "
                    + "else echo '[Debian 13 未运行] 当前状态: '\"$ST\"'。请先在「环境 → 跨环境入口」点击启动 Debian 13，再打开此终端。'; exit 1; fi; "
                    + "else echo '[缺少 u39ctl] 未找到 " + ctl + "，已阻止裸 chroot 以保护挂载完整性。'; exit 1; fi\n";
            session.write(enterCmd);
            return session;
        } else {
            banner = "\u001b[33m[Android 宿主 Root 终端 · " + (usePty ? "真 PTY · Tab 补全就绪" : "管道模式")
                    + " · " + idInfo.formatSummary() + "]\u001b[0m\r\n";
            LocalShellSession session = new LocalShellSession(proc, in, listener, banner, usePty, idInfo);
            if (!usePty) {
                session.write("pwd\n");
            }
            return session;
        }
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

    synchronized void write(String text) {
        if (closed || text == null || text.isEmpty()) return;
        try {
            if (ptyMode) {
                writeFramedBytes(out, text.getBytes(StandardCharsets.UTF_8));
            } else {
                // Local sh pipes expect \n rather than bare \r from ENTER
                String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
                out.write(normalized.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException e) {
            close();
        }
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

    boolean isClosed() { return closed || !process.isAlive(); }

    void close() {
        closed = true;
        try { out.close(); } catch (IOException ignored) {}
        try { process.destroy(); } catch (Exception ignored) {}
    }
}
