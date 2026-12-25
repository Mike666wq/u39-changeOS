package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v4.6 Pure-Java Xshell-style Terminal Store & Highlight Engine:
 * - Saved Sessions (grouped: 本地环境 / SSH 主机 / 容器快捷) with CRUD and persistence encoding
 * - Customizable Quick Commands (Xshell Quick Command Bar) with group filtering
 * - Fast non-intrusive Keyword Highlighting (ERROR / WARN / OK / RUNNING / IPv4)
 */
final class XshellStore {
    static final String PREF_SAVED_SESSIONS = "xshell_saved_sessions_v1";
    static final String PREF_QUICK_COMMANDS = "xshell_quick_commands_v1";
    static final String PREF_HIGHLIGHT_ENABLED = "xshell_highlight_enabled_v1";

    static final class SavedSession {
        final String id;
        final String group;
        final String name;
        final TerminalSessionManager.Kind kind;
        final String command;

        SavedSession(String id, String group, String name, TerminalSessionManager.Kind kind, String command) {
            this.id = id == null ? "" : id.trim();
            this.group = (group == null || group.trim().isEmpty()) ? "本地环境" : group.trim();
            this.name = (name == null || name.trim().isEmpty()) ? "未命名会话" : name.trim();
            this.kind = kind == null ? TerminalSessionManager.Kind.ANDROID_SHELL : kind;
            this.command = command == null ? "" : command.trim();
        }
    }

    static final class QuickCommand {
        final String id;
        final String group;
        final String label;
        final String command;
        final boolean appendEnter;

        QuickCommand(String id, String group, String label, String command, boolean appendEnter) {
            this.id = id == null ? "" : id.trim();
            this.group = (group == null || group.trim().isEmpty()) ? "常用" : group.trim();
            this.label = (label == null || label.trim().isEmpty()) ? "命令" : label.trim();
            this.command = command == null ? "" : command;
            this.appendEnter = appendEnter;
        }
    }

    static List<SavedSession> defaultSessions() {
        List<SavedSession> list = new ArrayList<>();
        list.add(new SavedSession("preset-uml", "本地环境", "UML Alpine 主机",
                TerminalSessionManager.Kind.HOST, ""));
        list.add(new SavedSession("preset-android", "本地环境", "Android 本地 PTY",
                TerminalSessionManager.Kind.ANDROID_SHELL, ""));
        list.add(new SavedSession("preset-root", "本地环境", "Android 宿主 Root",
                TerminalSessionManager.Kind.ANDROID_ROOT, ""));
        list.add(new SavedSession("preset-debian", "本地环境", "Debian 13 Chroot",
                TerminalSessionManager.Kind.DEBIAN_CHROOT, ""));
        list.add(new SavedSession("preset-docker-ps", "容器快捷", "Docker 容器概览",
                TerminalSessionManager.Kind.HOST, "docker ps -a"));
        list.add(new SavedSession("preset-sysmon", "容器快捷", "UML 资源监控 (top)",
                TerminalSessionManager.Kind.HOST, "top"));
        return list;
    }

    static List<QuickCommand> defaultQuickCommands() {
        List<QuickCommand> list = new ArrayList<>();
        list.add(new QuickCommand("qc-ls", "常用", "ls -la", "ls -la", true));
        list.add(new QuickCommand("qc-pwd", "常用", "pwd", "pwd", true));
        list.add(new QuickCommand("qc-sys", "常用", "磁盘/内存", "df -h; free -m 2>/dev/null || cat /proc/meminfo | head -n 5", true));
        list.add(new QuickCommand("qc-ps", "常用", "进程", "ps -ef | head -n 30", true));
        list.add(new QuickCommand("qc-net", "常用", "端口", "ss -tulnp 2>/dev/null || netstat -tulnp 2>/dev/null", true));
        list.add(new QuickCommand("qc-dps", "Docker", "docker ps", "docker ps -a", true));
        list.add(new QuickCommand("qc-dstats", "Docker", "docker stats", "docker stats --no-stream", true));
        list.add(new QuickCommand("qc-dimg", "Docker", "docker images", "docker images", true));
        list.add(new QuickCommand("qc-dev", "开发", "开发工具链", "for t in python3 git gcc g++ node npm ssh; do p=$(command -v $t 2>/dev/null); echo \"$t: ${p:-未安装}\"; done", true));
        list.add(new QuickCommand("qc-rem-sys", "远程", "远端概览", "uname -a && free -m && df -h", true));
        list.add(new QuickCommand("qc-rem-dps", "远程", "远端容器", "docker ps -a", true));
        list.add(new QuickCommand("qc-rem-bx", "远程", "远端 Buildx", "docker buildx ls", true));
        list.add(new QuickCommand("qc-clear", "常用", "clear", "clear", true));
        return list;
    }

