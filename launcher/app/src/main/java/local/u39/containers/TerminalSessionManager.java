package local.u39.containers;

import java.util.*;

/**
 * 1.6 Multi-session Terminal Model (pure Java, unit-testable).
 * Separates Linux Host Shell sessions from container `docker exec` sessions,
 * enforces a bounded max-tab cap, and supports independent closing without
 * affecting sibling sessions.
 */
final class TerminalSessionManager {
    static final int MAX_SESSIONS = 6;

    enum Kind { HOST, EXEC }
    enum ConnState { DISCONNECTED, CONNECTING, CONNECTED, FAILED }

    static final class SessionMeta {
        final int id;
        final Kind kind;
        final String title;
        final String initCommand;
        ConnState state = ConnState.DISCONNECTED;

        SessionMeta(int id, Kind kind, String title, String initCommand) {
            this.id = id;
            this.kind = kind;
            this.title = title;
            this.initCommand = initCommand == null ? "" : initCommand;
        }
    }

    private final List<SessionMeta> sessions = new ArrayList<>();
    private int nextId = 1;
    private int hostCounter = 0;
    private int activeId = -1;

    synchronized SessionMeta createHostSession() {
        if (sessions.size() >= MAX_SESSIONS) return null;
        hostCounter++;
        SessionMeta m = new SessionMeta(nextId++, Kind.HOST, "主机 #" + hostCounter, "");
        sessions.add(m);
        activeId = m.id;
        return m;
    }

    synchronized SessionMeta createExecSession(String label, String execCommand) {
        if (sessions.size() >= MAX_SESSIONS) return null;
        String cleanLabel = (label == null || label.trim().isEmpty()) ? "容器" : label.trim();
        if (cleanLabel.length() > 16) cleanLabel = cleanLabel.substring(0, 16) + "…";
        SessionMeta m = new SessionMeta(nextId++, Kind.EXEC, "exec:" + cleanLabel, execCommand);
        sessions.add(m);
        activeId = m.id;
        return m;
    }

    synchronized boolean closeSession(int id) {
        int idx = -1;
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).id == id) { idx = i; break; }
        }
        if (idx < 0) return false;
        sessions.remove(idx);
        if (activeId == id) {
            if (sessions.isEmpty()) activeId = -1;
            else activeId = sessions.get(Math.min(idx, sessions.size() - 1)).id;
        }
        return true;
    }

    synchronized boolean selectSession(int id) {
        for (SessionMeta m : sessions) {
            if (m.id == id) {
                activeId = id;
                return true;
            }
        }
        return false;
    }

    synchronized SessionMeta activeSession() {
        for (SessionMeta m : sessions) {
            if (m.id == activeId) return m;
        }
        return sessions.isEmpty() ? null : sessions.get(0);
    }

    synchronized SessionMeta findById(int id) {
        for (SessionMeta m : sessions) {
            if (m.id == id) return m;
        }
        return null;
    }

    synchronized List<SessionMeta> allSessions() {
        return new ArrayList<>(sessions);
    }

    synchronized int count() {
        return sessions.size();
    }

    synchronized void setState(int id, ConnState st) {
        SessionMeta m = findById(id);
        if (m != null) m.state = st;
    }

    static String stateLabel(ConnState st) {
        if (st == null) return "未连接";
        switch (st) {
            case CONNECTING: return "连接中…";
            case CONNECTED: return "已连接";
            case FAILED: return "连接失败";
            default: return "已断开";
        }
    }

    static String extractExecTarget(String cmd) {
        if (cmd == null) return null;
        String t = cmd.trim();
        if (!t.startsWith("docker exec ")) return null;
        String[] parts = t.split("\\s+");
        for (int i = 2; i < parts.length; i++) {
            String tok = parts[i];
            if (tok.startsWith("-")) continue;
            return tok.replace("'", "").replace("\"", "");
        }
        return "容器";
    }
}
