package local.u39.containers;

import java.util.*;

/**
 * v3.3 Multi-Session Terminal State Manager (pure Java, unit-testable).
 * Supports 7 terminal types (UML Guest, Docker Exec, Podman Exec, SSH,
 * Android Shell, Android Host Root, Debian Chroot), session renaming,
 * bounded redacted session logs, color schemes, and VT100/ANSI key encoding.
 */
final class TerminalSessionManager {
    static final int MAX_SESSIONS = 8;
    static final int MAX_TITLE_LEN = 24;
    static final int MAX_LOG_CHARS = 65536;

    enum Kind {
        HOST,          // UML Linux guest shell (guest root / user)
        EXEC,          // Docker container interactive shell (docker exec -it)
        PODMAN_EXEC,   // Podman container interactive shell (podman exec -it)
        SSH,           // Remote SSH host via UML PTY
        ANDROID_SHELL, // Android normal app shell (non-root)
        ANDROID_ROOT,  // Android host Root shell (explicitly via RootManager)
        DEBIAN_CHROOT  // Debian Chroot environment (via RootManager)
    }

    enum ConnState { DISCONNECTED, CONNECTING, CONNECTED, FAILED }

    static String displayIdentity(Kind kind, boolean nonRootDebian) {
        if (kind == null) return "未知终端";
        switch (kind) {
            case ANDROID_SHELL: return "Android 普通";
            case ANDROID_ROOT: return "Android Root";
            case DEBIAN_CHROOT: return nonRootDebian ? "Debian 普通用户" : "Debian Root";
            case HOST: return "UML Linux";
            case EXEC: return "Docker 容器";
            case PODMAN_EXEC: return "Podman 容器";
            case SSH: return "SSH 远程会话";
            default: return kind.name();
        }
    }

    enum ColorScheme {
        DARK_GITHUB("GitHub 深色", 0xffe6edf3, 0xff0d1117, 0xff58a6ff, new int[] {
                0xff161b22, 0xffff7b72, 0xff3fb950, 0xffd29922,
                0xff58a6ff, 0xffbc8cff, 0xff39c5cf, 0xffb1bac4,
                0xff6e7681, 0xffffa198, 0xff56d364, 0xffe3b341,
                0xff79c0ff, 0xffd2a8ff, 0xff56d4dd, 0xfff0f6fc
        }),
        SOLARIZED_DARK("Solarized 深色", 0xff93a1a1, 0xff002b36, 0xff268bd2, new int[] {
                0xff073642, 0xffdc322f, 0xff859900, 0xffb58900,
                0xff268bd2, 0xffd33682, 0xff2aa198, 0xffeee8d5,
                0xff586e75, 0xffcb4b16, 0xff586e75, 0xff657b83,
                0xff839496, 0xff6c71c4, 0xff93a1a1, 0xfffdf6e3
        }),
        AMBER_MONO("琥珀护眼", 0xffffca68, 0xff141008, 0xffff9f1c, new int[] {
                0xff241a0d, 0xffff7043, 0xffc5e165, 0xffffd54f,
                0xffffb74d, 0xffff8a65, 0xffffcc80, 0xffffe0b2,
                0xff7a5c32, 0xffff8a65, 0xffdce775, 0xffffe082,
                0xffffcc80, 0xffffab91, 0xffffe0b2, 0xfffff3e0
        }),
        HIGH_CONTRAST_LIGHT("高对比浅色", 0xff111827, 0xfff8fafc, 0xff2563eb, new int[] {
                0xff1f2937, 0xffb91c1c, 0xff15803d, 0xffb45309,
                0xff1d4ed8, 0xff7e22ce, 0xff0e7490, 0xff4b5563,
                0xff6b7280, 0xffdc2626, 0xff16a34a, 0xffd97706,
                0xff2563eb, 0xff9333ea, 0xff0891b2, 0xff111827
        });

        final String label;
        final int defaultFg;
        final int defaultBg;
        final int cursorBg;
        final int[] ansi16;

