package local.u39.containers;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

final class PtyClient {
    static final int PORT = 39489;

    interface LineConsumer {
        void accept(String line);
    }

    static final class ExecResult {
        final int exitCode;
        final String output;
        ExecResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    static ExecResult exec(String token, String command, int timeoutMs, LineConsumer onLine) {
        if (token == null || token.isEmpty()) return new ExecResult(-1, "缺少会话令牌");
        StringBuilder all = new StringBuilder();
        int exitCode = -1;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", PORT), 3000);
            socket.setSoTimeout(timeoutMs);
            OutputStream out = socket.getOutputStream();
            String header = "AUTH " + token + " EXEC\n" + command.replace('\n', ' ').replace('\r', ' ') + "\n";
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("__U39_EXIT__=")) {
                    try { exitCode = Integer.parseInt(line.substring(13).trim()); }
                    catch (NumberFormatException ignored) { exitCode = -1; }
                    break;
                }
                if (onLine != null) onLine.accept(line);
                if (all.length() < 131072) {
                    if (all.length() > 0) all.append('\n');
                    all.append(line);
                }
            }
        } catch (IOException e) {
            return new ExecResult(-1, all.length() > 0 ? all.toString() : "连接客体控制端口失败: " + e.getMessage());
        }
        return new ExecResult(exitCode, all.toString());
    }

    static boolean syncProjectYaml(String token, String projectId, byte[] yamlBytes) {
        if (token == null || token.isEmpty() || projectId == null || !projectId.matches("[A-Za-z0-9_-]{1,40}")) return false;
        if (yamlBytes == null || yamlBytes.length == 0 || yamlBytes.length > GuestFiles.LIMIT) return false;
        String b64 = Base64.getEncoder().encodeToString(yamlBytes);
        String expectedSha = FileGuard.sha256Hex(yamlBytes);
        String dir = "/persist/projects/" + projectId;
        String cmd = "set -e; mkdir -p '" + dir + "'; tmp='" + dir + "/compose.yml.u39tmp.$$'; trap 'rm -f \"$tmp\"' EXIT; " +
                "printf '%s' '" + b64 + "' | base64 -d > \"$tmp\"; " +
                "got=$(sha256sum \"$tmp\" | cut -d' ' -f1); " +
                "[ \"$got\" = '" + expectedSha + "' ]; " +
                "mv -f \"$tmp\" '" + dir + "/compose.yml'; trap - EXIT; sync";
        ExecResult r = exec(token, cmd, 10000, null);
        return r.exitCode == 0;
    }

    /** v6.5 Atomically syncs or removes /persist/projects/<projectId>/.env (chmod 600) with SHA-256 check. */
    static boolean syncProjectEnv(String token, String projectId, byte[] envBytes) {
        if (token == null || token.isEmpty() || projectId == null || !projectId.matches("[A-Za-z0-9_-]{1,40}")) return false;
        String dir = "/persist/projects/" + projectId;
        if (envBytes == null || envBytes.length == 0) {
            ExecResult r = exec(token, "rm -f '" + dir + "/.env' && sync", 6000, null);
            return r.exitCode == 0;
        }
        if (envBytes.length > GuestFiles.LIMIT) return false;
        String b64 = Base64.getEncoder().encodeToString(envBytes);
        String expectedSha = FileGuard.sha256Hex(envBytes);
        String cmd = "set -e; mkdir -p '" + dir + "'; tmp='" + dir + "/.env.u39tmp.$$'; trap 'rm -f \"$tmp\"' EXIT; " +
                "printf '%s' '" + b64 + "' | base64 -d > \"$tmp\"; " +
                "got=$(sha256sum \"$tmp\" | cut -d' ' -f1); " +
                "[ \"$got\" = '" + expectedSha + "' ]; " +
                "chmod 600 \"$tmp\"; mv -f \"$tmp\" '" + dir + "/.env'; trap - EXIT; sync";
        ExecResult r = exec(token, cmd, 10000, null);
        return r.exitCode == 0;
    }

    static final class PtySession implements TerminalWriteQueue.ByteSink {
        interface Listener {
            void onData(byte[] data, int length);
            void onClose();
        }

        private final Socket socket;
        private final OutputStream out;
        private volatile boolean closed;

        private PtySession(Socket socket) throws IOException {
            this.socket = socket;
            this.out = socket.getOutputStream();
        }

        static PtySession open(String token, int cols, int rows, Listener listener) throws IOException {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress("127.0.0.1", PORT), 3000);
            socket.setTcpNoDelay(true);
            OutputStream out = socket.getOutputStream();
            String auth = "AUTH " + token + " PTY " + cols + " " + rows + "\n";
            out.write(auth.getBytes(StandardCharsets.UTF_8));
            out.flush();
            PtySession session = new PtySession(socket);
            Thread readerThread = new Thread(() -> {
                byte[] buf = new byte[4096];
                try {
                    InputStream in = socket.getInputStream();
                    int n;
                    while (!session.closed && (n = in.read(buf)) != -1) {
                        if (listener != null) listener.onData(buf, n);
                    }
                } catch (IOException ignored) {
                    // closed
                } finally {
                    session.close();
                    if (listener != null) listener.onClose();
                }
            }, "u39-pty-reader");
            readerThread.start();
            return session;
        }

        @Override
        public synchronized void writeAll(byte[] bytes) throws IOException {
            if (bytes == null || bytes.length == 0) return;
            if (closed) throw new IOException("PTY 会话已关闭");
            int offset = 0;
            try {
                while (offset < bytes.length) {
                    int chunk = Math.min(4096, bytes.length - offset);
                    out.write(0x00);
                    out.write((chunk >>> 8) & 0xff);
                    out.write(chunk & 0xff);
                    out.write(bytes, offset, chunk);
                    offset += chunk;
                }
                out.flush();
            } catch (IOException e) {
                close();
                throw e;
            }
        }

        synchronized void write(byte[] bytes) {
            try { writeAll(bytes); } catch (IOException ignored) {}
        }

        void write(String text) {
            if (text != null && !text.isEmpty()) write(text.getBytes(StandardCharsets.UTF_8));
        }

        synchronized void resize(int cols, int rows) {
            if (closed) return;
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

        @Override public boolean isClosed() { return closed; }

        void close() {
            if (closed) return;
            closed = true;
            try { socket.close(); } catch (IOException ignored) {}
        }
    }
}
