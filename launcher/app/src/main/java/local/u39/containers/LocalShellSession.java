package local.u39.containers;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * v3.3 Local interactive shell session for non-UML terminal types:
 * - ANDROID_SHELL: normal app-UID /system/bin/sh (never calls su)
 * - ANDROID_ROOT: explicit Android Host Root shell via RootManager detected backend
 * - DEBIAN_CHROOT: Debian Chroot shell via RootManager detected backend
 * Strictly isolated from UML Guest PTY sessions.
 */
final class LocalShellSession {
    interface Listener {
        void onData(byte[] data, int length);
        void onClose();
    }

    private final Process process;
    private final OutputStream out;
    private volatile boolean closed;

    private LocalShellSession(Process process, Listener listener, String banner) {
        this.process = process;
        this.out = process.getOutputStream();
        if (banner != null && !banner.isEmpty() && listener != null) {
            byte[] b = banner.getBytes(StandardCharsets.UTF_8);
            listener.onData(b, b.length);
        }
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[4096];
            try (InputStream in = process.getInputStream()) {
                int n;
                while (!closed && (n = in.read(buf)) >= 0) {
                    if (n > 0 && listener != null) {
                        listener.onData(buf, n);
                    }
                }
            } catch (IOException ignored) {
            } finally {
                closed = true;
                if (listener != null) listener.onClose();
            }
        }, "u39-local-shell");
        reader.setDaemon(true);
        reader.start();
    }

    static LocalShellSession open(TerminalSessionManager.Kind kind,
                                  int cols,
                                  int rows,
                                  String suPath,
                                  String backendLabel,
                                  String chrootDir,
                                  Listener listener) throws IOException {
        ProcessBuilder pb;
        String banner;
        if (kind == TerminalSessionManager.Kind.ANDROID_SHELL) {
            pb = new ProcessBuilder("/system/bin/sh");
            banner = "\u001b[36m[Android 普通应用终端 · 非 Root · 无 PTY 管道模式]\u001b[0m\r\n";
        } else if (kind == TerminalSessionManager.Kind.ANDROID_ROOT) {
            if (suPath == null || suPath.isEmpty()) {
                throw new IOException("未检测到可用的 Android Root 后端（su 路径为空）");
            }
            pb = new ProcessBuilder(suPath);
            banner = "\u001b[33m[Android 宿主 Root 终端 · 后端: " + (backendLabel == null ? suPath : backendLabel)
                    + " · 与 UML 客体 Root 严格隔离]\u001b[0m\r\n";
        } else if (kind == TerminalSessionManager.Kind.DEBIAN_CHROOT) {
            if (suPath == null || suPath.isEmpty()) {
                throw new IOException("进入 Debian Chroot 需要可用的 Android 宿主 Root 后端");
            }
            String dir = (chrootDir == null || chrootDir.isEmpty())
                    ? EnvironmentHub.DEBIAN_ROOT_PATH : chrootDir;
            String enterCmd = "if [ -d '" + dir + "' ]; then "
                    + "exec chroot '" + dir + "' /usr/bin/env -i HOME=/root TERM=xterm-256color "
                    + "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin LANG=C.UTF-8 "
                    + "/bin/sh -c 'if [ -x /bin/bash ]; then exec /bin/bash -l; else exec /bin/sh -l; fi'; "
                    + "else echo 'Debian Chroot 目录不存在: " + dir + "'; exit 1; fi";
            pb = new ProcessBuilder(suPath, "-c", enterCmd);
            banner = "\u001b[35m[Debian Chroot 终端 · 目录: " + dir + " · 后端: "
                    + (backendLabel == null ? suPath : backendLabel) + "]\u001b[0m\r\n";
        } else {
            throw new IOException("不支持的本地会话类型: " + kind);
        }

        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("TERM", "xterm-256color");
        env.put("COLUMNS", String.valueOf(Math.max(40, cols)));
        env.put("LINES", String.valueOf(Math.max(12, rows)));
        Process proc = pb.start();
        LocalShellSession session = new LocalShellSession(proc, listener, banner);
        if (kind == TerminalSessionManager.Kind.ANDROID_SHELL
                || kind == TerminalSessionManager.Kind.ANDROID_ROOT) {
            session.write("id; pwd\n");
        }
        return session;
    }

    synchronized void write(String text) {
        if (closed || text == null || text.isEmpty()) return;
        // Local sh pipes expect \n rather than bare \r from ENTER
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
        try {
            out.write(normalized.getBytes(StandardCharsets.UTF_8));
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