        ColorScheme(String label, int defaultFg, int defaultBg, int cursorBg, int[] ansi16) {
            this.label = label;
            this.defaultFg = defaultFg;
            this.defaultBg = defaultBg;
            this.cursorBg = cursorBg;
            this.ansi16 = ansi16;
        }
    }

    static final class SessionMeta {
        final int id;
        final Kind kind;
        String title;
        final String initCommand;
        ConnState state;
        LocalShellSession.HandshakeStage stage = LocalShellSession.HandshakeStage.IDLE;
        String stageDetail = "";
        boolean nonRootDebian = false;
        private final StringBuilder logBuf = new StringBuilder();
        private final Utf8StreamDecoder logUtf8Decoder = new Utf8StreamDecoder();
        private boolean logTruncated = false;

        SessionMeta(int id, Kind kind, String title, String initCommand) {
            this.id = id;
            this.kind = kind;
            this.title = title;
            this.initCommand = initCommand == null ? "" : initCommand;
            this.state = ConnState.DISCONNECTED;
        }

        String identityLabel() {
            return displayIdentity(kind, nonRootDebian);
        }

        synchronized void appendLogBytes(byte[] data, int length) {
            if (data == null || length <= 0) return;
            String decoded = logUtf8Decoder.decode(data, 0, length);
            if (!decoded.isEmpty()) appendLog(decoded);
        }

        synchronized void appendLog(String chunk) {
            if (chunk == null || chunk.isEmpty()) return;
            String safe = redactLogChunk(chunk);
            logBuf.append(safe);
            if (logBuf.length() > MAX_LOG_CHARS) {
                int excess = logBuf.length() - MAX_LOG_CHARS;
                int nl = logBuf.indexOf("\n", excess);
                int cut = (nl >= 0 && nl < logBuf.length()) ? (nl + 1) : excess;
                logBuf.delete(0, cut);
                logTruncated = true;
            }
        }

        synchronized String getBoundedLog() {
            if (logBuf.length() == 0) return "";
            if (logTruncated) {
                return "[... 早期日志已按 " + (MAX_LOG_CHARS / 1024) + " KiB 上限截断 ...]\n" + logBuf;
            }
            return logBuf.toString();
        }

        synchronized int getLogLength() { return logBuf.length(); }
        synchronized boolean isLogTruncated() { return logTruncated; }
        synchronized void clearLog() { logBuf.setLength(0); logTruncated = false; }
    }

    private final List<SessionMeta> sessions = new ArrayList<>();
    private int nextId = 1;
    private int hostCounter = 0;
    private int androidCounter = 0;
    private int rootCounter = 0;
    private int debianCounter = 0;
    private int sshCounter = 0;
    private int activeId = -1;

    synchronized SessionMeta createHostSession() {
        return createSession(Kind.HOST, null, "");
    }

    synchronized SessionMeta createExecSession(String containerName, String command) {
        String clean = containerName == null ? "" : containerName.trim();
        if (clean.isEmpty()) clean = "container";
        if (clean.length() > 16) clean = clean.substring(0, 16) + "…";
        return createSession(Kind.EXEC, "Docker: " + clean, command == null ? "" : command);
    }

    synchronized SessionMeta createSession(Kind kind, String customTitle, String initCommand) {
        if (sessions.size() >= MAX_SESSIONS) return null;
        Kind k = kind == null ? Kind.HOST : kind;
        String title = sanitizeTitle(customTitle);
        if (title.isEmpty()) {
            title = defaultTitleFor(k);
        }
        SessionMeta m = new SessionMeta(nextId++, k, title, initCommand == null ? "" : initCommand);
        sessions.add(m);
        activeId = m.id;
        return m;
    }

    private String defaultTitleFor(Kind k) {
        switch (k) {
            case HOST: return "UML #" + (++hostCounter);
            case EXEC: return "Docker";
            case PODMAN_EXEC: return "Podman";
            case SSH: return "SSH #" + (++sshCounter);
            case ANDROID_SHELL: return "Android #" + (++androidCounter);
            case ANDROID_ROOT: return "宿主Root #" + (++rootCounter);
            case DEBIAN_CHROOT: return "Debian #" + (++debianCounter);
            default: return "终端 #" + nextId;
        }
    }