    static Map<String, List<SavedSession>> groupSessions(List<SavedSession> sessions) {
        Map<String, List<SavedSession>> map = new LinkedHashMap<>();
        if (sessions == null) return map;
        for (SavedSession s : sessions) {
            List<SavedSession> bucket = map.get(s.group);
            if (bucket == null) {
                bucket = new ArrayList<>();
                map.put(s.group, bucket);
            }
            bucket.add(s);
        }
        return map;
    }

    static String encodeSessions(List<SavedSession> sessions) {
        if (sessions == null || sessions.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (SavedSession s : sessions) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(esc(s.id)).append('\t')
                    .append(esc(s.group)).append('\t')
                    .append(esc(s.name)).append('\t')
                    .append(s.kind.name()).append('\t')
                    .append(esc(s.command));
        }
        return sb.toString();
    }

    static List<SavedSession> decodeSessions(String raw) {
        if (raw == null || raw.trim().isEmpty()) return defaultSessions();
        List<SavedSession> out = new ArrayList<>();
        String[] lines = raw.split("\n");
        for (String line : lines) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 5) continue;
            TerminalSessionManager.Kind kind;
            try {
                kind = TerminalSessionManager.Kind.valueOf(p[3].trim());
            } catch (IllegalArgumentException e) {
                kind = TerminalSessionManager.Kind.ANDROID_SHELL;
            }
            out.add(new SavedSession(unesc(p[0]), unesc(p[1]), unesc(p[2]), kind, unesc(p[4])));
        }
        return out.isEmpty() ? defaultSessions() : out;
    }

    static String encodeQuickCommands(List<QuickCommand> cmds) {
        if (cmds == null || cmds.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (QuickCommand q : cmds) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(esc(q.id)).append('\t')
                    .append(esc(q.group)).append('\t')
                    .append(esc(q.label)).append('\t')
                    .append(esc(q.command)).append('\t')
                    .append(q.appendEnter ? "1" : "0");
        }
        return sb.toString();
    }

    static List<QuickCommand> decodeQuickCommands(String raw) {
        if (raw == null || raw.trim().isEmpty()) return defaultQuickCommands();
        List<QuickCommand> out = new ArrayList<>();
        String[] lines = raw.split("\n");
        for (String line : lines) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 5) continue;
            out.add(new QuickCommand(unesc(p[0]), unesc(p[1]), unesc(p[2]), unesc(p[3]), "1".equals(p[4].trim())));
        }
        return out.isEmpty() ? defaultQuickCommands() : out;
    }

    /**
     * Computes non-intrusive Xshell-style foreground color overrides for a single terminal row.
     * Returns null when no keyword matches (zero allocation in the common case).
     * Non-zero entries in the returned int[] represent ARGB foreground colors for matching cells.
     */
    static int[] computeRowHighlights(char[] row, int limit) {
        if (row == null || limit <= 0) return null;
        int len = Math.min(row.length, limit);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            char c = row[i];
            sb.append(c == '\0' ? ' ' : c);
        }
        String text = sb.toString();
        String upper = text.toUpperCase(Locale.ROOT);
        int[] colors = null;

        // Error keywords (Red #f85149)
        colors = markKeywords(upper, colors, len, 0xfff85149,
                "ERROR", "FATAL", "FAILED", "FAIL", "EXCEPTION", "DENIED", "REFUSED", "CRITICAL");
        // Warning keywords (Amber #d29922)
        colors = markKeywords(upper, colors, len, 0xffd29922,
                "WARN", "WARNING", "TIMEOUT", "RETRY", "DEPRECATED");
        // Success / Healthy keywords (Green #3fb950)
        colors = markKeywords(upper, colors, len, 0xff3fb950,
                "PASS", "SUCCESS", "RUNNING", "CONNECTED", "ACTIVE", "READY", "[OK]");

        return colors;
    }

    private static int[] markKeywords(String upper, int[] colors, int len, int argb, String... keywords) {
        for (String kw : keywords) {
            int kwLen = kw.length();
            int idx = upper.indexOf(kw);
            while (idx >= 0) {
                boolean leftOk = idx == 0 || !isWordChar(upper.charAt(idx - 1)) || kw.charAt(0) == '[';
                int end = idx + kwLen;
                boolean rightOk = end >= len || !isWordChar(upper.charAt(end)) || kw.charAt(kwLen - 1) == ']';
                if (leftOk && rightOk) {
                    if (colors == null) colors = new int[len];
                    for (int c = idx; c < Math.min(end, len); c++) {
                        if (colors[c] == 0) colors[c] = argb;
                    }
                }
                idx = upper.indexOf(kw, idx + kwLen);
            }
        }
        return colors;
    }

    private static boolean isWordChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }

    private static String unesc(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                if (next == 't') sb.append('\t');
                else if (next == 'n') sb.append('\n');
                else sb.append(next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static List<String> listQuickCommandGroups(List<QuickCommand> cmds) {
        List<String> groups = new ArrayList<>();
        groups.add("全部");
        if (cmds == null) return groups;
        for (QuickCommand q : cmds) {
            if (!groups.contains(q.group)) groups.add(q.group);
        }
        return Collections.unmodifiableList(groups);
    }
}
