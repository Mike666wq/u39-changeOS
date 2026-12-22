package local.u39.containers;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.os.Handler;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 1.6 Multi-Session Terminal UI (Host Shells + Container Exec Tabs).
 * - Each tab owns an independent TerminalView + PtyClient.PtySession.
 * - Closing or disconnecting one tab never interrupts sibling sessions.
 * - Never prints session tokens or proxy credentials in UI logs.
 */
final class TerminalTabsUi {
    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final TerminalSessionManager mgr = new TerminalSessionManager();
    private final Map<Integer, TerminalView> views = new HashMap<>();
    private final Map<Integer, PtyClient.PtySession> ptys = new HashMap<>();
    private final List<String> cmdHistory = new ArrayList<>();
    private float currentFontSp = 13f;

    private LinearLayout tabBar;
    private FrameLayout termHost;
    private TextView statusBadge;

    TerminalTabsUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12), UiKit.dp(activity, 20), UiKit.dp(activity, 10));
        LinearLayout titleBox = new LinearLayout(activity);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(UiKit.text(activity, "多会话终端", 18, p.FG, true));
        titleBox.addView(UiKit.text(activity, "独立并行 Linux 主机 Shell 与容器 docker exec 会话（最多 6 个标签）", 11, p.MUTED, false), UiKit.gapTop(activity, 2));
        header.addView(titleBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        statusBadge = UiKit.badge(activity, "未连接", p.MUTED, UiKit.withAlpha(p.EDGE, 140));
        header.addView(statusBadge, UiKit.gapEnd(activity, 8));

        Button newHostBtn = UiKit.button(activity, p, "+ 主机终端", UiKit.BtnStyle.PRIMARY, true);
        newHostBtn.setOnClickListener(v -> openNewHostTab(true));
        header.addView(newHostBtn, UiKit.gapEnd(activity, 4));

        Button reconnBtn = UiKit.button(activity, p, "重连", UiKit.BtnStyle.SECONDARY, true);
        reconnBtn.setOnClickListener(v -> reconnectActive());
        header.addView(reconnBtn, UiKit.gapEnd(activity, 4));

        Button closeBtn = UiKit.button(activity, p, "关闭当前", UiKit.BtnStyle.DANGER, true);
        closeBtn.setOnClickListener(v -> closeActiveTab());
        header.addView(closeBtn, UiKit.gapEnd(activity, 4));

        Button clrBtn = UiKit.button(activity, p, "清屏", UiKit.BtnStyle.SECONDARY, true);
        clrBtn.setOnClickListener(v -> {
            TerminalView tv = activeTerminalView();
            if (tv != null) tv.clearAll();
        });
        header.addView(clrBtn, UiKit.gapEnd(activity, 4));

        Button copyBtn = UiKit.button(activity, p, "复制", UiKit.BtnStyle.SECONDARY, true);
        copyBtn.setOnClickListener(v -> {
            TerminalView tv = activeTerminalView();
            if (tv == null) return;
            ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("u39-term", tv.getVisibleText()));
                Toast.makeText(activity, "已复制当前终端内容", Toast.LENGTH_SHORT).show();
            }
        });
        header.addView(copyBtn, UiKit.gapEnd(activity, 4));

        Button pasteBtn = UiKit.button(activity, p, "粘贴", UiKit.BtnStyle.SECONDARY, true);
        pasteBtn.setOnClickListener(v -> pasteClipboardToActive());
        header.addView(pasteBtn, UiKit.gapEnd(activity, 4));

        Button zoomOutBtn = UiKit.button(activity, p, "A-", UiKit.BtnStyle.SECONDARY, true);
        zoomOutBtn.setOnClickListener(v -> adjustFontSize(-1.5f));
        header.addView(zoomOutBtn, UiKit.gapEnd(activity, 4));

        Button zoomInBtn = UiKit.button(activity, p, "A+", UiKit.BtnStyle.SECONDARY, true);
        zoomInBtn.setOnClickListener(v -> adjustFontSize(1.5f));
        header.addView(zoomInBtn, UiKit.gapEnd(activity, 4));

        Button histBtn = UiKit.button(activity, p, "常用/历史", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        histBtn.setOnClickListener(v -> showCommandHistoryDialog());
        header.addView(histBtn);
        page.addView(header);
        page.addView(UiKit.divider(activity, p, false));

        // Tab strip
        HorizontalScrollView tabScroll = new HorizontalScrollView(activity);
        tabScroll.setBackgroundColor(0xff0d131a);
        tabBar = new LinearLayout(activity);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabBar.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 6), UiKit.dp(activity, 12), UiKit.dp(activity, 6));
        tabScroll.addView(tabBar);
        page.addView(tabScroll);

        // Terminal views container
        termHost = new FrameLayout(activity);
        page.addView(termHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Soft-key bar
        HorizontalScrollView barScroll = new HorizontalScrollView(activity);
        barScroll.setBackgroundColor(0xff0b1016);
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 4));
        String[][] keys = {
                {"Esc", "\u001b"}, {"Tab", "\t"}, {"Ctrl+C", "\u0003"}, {"Ctrl+D", "\u0004"}, {"Ctrl+L", "\u000c"},
                {"↑", "\u001b[A"}, {"↓", "\u001b[B"}, {"←", "\u001b[D"}, {"→", "\u001b[C"},
                {"docker ps", "docker ps -a\n"}, {"docker images", "docker images\n"}, {"df -h", "df -h /persist\n"}
        };
        for (String[] k : keys) {
            Button kb = UiKit.button(activity, p, k[0], UiKit.BtnStyle.SECONDARY, true);
            kb.setOnClickListener(v -> sendRawToActive(k[1]));
            bar.addView(kb, UiKit.gapEnd(activity, 5));
        }
        barScroll.addView(bar);
        page.addView(barScroll);

        // Interactive command input bar
        LinearLayout inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundColor(0xff101820);
        inputRow.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 6), UiKit.dp(activity, 10), UiKit.dp(activity, 8));

        EditText cmdInput = new EditText(activity);
        cmdInput.setHint("$ 向当前活动标签发送 Linux / Docker 命令，回车执行…");
        cmdInput.setTextColor(p.terminalText);
        cmdInput.setHintTextColor(p.terminalHint);
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cmdInput.setSingleLine(true);
        cmdInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        cmdInput.setBackground(UiKit.roundBg(0xff161f29, UiKit.dp(activity, 6), 0xff30363d, UiKit.dp(activity, 1)));
        cmdInput.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));

        Runnable sendCmd = () -> {
            PtyClient.PtySession s = activePty();
            if (s == null || s.isClosed()) {
                Toast.makeText(activity, "当前标签未连接，请先启动 Linux 或点重连", Toast.LENGTH_SHORT).show();
                return;
            }
            String text = cmdInput.getText().toString();
            recordHistory(text);
            cmdInput.setText("");
            bg.execute(() -> s.write(text + "\n"));
        };
        cmdInput.setOnEditorActionListener((v, actionId, event) -> { sendCmd.run(); return true; });
        inputRow.addView(cmdInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button sendBtn = UiKit.button(activity, p, "执行", UiKit.BtnStyle.PRIMARY, true);
        sendBtn.setOnClickListener(v -> sendCmd.run());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(UiKit.dp(activity, 8));
        inputRow.addView(sendBtn, slp);
        page.addView(inputRow);

        // Initialize default Host #1 tab
        openNewHostTab(false);
        return page;
    }

    void onTerminalTabShown() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) {
            openNewHostTab(true);
            return;
        }
        PtyClient.PtySession s = ptys.get(active.id);
        if ((s == null || s.isClosed()) && GuestService.canSend()) {
            connectSession(active.id, null);
        } else {
            refreshTabStripAndStatus();
        }
    }

    void openCommand(String cmd) {
        if (cmd == null) return;
        String execTarget = TerminalSessionManager.extractExecTarget(cmd);
        if (execTarget != null) {
            TerminalSessionManager.SessionMeta m = mgr.createExecSession(execTarget, cmd);
            if (m == null) {
                Toast.makeText(activity, "已达最大终端标签数（" + TerminalSessionManager.MAX_SESSIONS + "）", Toast.LENGTH_SHORT).show();
                return;
            }
            attachViewForSession(m);
            showSession(m.id);
            if (GuestService.canSend()) connectSession(m.id, cmd);
            else refreshTabStripAndStatus();
            return;
        }
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null || active.kind != TerminalSessionManager.Kind.HOST) {
            active = mgr.createHostSession();
            if (active == null) active = mgr.activeSession();
            else attachViewForSession(active);
        }
        if (active == null) return;
        showSession(active.id);
        PtyClient.PtySession s = ptys.get(active.id);
        if (s != null && !s.isClosed()) {
            bg.execute(() -> s.write(cmd + "\n"));
        } else if (GuestService.canSend()) {
            connectSession(active.id, cmd);
        }
    }

    void openNewHostTab(boolean autoConnect) {
        TerminalSessionManager.SessionMeta m = mgr.createHostSession();
        if (m == null) {
            Toast.makeText(activity, "已达最大终端标签数（" + TerminalSessionManager.MAX_SESSIONS + "）", Toast.LENGTH_SHORT).show();
            return;
        }
        attachViewForSession(m);
        showSession(m.id);
        if (autoConnect && GuestService.canSend()) connectSession(m.id, null);
        else refreshTabStripAndStatus();
    }

    void closeAllSessions() {
        for (PtyClient.PtySession s : new ArrayList<>(ptys.values())) {
            if (s != null) bg.execute(s::close);
        }
        ptys.clear();
        for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
            mgr.setState(m.id, TerminalSessionManager.ConnState.DISCONNECTED);
        }
        refreshTabStripAndStatus();
    }

    private void attachViewForSession(TerminalSessionManager.SessionMeta m) {
        TerminalView tv = new TerminalView(activity);
        tv.setSizeListener((cols, rows) -> {
            PtyClient.PtySession s = ptys.get(m.id);
            if (s != null && !s.isClosed()) bg.execute(() -> s.resize(cols, rows));
        });
        views.put(m.id, tv);
        termHost.addView(tv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void showSession(int id) {
        mgr.selectSession(id);
        for (Map.Entry<Integer, TerminalView> e : views.entrySet()) {
            e.getValue().setVisibility(e.getKey() == id ? View.VISIBLE : View.GONE);
        }
        refreshTabStripAndStatus();
    }

    private void closeActiveTab() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) return;
        if (mgr.count() <= 1) {
            Toast.makeText(activity, "至少保留 1 个终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        int id = active.id;
        PtyClient.PtySession s = ptys.remove(id);
        if (s != null) bg.execute(s::close);
        TerminalView tv = views.remove(id);
        if (tv != null) termHost.removeView(tv);
        mgr.closeSession(id);
        TerminalSessionManager.SessionMeta next = mgr.activeSession();
        if (next != null) showSession(next.id);
        else refreshTabStripAndStatus();
    }

    private void reconnectActive() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) { openNewHostTab(true); return; }
        connectSession(active.id, active.initCommand.isEmpty() ? null : active.initCommand);
    }

    private void connectSession(int id, String initialCmd) {
        if (!GuestService.canSend()) {
            mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
            refreshTabStripAndStatus();
            return;
        }
        PtyClient.PtySession old = ptys.remove(id);
        if (old != null) bg.execute(old::close);

        TerminalView tv = views.get(id);
        int cols = tv == null ? 96 : Math.max(40, tv.getCols());
        int rows = tv == null ? 26 : Math.max(12, tv.getRows());
        String tok = GuestService.sessionToken;
        mgr.setState(id, TerminalSessionManager.ConnState.CONNECTING);
        refreshTabStripAndStatus();

        bg.execute(() -> {
            try {
                PtyClient.PtySession s = PtyClient.PtySession.open(tok, cols, rows, new PtyClient.PtySession.Listener() {
                    @Override public void onData(byte[] data, int length) {
                        byte[] copy = Arrays.copyOf(data, length);
                        ui.post(() -> {
                            TerminalView target = views.get(id);
                            if (target != null) target.feed(copy, copy.length);
                        });
                    }
                    @Override public void onClose() {
                        ui.post(() -> {
                            mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
                            refreshTabStripAndStatus();
                        });
                    }
                });
                ptys.put(id, s);
                if (initialCmd != null && !initialCmd.isEmpty()) {
                    s.write(initialCmd + "\n");
                }
                ui.post(() -> {
                    mgr.setState(id, TerminalSessionManager.ConnState.CONNECTED);
                    refreshTabStripAndStatus();
                });
            } catch (IOException e) {
                ui.post(() -> {
                    mgr.setState(id, TerminalSessionManager.ConnState.FAILED);
                    refreshTabStripAndStatus();
                });
            }
        });
    }

    private void sendRawToActive(String raw) {
        PtyClient.PtySession s = activePty();
        if (s != null && !s.isClosed()) bg.execute(() -> s.write(raw));
        else Toast.makeText(activity, "当前终端标签未连接", Toast.LENGTH_SHORT).show();
    }

    private TerminalView activeTerminalView() {
        TerminalSessionManager.SessionMeta m = mgr.activeSession();
        return m == null ? null : views.get(m.id);
    }

    private PtyClient.PtySession activePty() {
        TerminalSessionManager.SessionMeta m = mgr.activeSession();
        return m == null ? null : ptys.get(m.id);
    }

    private void refreshTabStripAndStatus() {
        if (tabBar == null) return;
        tabBar.removeAllViews();
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
            boolean isAct = active != null && active.id == m.id;
            String dot = m.state == TerminalSessionManager.ConnState.CONNECTED ? "● "
                    : (m.state == TerminalSessionManager.ConnState.CONNECTING ? "◐ " : "○ ");
            Button tb = UiKit.button(activity, p, dot + m.title,
                    isAct ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            tb.setOnClickListener(v -> showSession(m.id));
            tabBar.addView(tb, UiKit.gapEnd(activity, 6));
        }
        if (statusBadge != null) {
            if (!GuestService.canSend()) {
                statusBadge.setText("Linux 未启动");
                statusBadge.setTextColor(p.MUTED);
            } else if (active == null) {
                statusBadge.setText("无会话");
                statusBadge.setTextColor(p.MUTED);
            } else {
                statusBadge.setText(active.title + " · " + TerminalSessionManager.stateLabel(active.state));
                statusBadge.setTextColor(active.state == TerminalSessionManager.ConnState.CONNECTED ? p.ACCENT
                        : (active.state == TerminalSessionManager.ConnState.FAILED ? p.ERROR : p.MUTED));
            }
        }
    }

    private void pasteClipboardToActive() {
        ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
        if (cm == null || !cm.hasPrimaryClip()) {
            Toast.makeText(activity, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence cs = clip.getItemAt(0).coerceToText(activity);
        if (cs == null || cs.length() == 0) return;
        String text = cs.toString();
        sendRawToActive(text);
        Toast.makeText(activity, "已粘贴 " + text.length() + " 字符到终端", Toast.LENGTH_SHORT).show();
    }

    private void adjustFontSize(float deltaSp) {
        currentFontSp = Math.max(9f, Math.min(22f, currentFontSp + deltaSp));
        for (TerminalView tv : views.values()) {
            tv.setFontSizeSp(currentFontSp);
        }
        Toast.makeText(activity, "终端字号：" + String.format(Locale.US, "%.1f sp", currentFontSp), Toast.LENGTH_SHORT).show();
    }

    private void recordHistory(String cmd) {
        if (cmd == null) return;
        String t = cmd.trim();
        if (t.isEmpty()) return;
        cmdHistory.remove(t);
        cmdHistory.add(0, t);
        while (cmdHistory.size() > 20) cmdHistory.remove(cmdHistory.size() - 1);
    }

    private void showCommandHistoryDialog() {
        List<String> items = new ArrayList<>();
        for (String h : cmdHistory) items.add("[历史] " + h);
        String[] presets = {
                "source /persist/dev/profile.sh && env | grep persist",
                "docker ps -a --format 'table {{.Names}}\\t{{.Status}}\\t{{.Ports}}'",
                "docker stats --no-stream",
                "df -h /persist && free -m",
                "uname -a && cat /etc/os-release",
                "ls -la /persist/apps /persist/workspaces"
        };
        for (String pr : presets) items.add("[常用] " + pr);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("终端命令历史与开发快捷命令")
                .setItems(items.toArray(new String[0]), (d, idx) -> {
                    String raw = items.get(idx);
                    int sp = raw.indexOf("] ");
                    String cmd = sp >= 0 ? raw.substring(sp + 2) : raw;
                    recordHistory(cmd);
                    sendRawToActive(cmd + "\n");
                })
                .setNegativeButton("关闭", null).show();
    }
}