    synchronized boolean renameSession(int id, String newTitle) {
        String clean = sanitizeTitle(newTitle);
        if (clean.isEmpty()) return false;
        SessionMeta m = findById(id);
        if (m == null) return false;
        m.title = clean;
        return true;
    }

    synchronized boolean closeSession(int id) {
        int idx = indexOf(id);
        if (idx < 0) return false;
        sessions.remove(idx);
        if (activeId == id) {
            if (sessions.isEmpty()) {
                activeId = -1;
            } else {
                int nextIdx = Math.min(idx, sessions.size() - 1);
                activeId = sessions.get(nextIdx).id;
            }
        }
        return true;
    }

    synchronized boolean selectSession(int id) {
        if (indexOf(id) < 0) return false;
        activeId = id;
        return true;
    }

    synchronized void setState(int id, ConnState st) {
        SessionMeta m = findById(id);
        if (m != null && st != null) m.state = st;
    }

    synchronized SessionMeta activeSession() { return findById(activeId); }

    synchronized SessionMeta findById(int id) {
        for (SessionMeta m : sessions) if (m.id == id) return m;
        return null;
    }

    synchronized List<SessionMeta> allSessions() { return new ArrayList<>(sessions); }

    synchronized int count() { return sessions.size(); }

    synchronized void clearAll() {
        sessions.clear();
        activeId = -1;
    }

    private int indexOf(int id) {
        for (int i = 0; i < sessions.size(); i++) if (sessions.get(i).id == id) return i;
        return -1;
    }

    static boolean requiresUml(Kind k) {
        return k == Kind.HOST || k == Kind.EXEC || k == Kind.PODMAN_EXEC || k == Kind.SSH;
    }

    static boolean requiresAndroidHostRoot(Kind k) {
        return k == Kind.ANDROID_ROOT || k == Kind.DEBIAN_CHROOT;
    }

    static String kindLabel(Kind k) {
        if (k == null) return "未知";
        switch (k) {
            case HOST: return "UML 客体 Linux";
            case EXEC: return "Docker 容器";
            case PODMAN_EXEC: return "Podman 容器";
            case SSH: return "SSH 远程主机";
            case ANDROID_SHELL: return "Android 普通 Shell";
            case ANDROID_ROOT: return "Android 宿主 Root";
            case DEBIAN_CHROOT: return "Debian Chroot";
            default: return "终端";
        }
    }

    static String stateLabel(ConnState st) {
        if (st == null) return "未连接";
        switch (st) {
            case CONNECTED: return "已连接";
            case CONNECTING: return "连接中…";
            case FAILED: return "连接失败";
            default: return "未连接";
        }
    }

    static String sanitizeTitle(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 32 || c == 127) continue;
            sb.append(c);
        }
        String t = sb.toString().trim();
        if (t.length() > MAX_TITLE_LEN) t = t.substring(0, MAX_TITLE_LEN);
        return t;
    }

    static String redactLogChunk(String chunk) {
        if (chunk == null) return "";
        // Strip ANSI CSI/OSC escape noise from log exports & redact session AUTH tokens / proxy URLs
        String s = chunk.replaceAll("\\u001b\\[[0-9;?]*[ -/]*[@-~]", "");
        s = s.replaceAll("\\u001b\\][^\\u0007\\u001b]*(?:\\u0007|\\u001b\\\\)", "");
        s = s.replaceAll("(?i)(AUTH\\s+)[A-Za-z0-9_\\-]{8,}", "$1<REDACTED>");
        s = s.replaceAll("(https?://[^:\\s/@]+:)[^@\\s/]+@", "$1<REDACTED>@");
        return s;
    }

    /** Extract container name from "docker exec ..." or "podman exec ..." commands. */
    static String extractExecTarget(String command) {
        if (command == null) return null;
        String t = command.trim();
        int idx = t.indexOf("docker exec ");
        int offset = "docker exec ".length();
        if (idx < 0) {
            idx = t.indexOf("podman exec ");
            offset = "podman exec ".length();
        }
        if (idx < 0) return null;
        String rest = t.substring(idx + offset).trim();
        String[] parts = rest.split("\\s+");
        for (String p : parts) {
            if (p.isEmpty() || p.startsWith("-")) continue;
            return p.replace("'", "").replace("\"", "");
        }
        return null;
    }

    static Kind detectKindForCommand(String command) {
        if (command == null) return Kind.HOST;
        String t = command.trim();
        if (t.startsWith("podman exec ") || t.contains(" podman exec ")) return Kind.PODMAN_EXEC;
        if (t.startsWith("docker exec ") || t.contains(" docker exec ")) return Kind.EXEC;
        if (t.startsWith("ssh ") || t.contains(" ssh ")) return Kind.SSH;
        return Kind.HOST;
    }

    /**
     * Encode a printable character with optional sticky/hardware CTRL, ALT, SHIFT modifiers.
     */
    static String encodeModifierChar(char ch, boolean ctrl, boolean alt, boolean shift) {
        char out = ch;
        if (shift && out >= 'a' && out <= 'z') {
            out = (char) (out - 'a' + 'A');
        }
        String seq;
        if (ctrl) {
            if (out >= 'a' && out <= 'z') {
                seq = String.valueOf((char) (out - 'a' + 1));
            } else if (out >= 'A' && out <= 'Z') {
                seq = String.valueOf((char) (out - 'A' + 1));
            } else if (out == '[' || out == '3') {
                seq = "\u001b";
            } else if (out == '\\' || out == '4') {
                seq = "\u001c";
            } else if (out == ']' || out == '5') {
                seq = "\u001d";
            } else if (out == '^' || out == '6') {
                seq = "\u001e";
            } else if (out == '_' || out == '7' || out == '/') {
                seq = "\u001f";
            } else if (out == ' ' || out == '@' || out == '2') {
                seq = "\u0000";
            } else {
                seq = String.valueOf(out);
            }
        } else {
            seq = String.valueOf(out);
        }
        return alt ? ("\u001b" + seq) : seq;
    }

    /**
     * Encode special keys (ESC, TAB, arrows, HOME, END, PGUP, PGDN, DEL, BS, ENTER, Ctrl+C/D/Z/L)
     * using standard xterm/VT100 escape sequences, respecting CTRL/ALT/SHIFT modifiers.
     */
    static String encodeSpecialKey(String keyName, boolean ctrl, boolean alt, boolean shift) {
        return encodeSpecialKey(keyName, ctrl, alt, shift, false);
    }

    /**
     * v6.1 Extended VT100/xterm key encoder supporting DECCKM (Application Cursor Keys)
     * and F1-F12 function keys for vim, top, htop, less, nano, and tmux.
     */
    static String encodeSpecialKey(String keyName, boolean ctrl, boolean alt, boolean shift, boolean appCursorKeys) {
        if (keyName == null) return "";
        int mod = 1 + (shift ? 1 : 0) + (alt ? 2 : 0) + (ctrl ? 4 : 0);
        String ss3 = appCursorKeys ? "\u001bO" : "\u001b[";
        switch (keyName) {
            case "ESC": return "\u001b";
            case "TAB": return shift ? "\u001b[Z" : (alt ? "\u001b\t" : "\t");
            case "ENTER": return alt ? "\u001b\r" : "\r";
            case "BS": return alt ? "\u001b\u007f" : "\u007f";
            case "DEL": return mod > 1 ? ("\u001b[3;" + mod + "~") : "\u001b[3~";
            case "UP": return mod > 1 ? ("\u001b[1;" + mod + "A") : (ss3 + "A");
            case "DOWN": return mod > 1 ? ("\u001b[1;" + mod + "B") : (ss3 + "B");
            case "RIGHT": return mod > 1 ? ("\u001b[1;" + mod + "C") : (ss3 + "C");
            case "LEFT": return mod > 1 ? ("\u001b[1;" + mod + "D") : (ss3 + "D");
            case "HOME": return mod > 1 ? ("\u001b[1;" + mod + "H") : (ss3 + "H");
            case "END": return mod > 1 ? ("\u001b[1;" + mod + "F") : (ss3 + "F");
            case "PGUP": return mod > 1 ? ("\u001b[5;" + mod + "~") : "\u001b[5~";
            case "PGDN": return mod > 1 ? ("\u001b[6;" + mod + "~") : "\u001b[6~";
            case "F1": return mod > 1 ? ("\u001b[1;" + mod + "P") : "\u001bOP";
            case "F2": return mod > 1 ? ("\u001b[1;" + mod + "Q") : "\u001bOQ";
            case "F3": return mod > 1 ? ("\u001b[1;" + mod + "R") : "\u001bOR";
            case "F4": return mod > 1 ? ("\u001b[1;" + mod + "S") : "\u001bOS";
            case "F5": return mod > 1 ? ("\u001b[15;" + mod + "~") : "\u001b[15~";
            case "F6": return mod > 1 ? ("\u001b[17;" + mod + "~") : "\u001b[17~";
            case "F7": return mod > 1 ? ("\u001b[18;" + mod + "~") : "\u001b[18~";
            case "F8": return mod > 1 ? ("\u001b[19;" + mod + "~") : "\u001b[19~";
            case "F9": return mod > 1 ? ("\u001b[20;" + mod + "~") : "\u001b[20~";
            case "F10": return mod > 1 ? ("\u001b[21;" + mod + "~") : "\u001b[21~";
            case "F11": return mod > 1 ? ("\u001b[23;" + mod + "~") : "\u001b[23~";
            case "F12": return mod > 1 ? ("\u001b[24;" + mod + "~") : "\u001b[24~";
            case "CTRL_C": return "\u0003";
            case "CTRL_D": return "\u0004";
            case "CTRL_Z": return "\u001a";
            case "CTRL_L": return "\u000c";
            default: return "";
        }
    }

    /**
     * v6.1 Safe SSH command builder: rejects shell metacharacters and single-quotes each argument.
     * Returns null if input is empty or contains unsafe shell syntax.
     */
    static String buildSafeSshCommand(String rawTarget) {
        if (rawTarget == null) return null;
        String trimmed = rawTarget.trim();
        if (trimmed.isEmpty()) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == ';' || c == '&' || c == '|' || c == '$' || c == '`' || c == '(' || c == ')' || c == '<' || c == '>') {
                return null;
            }
        }
        List<String> tokens = DockerClient.splitShellArgs(trimmed);
        if (tokens.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("ssh");
        for (String tok : tokens) {
            sb.append(' ').append(DockerClient.shQuote(tok));
        }
        return sb.toString();
    }

    static final int PASTE_CHUNK_BYTES = 512;
    static final int PASTE_CONFIRM_BYTES = 1024;

    /** Returns true if pasted text contains newlines or exceeds safe single-shot byte size. */
    static boolean needsPasteConfirmation(String text) {
        if (text == null || text.isEmpty()) return false;
        if (text.contains("\n") || text.contains("\r")) return true;
        return text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > PASTE_CONFIRM_BYTES;
    }

    /**
     * Splits arbitrary UTF-8 text into byte-bounded chunks without ever splitting
     * multi-byte CJK characters or UTF-16 surrogate pairs across chunk boundaries.
     */
    static List<String> splitPasteChunks(String text, int maxBytesPerChunk) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int limit = Math.max(16, maxBytesPerChunk);
        StringBuilder cur = new StringBuilder();
        int curBytes = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            String unit = text.substring(i, i + charCount);
            int uBytes = unit.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (curBytes > 0 && curBytes + uBytes > limit) {
                out.add(cur.toString());
                cur.setLength(0);
                curBytes = 0;
            }
            cur.append(unit);
            curBytes += uBytes;
            i += charCount;
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}
