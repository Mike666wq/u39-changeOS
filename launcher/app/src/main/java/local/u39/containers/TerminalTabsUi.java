package local.u39.containers;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.os.Handler;
import android.text.InputType;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * v3.3 Multi-Session Terminal UI:
 * - 7 terminal types: UML Guest, Docker Exec, Podman Exec, SSH, Android Shell, Android Host Root, Debian Chroot
 * - Real PTY (UML) + LocalShellSession (Android/Root/Debian) with strict host/guest root isolation
 * - Session rename, disconnect/reconnect, foreground/background preservation, bounded redacted logs
 * - Full shortcut bar (ESC, TAB, sticky CTRL/ALT/SHIFT, arrows, HOME/END/PGUP/PGDN, Ctrl+C/D/Z/L)
 * - Hardware Bluetooth/USB keyboard forwarding, font size, 4 color schemes, line-range copy & multi-line paste
 */
final class TerminalTabsUi {
    private final Activity activity;
    private final ThemePalette p;
    private final android.content.SharedPreferences prefs;
    private final ExecutorService bg;
    private final Handler ui;
    private final RootManager.StateController rootController;
    private final TerminalSessionManager mgr = new TerminalSessionManager();
    private final Map<Integer, TerminalView> views = new HashMap<>();
    private final Map<Integer, PtyClient.PtySession> ptys = new HashMap<>();
    private final Map<Integer, LocalShellSession> localShells = new HashMap<>();
    private final List<String> cmdHistory = new ArrayList<>();

    private float currentFontSp = 13f;
    private TerminalSessionManager.ColorScheme currentScheme = TerminalSessionManager.ColorScheme.DARK_GITHUB;
    private boolean stickyCtrl = false;
    private boolean stickyAlt = false;
    private boolean stickyShift = false;
    private int historyCursor = -1;

    private LinearLayout tabBar;
    private FrameLayout termHost;
    private TextView statusBadge;
    private Button ctrlModBtn, altModBtn, shiftModBtn;
    private LinearLayout inputRow;
    private EditText cmdInput;

    TerminalTabsUi(Activity activity, ThemePalette p, android.content.SharedPreferences prefs,
                   ExecutorService bg, Handler ui, RootManager.StateController rootController) {
        this.activity = activity;
        this.p = p;
        this.prefs = prefs;
        this.bg = bg;
        this.ui = ui;
        this.rootController = rootController != null ? rootController : new RootManager.StateController();
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xff0d1117);

        // v4.5 Unified Linux Terminal Top Bar (single sleek row: session tabs + '+' + status + keyboard + overflow)
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xff0d1117);
        topBar.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 8), UiKit.dp(activity, 4));

        HorizontalScrollView tabScroll = new HorizontalScrollView(activity);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabBar = new LinearLayout(activity);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabScroll.addView(tabBar);
        topBar.addView(tabScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        statusBadge = UiKit.badge(activity, "未连接", 0xff8b949e, 0xff161b22);
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        statusBadge.setOnClickListener(v -> {
            TerminalSessionManager.SessionMeta active = mgr.activeSession();
            if (active != null && active.state != TerminalSessionManager.ConnState.CONNECTED) {
                reconnectActive();
            }
        });
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = UiKit.dp(activity, 6);
        stLp.rightMargin = UiKit.dp(activity, 4);
        topBar.addView(statusBadge, stLp);

        Button kbBtn = createFlatTermKey("键盘", false);
        kbBtn.setOnClickListener(v -> {
            TerminalView tv = activeTerminalView();
            if (tv != null) tv.showSoftKeyboard();
        });
        topBar.addView(kbBtn, UiKit.gapEnd(activity, 4));

        Button moreBtn = createFlatTermKey("⋮", false);
        moreBtn.setContentDescription("更多终端操作");
        moreBtn.setOnClickListener(v -> showTerminalOverflowMenu());
        topBar.addView(moreBtn);

        page.addView(topBar);

        View topLine = new View(activity);
        topLine.setBackgroundColor(0xff21262d);
        page.addView(topLine, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 1)));

        // Full-bleed dark Linux terminal canvas
        termHost = new FrameLayout(activity);
        termHost.setBackgroundColor(0xff0d1117);
        page.addView(termHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        View botLine = new View(activity);
        botLine.setBackgroundColor(0xff21262d);
        page.addView(botLine, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 1)));

        // v4.5 Termux-style flat monospace Extra-Keys bar (ESC, TAB completion, modifiers, arrows, symbols, Ctrl shortcuts)
        HorizontalScrollView barScroll = new HorizontalScrollView(activity);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setBackgroundColor(0xff0b1016);
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(UiKit.dp(activity, 6), UiKit.dp(activity, 4), UiKit.dp(activity, 6), UiKit.dp(activity, 4));

        addSpecialKeyBtn(bar, "ESC", "ESC", false);
        addSpecialKeyBtn(bar, "TAB", "TAB", true);

        ctrlModBtn = createFlatTermKey("CTRL", false);
        ctrlModBtn.setOnClickListener(v -> { stickyCtrl = !stickyCtrl; refreshModifierButtons(); });
        bar.addView(ctrlModBtn, UiKit.gapEnd(activity, 4));

        altModBtn = createFlatTermKey("ALT", false);
        altModBtn.setOnClickListener(v -> { stickyAlt = !stickyAlt; refreshModifierButtons(); });
        bar.addView(altModBtn, UiKit.gapEnd(activity, 4));

        shiftModBtn = createFlatTermKey("SHIFT", false);
        shiftModBtn.setOnClickListener(v -> { stickyShift = !stickyShift; refreshModifierButtons(); });
        bar.addView(shiftModBtn, UiKit.gapEnd(activity, 4));

        addSpecialKeyBtn(bar, "↑", "UP", false);
        addSpecialKeyBtn(bar, "↓", "DOWN", false);
        addSpecialKeyBtn(bar, "←", "LEFT", false);
        addSpecialKeyBtn(bar, "→", "RIGHT", false);
        addLiteralKeyBtn(bar, "/");
        addLiteralKeyBtn(bar, "-");
        addLiteralKeyBtn(bar, "|");
        addLiteralKeyBtn(bar, "~");
        addSpecialKeyBtn(bar, "HOME", "HOME", false);
        addSpecialKeyBtn(bar, "END", "END", false);
        addSpecialKeyBtn(bar, "PGUP", "PGUP", false);
        addSpecialKeyBtn(bar, "PGDN", "PGDN", false);
        addSpecialKeyBtn(bar, "^C", "CTRL_C", false);
        addSpecialKeyBtn(bar, "^D", "CTRL_D", false);
        addSpecialKeyBtn(bar, "^Z", "CTRL_Z", false);
        addSpecialKeyBtn(bar, "^L", "CTRL_L", false);

        barScroll.addView(bar);
        page.addView(barScroll);

        // Optional command input bar (collapsed by default; tap terminal canvas directly to type)
        inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundColor(0xff101820);
        inputRow.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 5), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
        inputRow.setVisibility(View.GONE);

        Button prevHistBtn = createFlatTermKey("▲", false);
        prevHistBtn.setOnClickListener(v -> stepHistory(1));
        inputRow.addView(prevHistBtn, UiKit.gapEnd(activity, 4));

        Button nextHistBtn = createFlatTermKey("▼", false);
        nextHistBtn.setOnClickListener(v -> stepHistory(-1));
        inputRow.addView(nextHistBtn, UiKit.gapEnd(activity, 6));

        cmdInput = new EditText(activity);
        cmdInput.setHint("$ 输入整行命令回车执行…");
        cmdInput.setTextColor(0xffc9d1d9);
        cmdInput.setHintTextColor(0xff6e7681);
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        cmdInput.setSingleLine(true);
        cmdInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        cmdInput.setBackground(UiKit.roundBg(0xff161b22, UiKit.dp(activity, 5), 0xff30363d, UiKit.dp(activity, 1)));
        cmdInput.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 6), UiKit.dp(activity, 10), UiKit.dp(activity, 6));

        Runnable sendInput = () -> {
            String cmd = cmdInput.getText().toString();
            cmdInput.setText("");
            historyCursor = -1;
            if ((stickyCtrl || stickyAlt || stickyShift) && cmd.length() == 1) {
                String seq = TerminalSessionManager.encodeModifierChar(cmd.charAt(0), stickyCtrl, stickyAlt, stickyShift);
                clearStickyModifiers();
                sendRawToActive(seq);
                return;
            }
            if (!cmd.trim().isEmpty()) recordHistory(cmd.trim());
            sendRawToActive(cmd + "\r");
        };
        cmdInput.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN)) {
                sendInput.run();
                return true;
            }
            return false;
        });
        inputRow.addView(cmdInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button sendBtn = createFlatTermKey("发送", true);
        sendBtn.setOnClickListener(v -> sendInput.run());
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sendLp.leftMargin = UiKit.dp(activity, 6);
        inputRow.addView(sendBtn, sendLp);

        page.addView(inputRow);
        return page;
    }

    private Button createFlatTermKey(String label, boolean accent) {
        Button b = new Button(activity);
        b.setText(label);
        b.setAllCaps(false);
        b.setTypeface(Typeface.MONOSPACE, accent ? Typeface.BOLD : Typeface.NORMAL);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setTextColor(accent ? 0xff7ee787 : 0xffc9d1d9);
        b.setBackground(UiKit.roundBg(accent ? 0xff132a1e : 0xff161b22, UiKit.dp(activity, 4),
                accent ? 0xff238636 : 0xff30363d, UiKit.dp(activity, 1)));
        b.setMinWidth(UiKit.dp(activity, 34));
        b.setMinimumWidth(UiKit.dp(activity, 34));
        b.setMinHeight(UiKit.dp(activity, 30));
        b.setMinimumHeight(UiKit.dp(activity, 30));
        b.setPadding(UiKit.dp(activity, 9), UiKit.dp(activity, 4), UiKit.dp(activity, 9), UiKit.dp(activity, 4));
        return b;
    }

    private void addLiteralKeyBtn(LinearLayout bar, String literal) {
        Button kb = createFlatTermKey(literal, false);
        kb.setOnClickListener(v -> sendRawToActive(literal));
        bar.addView(kb, UiKit.gapEnd(activity, 4));
    }

    private void addSpecialKeyBtn(LinearLayout bar, String label, String keyName, boolean accent) {
        Button kb = createFlatTermKey(label, accent);
        kb.setOnClickListener(v -> {
            boolean c = stickyCtrl, a = stickyAlt, s = stickyShift;
            if ("CTRL_C".equals(keyName) || "CTRL_D".equals(keyName)
                    || "CTRL_Z".equals(keyName) || "CTRL_L".equals(keyName)) {
                c = false; a = false; s = false;
            }
            String seq = TerminalSessionManager.encodeSpecialKey(keyName, c, a, s);
            clearStickyModifiers();
            sendRawToActive(seq);
        });
        bar.addView(kb, UiKit.gapEnd(activity, 4));
    }

    private void refreshModifierButtons() {
        applyModStyle(ctrlModBtn, stickyCtrl);
        applyModStyle(altModBtn, stickyAlt);
        applyModStyle(shiftModBtn, stickyShift);
    }

    private void applyModStyle(Button btn, boolean active) {
        if (btn == null) return;
        btn.setTextColor(active ? 0xffffffff : 0xffc9d1d9);
        btn.setBackground(UiKit.roundBg(active ? 0xff1f6feb : 0xff161b22, UiKit.dp(activity, 4),
                active ? 0xff388bfd : 0xff30363d, UiKit.dp(activity, 1)));
    }

    private void clearStickyModifiers() {
        if (stickyCtrl || stickyAlt || stickyShift) {
            stickyCtrl = false;
            stickyAlt = false;
            stickyShift = false;
            refreshModifierButtons();
        }
    }

    private void stepHistory(int delta) {
        if (cmdHistory.isEmpty() || cmdInput == null) return;
        if (delta > 0) {
            historyCursor = Math.min(cmdHistory.size() - 1, historyCursor + 1);
        } else {
            historyCursor = Math.max(-1, historyCursor - 1);
        }
        if (historyCursor < 0) {
            cmdInput.setText("");
        } else {
            String h = cmdHistory.get(historyCursor);
            cmdInput.setText(h);
            cmdInput.setSelection(h.length());
        }
    }

    void onTerminalTabShown() {
        if (mgr.count() == 0) {
            if (GuestService.canSend()) {
                openSession(TerminalSessionManager.Kind.HOST, null, "", true);
            } else {
                openSession(TerminalSessionManager.Kind.ANDROID_SHELL, null, "", true);
            }
            return;
        }
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active != null && TerminalSessionManager.requiresUml(active.kind)
                && active.state == TerminalSessionManager.ConnState.DISCONNECTED
                && GuestService.canSend()) {
            connectSession(active.id, active.initCommand.isEmpty() ? null : active.initCommand);
        } else {
            refreshTabStripAndStatus();
        }
    }

    void openCommand(String command) {
        if (command == null || command.trim().isEmpty()) {
            onTerminalTabShown();
            return;
        }
        TerminalSessionManager.Kind kind = TerminalSessionManager.detectKindForCommand(command);
        String target = TerminalSessionManager.extractExecTarget(command);
        if (kind == TerminalSessionManager.Kind.EXEC && target != null) {
            openSession(TerminalSessionManager.Kind.EXEC, "Docker: " + target, command, true);
            return;
        }
        if (kind == TerminalSessionManager.Kind.PODMAN_EXEC && target != null) {
            openSession(TerminalSessionManager.Kind.PODMAN_EXEC, "Podman: " + target, command, true);
            return;
        }
        if (kind == TerminalSessionManager.Kind.SSH) {
            openSession(TerminalSessionManager.Kind.SSH, null, command, true);
            return;
        }
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null || !TerminalSessionManager.requiresUml(active.kind)) {
            openSession(TerminalSessionManager.Kind.HOST, null, command, true);
            return;
        }
        PtyClient.PtySession s = ptys.get(active.id);
        if (s != null && !s.isClosed()) {
            bg.execute(() -> s.write(command + "\n"));
        } else {
            connectSession(active.id, command);
        }
    }

    /** Close only UML-dependent PTY sessions (called when UML stops/restarts so Android Shell stays alive). */
    void closeUmlSessions() {
        for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
            if (!TerminalSessionManager.requiresUml(m.kind)) continue;
            PtyClient.PtySession s = ptys.remove(m.id);
            if (s != null) bg.execute(s::close);
            mgr.setState(m.id, TerminalSessionManager.ConnState.DISCONNECTED);
        }
        refreshTabStripAndStatus();
    }

    void closeAllSessions() {
        for (PtyClient.PtySession s : ptys.values()) {
            bg.execute(s::close);
        }
        ptys.clear();
        for (LocalShellSession ls : localShells.values()) {
            bg.execute(ls::close);
        }
        localShells.clear();
        for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
            mgr.setState(m.id, TerminalSessionManager.ConnState.DISCONNECTED);
        }
        refreshTabStripAndStatus();
    }

    private void showNewTerminalDialog() {
        if (mgr.count() >= TerminalSessionManager.MAX_SESSIONS) {
            Toast.makeText(activity, "最多同时打开 " + TerminalSessionManager.MAX_SESSIONS + " 个终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] types = {
                "UML Linux 客体终端（客体内部 Root · 真正 PTY）",
                "Android 普通终端（当前应用 UID · 无需 Root / 无需 UML）",
                "Android 宿主 Root 终端（经 RootManager 授权 · 宿主机身份）",
                "Debian Chroot 终端（" + EnvironmentHub.DEBIAN_ROOT_PATH + " · 经 RootManager）",
                "Docker 容器交互（docker exec -it）",
                "Podman 容器交互（podman exec -it）",
                "SSH 远程 Linux 主机（经 UML PTY）"
        };
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("新建终端会话（共 7 种类型）")
                .setItems(types, (d, which) -> {
                    switch (which) {
                        case 0:
                            openSession(TerminalSessionManager.Kind.HOST, null, "", true);
                            break;
                        case 1:
                            openSession(TerminalSessionManager.Kind.ANDROID_SHELL, null, "", true);
                            break;
                        case 2:
                            confirmAndOpenHostRoot(TerminalSessionManager.Kind.ANDROID_ROOT);
                            break;
                        case 3:
                            confirmAndOpenHostRoot(TerminalSessionManager.Kind.DEBIAN_CHROOT);
                            break;
                        case 4:
                            promptContainerExec(TerminalSessionManager.Kind.EXEC, "docker");
                            break;
                        case 5:
                            promptContainerExec(TerminalSessionManager.Kind.PODMAN_EXEC, "podman");
                            break;
                        case 6:
                            promptSshSession();
                            break;
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void openDebianChrootTab() {
        confirmAndOpenHostRoot(TerminalSessionManager.Kind.DEBIAN_CHROOT);
    }

    private void confirmAndOpenHostRoot(TerminalSessionManager.Kind kind) {
        boolean isDebian = kind == TerminalSessionManager.Kind.DEBIAN_CHROOT;
        String title = isDebian ? "进入 Debian Chroot 终端" : "打开 Android 宿主 Root 终端";
        String msg = isDebian
                ? "将通过 RootManager 检测到的当前 SU 后端进入 " + EnvironmentHub.DEBIAN_ROOT_PATH + "。\n"
                + "注意：此操作使用 Android 宿主 Root 权限（与 UML 客体 Root 严格隔离），首次可能触发 Root 管理器授权弹窗。"
                : "将通过 RootManager 检测到的当前 SU 后端打开 Android 宿主 Root 终端。\n"
                + "注意：此终端操作宿主机 Android（并非 UML 客体内部 Root），首次可能触发 Root 管理器授权弹窗。";
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("确认打开", (d, w) -> openSession(kind, null, "", true))
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptContainerExec(TerminalSessionManager.Kind kind, String runtime) {
        EditText et = new EditText(activity);
        et.setHint("输入容器名称或 ID（例如 nginx / alpine）");
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("打开 " + runtime + " 容器交互终端")
                .setMessage("将在 UML PTY 中执行：" + runtime + " exec -it <容器> /bin/sh（若存在 bash 可自行切换）")
                .setView(et)
                .setPositiveButton("连接", (d, w) -> {
                    String name = et.getText().toString().trim().replaceAll("[^A-Za-z0-9_.-]", "");
                    if (name.isEmpty()) {
                        Toast.makeText(activity, "请输入有效的容器名或 ID", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String cmd = runtime + " exec -it " + name + " sh -c 'command -v bash >/dev/null && exec bash || exec sh'";
                    String label = (kind == TerminalSessionManager.Kind.PODMAN_EXEC ? "Podman: " : "Docker: ") + name;
                    openSession(kind, label, cmd, true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptSshSession() {
        EditText et = new EditText(activity);
        et.setHint("例如 root@192.168.1.10 或 -p 2222 user@host");
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("新建 SSH 远程主机终端")
                .setMessage("将在 UML PTY 中执行 ssh 连接（需先开启联网或局域网可达）")
                .setView(et)
                .setPositiveButton("连接", (d, w) -> {
                    String target = et.getText().toString().trim();
                    if (target.isEmpty() || target.contains(";") || target.contains("&") || target.contains("|")) {
                        Toast.makeText(activity, "请输入合法的 SSH 目标参数", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String label = "SSH: " + (target.length() > 14 ? target.substring(0, 14) + "…" : target);
                    openSession(TerminalSessionManager.Kind.SSH, label, "ssh " + target, true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openSession(TerminalSessionManager.Kind kind, String customTitle, String initCmd, boolean autoConnect) {
        TerminalSessionManager.SessionMeta m = mgr.createSession(kind, customTitle, initCmd);
        if (m == null) {
            Toast.makeText(activity, "最多同时打开 " + TerminalSessionManager.MAX_SESSIONS + " 个终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        ensureViewFor(m);
        showSession(m.id);
        if (autoConnect) {
            connectSession(m.id, initCmd == null || initCmd.isEmpty() ? null : initCmd);
        }
    }

    private void ensureViewFor(TerminalSessionManager.SessionMeta m) {
        if (views.containsKey(m.id)) return;
        TerminalView tv = new TerminalView(activity);
        tv.setFontSizeSp(currentFontSp);
        tv.setColorScheme(currentScheme);
        tv.setAutoCrOnLf(false);
        tv.setSizeListener((c, r) -> {
            PtyClient.PtySession s = ptys.get(m.id);
            if (s != null && !s.isClosed()) bg.execute(() -> s.resize(c, r));
            LocalShellSession ls = localShells.get(m.id);
            if (ls != null && !ls.isClosed()) bg.execute(() -> ls.resize(c, r));
        });
        tv.setInputListener(data -> {
            String payload = data;
            if ((stickyCtrl || stickyAlt || stickyShift) && data.length() == 1) {
                payload = TerminalSessionManager.encodeModifierChar(data.charAt(0), stickyCtrl, stickyAlt, stickyShift);
                clearStickyModifiers();
            }
            sendRawToSession(m.id, payload);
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

    private void showRenameActiveDialog() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) return;
        showRenameDialog(active);
    }

    private void showRenameDialog(TerminalSessionManager.SessionMeta meta) {
        EditText et = new EditText(activity);
        et.setText(meta.title);
        et.setSelection(meta.title.length());
        et.setSingleLine(true);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("重命名终端标签")
                .setMessage("类型：" + TerminalSessionManager.kindLabel(meta.kind) + "（最多 " + TerminalSessionManager.MAX_TITLE_LEN + " 字符）")
                .setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    if (mgr.renameSession(meta.id, et.getText().toString())) {
                        refreshTabStripAndStatus();
                    } else {
                        Toast.makeText(activity, "名称不能为空", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void disconnectSessionById(int id) {
        PtyClient.PtySession ps = ptys.remove(id);
        if (ps != null) bg.execute(ps::close);
        LocalShellSession ls = localShells.remove(id);
        if (ls != null) bg.execute(ls::close);
        rootController.unregisterActiveSession(id);
        ui.post(() -> {
            mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
            refreshTabStripAndStatus();
        });
    }

    private void disconnectActive() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) return;
        disconnectSessionById(active.id);
        Toast.makeText(activity, "已断开当前终端会话，可随时点击「重连」恢复", Toast.LENGTH_SHORT).show();
    }

    private void closeActiveTab() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) return;
        if (mgr.count() <= 1) {
            Toast.makeText(activity, "至少保留 1 个终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        int id = active.id;
        PtyClient.PtySession ps = ptys.remove(id);
        if (ps != null) bg.execute(ps::close);
        LocalShellSession ls = localShells.remove(id);
        if (ls != null) bg.execute(ls::close);
        rootController.unregisterActiveSession(id);
        TerminalView tv = views.remove(id);
        if (tv != null) termHost.removeView(tv);
        mgr.closeSession(id);
        TerminalSessionManager.SessionMeta next = mgr.activeSession();
        if (next != null) showSession(next.id);
        else refreshTabStripAndStatus();
    }

    private void reconnectActive() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) {
            onTerminalTabShown();
            return;
        }
        connectSession(active.id, active.initCommand.isEmpty() ? null : active.initCommand);
    }

    private void connectSession(int id, String initialCmd) {
        TerminalSessionManager.SessionMeta meta = mgr.findById(id);
        if (meta == null) return;

        // Close any existing transport for this tab
        PtyClient.PtySession oldP = ptys.remove(id);
        if (oldP != null) bg.execute(oldP::close);
        LocalShellSession oldL = localShells.remove(id);
        if (oldL != null) bg.execute(oldL::close);
        rootController.unregisterActiveSession(id);

        TerminalView tv = views.get(id);
        int cols = tv == null ? 96 : Math.max(40, tv.getCols());
        int rows = tv == null ? 26 : Math.max(12, tv.getRows());

        if (!TerminalSessionManager.requiresUml(meta.kind)) {
            connectLocalShell(meta, cols, rows, initialCmd);
            return;
        }

        if (!GuestService.canSend()) {
            mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
            if (tv != null) {
                byte[] msg = "\u001b[33m[提示] UML Linux 虚拟机尚未启动，请先在左下角启动后再点击「重连」，或点击「+ 新建终端」打开 Android 本地终端。\u001b[0m\r\n"
                        .getBytes(StandardCharsets.UTF_8);
                tv.feed(msg, msg.length);
            }
            refreshTabStripAndStatus();
            return;
        }

        String tok = GuestService.sessionToken;
        mgr.setState(id, TerminalSessionManager.ConnState.CONNECTING);
        refreshTabStripAndStatus();

        bg.execute(() -> {
            try {
                PtyClient.PtySession s = PtyClient.PtySession.open(tok, cols, rows, new PtyClient.PtySession.Listener() {
                    @Override public void onData(byte[] data, int length) {
                        byte[] copy = Arrays.copyOf(data, length);
                        meta.appendLog(new String(copy, StandardCharsets.UTF_8));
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

    private void connectLocalShell(TerminalSessionManager.SessionMeta meta, int cols, int rows, String initialCmd) {
        mgr.setState(meta.id, TerminalSessionManager.ConnState.CONNECTING);
        refreshTabStripAndStatus();
        bg.execute(() -> {
            RootManager.Backend selectedBackend = RootManager.Backend.NONE;
            String suPath = null;
            String backendLabel = null;
            boolean needsRoot = TerminalSessionManager.requiresAndroidHostRoot(meta.kind);
            try {
                if (needsRoot) {
                    long now = System.currentTimeMillis();
                    RootManager.ManagerChecker mgrChecker = RootManagerUi.createManagerChecker(activity);
                    RootManager.Backend preferred = rootController.getPreferredBackend();
                    RootManager.RootSnapshot det = RootManager.inspectReadOnly(
                            RootManager.DEFAULT_CANDIDATES, RootManager.DEFAULT_PATH_CHECKER,
                            EnvironmentHub.DEFAULT_RUNNER, preferred, mgrChecker, now);
                    rootController.applyReadOnly(rootController.nextRequestSeq(), det, now);
                    RootManager.RootSnapshot cur = rootController.getCurrent();
                    if (cur == null) cur = det;

                    if (cur.primaryBackend == RootManager.Backend.NONE || cur.suBinary == null || cur.suBinary.isEmpty()) {
                        throw new IOException("当前设备未检测到可用 Android Root 后端（" + cur.primaryBackend.label + "）");
                    }
                    if (cur.lifecycleState.isDaemonDown()) {
                        throw new IOException("Root 守护进程未运行（" + cur.daemonState + "），拒绝建立假连接");
                    }
                    if (cur.lifecycleState == RootManager.AuthLifecycleState.MANAGER_MISSING) {
                        throw new IOException("缺少配套授权管理器（" + cur.primaryBackend.managerPackage
                                + " 未安装），无法发起 Root 授权弹窗");
                    }
                    selectedBackend = cur.primaryBackend;
                    suPath = cur.suBinary;
                    backendLabel = cur.primaryBackend.label + " (" + cur.suBinary + ")";

                    byte[] waitMsg = ("\u001b[90m[Root 握手] 正在通过 " + backendLabel
                            + " 进行会话内 uid=0/euid=0 真实身份核验（最长等待 45s）…\u001b[0m\r\n")
                            .getBytes(StandardCharsets.UTF_8);
                    ui.post(() -> {
                        TerminalView target = views.get(meta.id);
                        if (target != null) target.feed(waitMsg, waitMsg.length);
                    });
                }

                String ptyHelper = new java.io.File(activity.getApplicationInfo().nativeLibraryDir, "libu39pty.so").getAbsolutePath();
                LocalShellSession ls = LocalShellSession.open(
                        meta.kind, cols, rows, suPath, backendLabel, EnvironmentHub.DEBIAN_ROOT_PATH,
                        RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, ptyHelper,
                        new LocalShellSession.Listener() {
                            @Override public void onData(byte[] data, int length) {
                                byte[] copy = Arrays.copyOf(data, length);
                                meta.appendLog(new String(copy, StandardCharsets.UTF_8));
                                ui.post(() -> {
                                    TerminalView target = views.get(meta.id);
                                    if (target != null) target.feed(copy, copy.length);
                                });
                            }
                            @Override public void onClose() {
                                rootController.unregisterActiveSession(meta.id);
                                ui.post(() -> {
                                    mgr.setState(meta.id, TerminalSessionManager.ConnState.DISCONNECTED);
                                    refreshTabStripAndStatus();
                                });
                            }
                        });
                localShells.put(meta.id, ls);
                if (needsRoot) {
                    long now = System.currentTimeMillis();
                    RootManager.RootSnapshot updated = rootController.recordVerifiedSession(
                            selectedBackend, suPath, ls.getVerifiedIdentity(), now);
                    if (updated != null && prefs != null && updated.lastVerifiedAtMs > 0) {
                        prefs.edit().putLong(RootManagerUi.PREF_LAST_VERIFIED_MS, updated.lastVerifiedAtMs).apply();
                    }
                    rootController.registerActiveSession(
                            meta.id, meta.title,
                            meta.kind == TerminalSessionManager.Kind.DEBIAN_CHROOT ? "Debian Chroot" : "Android 宿主 Root",
                            suPath, now,
                            () -> disconnectSessionById(meta.id));
                }
                if (initialCmd != null && !initialCmd.isEmpty()) {
                    ls.write(initialCmd + (ls.isPty() ? "\r" : "\n"));
                }
                final boolean isRealPty = ls.isPty();
                ui.post(() -> {
                    TerminalView target = views.get(meta.id);
                    if (target != null) target.setAutoCrOnLf(!isRealPty);
                    mgr.setState(meta.id, TerminalSessionManager.ConnState.CONNECTED);
                    refreshTabStripAndStatus();
                });
            } catch (LocalShellSession.HandshakeException he) {
                if (needsRoot) {
                    rootController.recordOperationOutcome(
                            selectedBackend, suPath, he.exitCode, he.timedOut,
                            he.permissionDenied, he.rawOutput, "Root终端握手", System.currentTimeMillis());
                }
                String err = "\u001b[31m[Root 握手未通过] " + he.getMessage() + "\u001b[0m\r\n";
                byte[] eb = err.getBytes(StandardCharsets.UTF_8);
                meta.appendLog(err);
                ui.post(() -> {
                    TerminalView target = views.get(meta.id);
                    if (target != null) target.feed(eb, eb.length);
                    mgr.setState(meta.id, TerminalSessionManager.ConnState.FAILED);
                    refreshTabStripAndStatus();
                });
            } catch (IOException e) {
                String err = "\u001b[31m[打开失败] " + e.getMessage() + "\u001b[0m\r\n";
                byte[] eb = err.getBytes(StandardCharsets.UTF_8);
                meta.appendLog(err);
                ui.post(() -> {
                    TerminalView target = views.get(meta.id);
                    if (target != null) target.feed(eb, eb.length);
                    mgr.setState(meta.id, TerminalSessionManager.ConnState.FAILED);
                    refreshTabStripAndStatus();
                });
            }
        });
    }

    private void sendRawToActive(String raw) {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) {
            Toast.makeText(activity, "当前无活动终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        sendRawToSession(active.id, raw);
    }

    private void sendRawToSession(int id, String raw) {
        if (raw == null || raw.isEmpty()) return;
        PtyClient.PtySession ps = ptys.get(id);
        if (ps != null && !ps.isClosed()) {
            bg.execute(() -> ps.write(raw));
            return;
        }
        LocalShellSession ls = localShells.get(id);
        if (ls != null && !ls.isClosed()) {
            if (ls.isPty()) {
                // Real kernel PTY handles echo, Tab completion, Backspace, Ctrl+C, and arrow history natively.
                bg.execute(() -> ls.write(raw));
            } else {
                // Fallback pipe mode when libu39pty.so is unavailable
                String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
                TerminalView tv = views.get(id);
                if (tv != null && !"\u007f".equals(normalized) && !"\u0003".equals(normalized)) {
                    String echo = normalized.replace("\n", "\r\n");
                    byte[] eb = echo.getBytes(StandardCharsets.UTF_8);
                    tv.feed(eb, eb.length);
                }
                bg.execute(() -> ls.write(normalized));
            }
            return;
        }
        Toast.makeText(activity, "当前终端标签未连接，请点击「重连」", Toast.LENGTH_SHORT).show();
    }

    private void toggleCommandInputRow() {
        if (inputRow == null) return;
        boolean show = inputRow.getVisibility() != View.VISIBLE;
        inputRow.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && cmdInput != null) {
            cmdInput.requestFocus();
        }
    }

    private void showTerminalOverflowMenu() {
        boolean inputVisible = inputRow != null && inputRow.getVisibility() == View.VISIBLE;
        String[] items = {
                "重命名当前标签",
                "重连当前会话",
                "断开当前会话",
                "关闭当前标签",
                "清屏",
                "复制屏幕 / 会话日志",
                "粘贴剪贴板",
                "终端配色方案",
                "字号放大 (A+)",
                "字号缩小 (A-)",
                "Termux 联动",
                inputVisible ? "隐藏底部命令输入条" : "展开底部命令输入条",
                "命令历史与常用命令"
        };
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("终端操作")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: showRenameActiveDialog(); break;
                        case 1: reconnectActive(); break;
                        case 2: disconnectActive(); break;
                        case 3: closeActiveTab(); break;
                        case 4:
                            TerminalView tv = activeTerminalView();
                            if (tv != null) tv.clearAll();
                            break;
                        case 5: showCopyAndLogMenu(); break;
                        case 6: pasteClipboardToActive(); break;
                        case 7: showColorSchemeDialog(); break;
                        case 8: adjustFontSize(1.5f); break;
                        case 9: adjustFontSize(-1.5f); break;
                        case 10: showTermuxLinkDialog(); break;
                        case 11: toggleCommandInputRow(); break;
                        case 12: showCommandHistoryDialog(); break;
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showTermuxLinkDialog() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        RootManager.RootSnapshot cur = rootController.getCurrent();
        String suBin = (cur != null && cur.suBinary != null && !cur.suBinary.isEmpty())
                ? cur.suBinary : "/system/bin/phh-su";
        String targetLabel;
        String cmd;
        if (active != null && active.kind == TerminalSessionManager.Kind.DEBIAN_CHROOT) {
            targetLabel = "Debian 13 Chroot";
            cmd = suBin + " -c '/system/bin/sh " + EnvironmentHub.DEBIAN_CTL_PATH + " run deb13'";
        } else if (active != null && active.kind == TerminalSessionManager.Kind.ANDROID_ROOT) {
            targetLabel = "Android 宿主 Root";
            cmd = suBin;
        } else if (active != null && active.kind == TerminalSessionManager.Kind.ANDROID_SHELL) {
            targetLabel = "Android 普通 Shell";
            cmd = "/system/bin/sh";
        } else {
            targetLabel = "UML Alpine（可经 Termux 操作宿主或 Debian）";
            cmd = suBin + " -c '/system/bin/sh " + EnvironmentHub.DEBIAN_CTL_PATH + " status deb13'";
        }

        android.content.Intent launchIntent = activity.getPackageManager()
                .getLaunchIntentForPackage(EnvironmentHub.PKG_TERMUX);
        boolean termuxInstalled = launchIntent != null;
        String msg = "当前会话对应命令（" + targetLabel + "）：\n\n" + cmd + "\n\n"
                + (termuxInstalled
                ? "已检测到 Termux（com.termux）。点击「复制并打开 Termux」将自动复制命令并拉起 Termux，粘贴回车即可直接获得完整真 PTY 终端体验。"
                : "当前平板未检测到 Termux（com.termux）。你也可以复制命令，或直接点击本页终端区使用已升级的软键盘直接输入。");

        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("Termux 终端联动")
                .setMessage(msg)
                .setNeutralButton("仅复制命令", (d, w) -> {
                    copyToClipboard("u39-termux-cmd", cmd);
                    Toast.makeText(activity, "已复制命令到剪贴板", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null);
        if (termuxInstalled) {
            b.setPositiveButton("复制并打开 Termux", (d, w) -> {
                copyToClipboard("u39-termux-cmd", cmd);
                try {
                    activity.startActivity(launchIntent);
                    Toast.makeText(activity, "已复制命令并拉起 Termux，长按粘贴执行", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(activity, "无法打开 Termux：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }
        b.show();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }

    private TerminalView activeTerminalView() {
        TerminalSessionManager.SessionMeta m = mgr.activeSession();
        return m == null ? null : views.get(m.id);
    }

    private void refreshTabStripAndStatus() {
        if (tabBar == null) return;
        tabBar.removeAllViews();
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
            boolean isAct = active != null && active.id == m.id;
            String dot = m.state == TerminalSessionManager.ConnState.CONNECTED ? "● "
                    : (m.state == TerminalSessionManager.ConnState.CONNECTING ? "◐ " : "○ ");
            Button tb = createFlatTermKey(dot + m.title, false);
            tb.setTextColor(isAct ? 0xfff0f6fc : 0xff8b949e);
            tb.setBackground(UiKit.roundBg(isAct ? 0xff1c2128 : 0xff0d1117, UiKit.dp(activity, 4),
                    isAct ? 0xff388bfd : 0xff21262d, UiKit.dp(activity, 1)));
            tb.setOnClickListener(v -> showSession(m.id));
            tb.setOnLongClickListener(v -> { showRenameDialog(m); return true; });
            tabBar.addView(tb, UiKit.gapEnd(activity, 4));
        }
        Button addTabBtn = createFlatTermKey("+", true);
        addTabBtn.setContentDescription("新建终端");
        addTabBtn.setOnClickListener(v -> showNewTerminalDialog());
        tabBar.addView(addTabBtn);

        if (statusBadge != null) {
            if (active == null) {
                statusBadge.setText("无会话");
                statusBadge.setTextColor(0xff8b949e);
            } else {
                LocalShellSession ls = localShells.get(active.id);
                boolean ptyActive = TerminalSessionManager.requiresUml(active.kind) || (ls != null && ls.isPty());
                String tag = TerminalSessionManager.stateLabel(active.state)
                        + (active.state == TerminalSessionManager.ConnState.CONNECTED && ptyActive ? " · PTY" : "");
                statusBadge.setText(tag);
                statusBadge.setTextColor(active.state == TerminalSessionManager.ConnState.CONNECTED ? 0xff7ee787
                        : (active.state == TerminalSessionManager.ConnState.FAILED ? 0xfff85149 : 0xff8b949e));
            }
        }
    }

    private void showCopyAndLogMenu() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        TerminalView tv = activeTerminalView();
        if (active == null || tv == null) return;
        String[] opts = {
                "复制当前屏幕全部内容",
                "按行选中并复制文本",
                "查看/复制有界会话日志（上限 64 KiB，已脱敏）",
                "清空当前会话日志缓冲"
        };
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("文本复制与会话日志 · " + active.title)
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        copyToClipboard("u39-term", tv.getVisibleText(), "已复制当前屏幕内容");
                    } else if (which == 1) {
                        showLineSelectCopyDialog(tv);
                    } else if (which == 2) {
                        showSessionLogDialog(active);
                    } else if (which == 3) {
                        active.clearLog();
                        Toast.makeText(activity, "已清空当前标签的会话日志缓冲", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showLineSelectCopyDialog(TerminalView tv) {
        List<String> lines = tv.getVisibleLines();
        List<String> nonEmpty = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            if (!l.isEmpty()) nonEmpty.add((i + 1) + ": " + l);
        }
        if (nonEmpty.isEmpty()) {
            Toast.makeText(activity, "当前屏幕无可选文本", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = nonEmpty.toArray(new String[0]);
        boolean[] checked = new boolean[items.length];
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("勾选要复制的终端行")
                .setMultiChoiceItems(items, checked, (d, idx, isChecked) -> checked[idx] = isChecked)
                .setPositiveButton("复制所选行", (d, w) -> {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < items.length; i++) {
                        if (!checked[i]) continue;
                        int colon = items[i].indexOf(": ");
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(colon >= 0 ? items[i].substring(colon + 2) : items[i]);
                    }
                    if (sb.length() == 0) {
                        Toast.makeText(activity, "未勾选任何行", Toast.LENGTH_SHORT).show();
                    } else {
                        copyToClipboard("u39-term-lines", sb.toString(), "已复制所选终端文本");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSessionLogDialog(TerminalSessionManager.SessionMeta meta) {
        String log = meta.getBoundedLog();
        if (log.isEmpty()) log = "（当前会话尚无输出日志）";
        ScrollView sv = new ScrollView(activity);
        TextView tv = new TextView(activity);
        tv.setText(log);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTextIsSelectable(true);
        int pad = UiKit.dp(activity, 14);
        tv.setPadding(pad, pad, pad, pad);
        sv.addView(tv);
        final String toCopy = log;
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("会话日志 · " + meta.title + " (" + meta.getLogLength() + " / " + TerminalSessionManager.MAX_LOG_CHARS + " 字符)")
                .setView(sv)
                .setPositiveButton("复制日志", (d, w) -> copyToClipboard("u39-term-log", toCopy, "已复制脱敏会话日志"))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void copyToClipboard(String label, String text, String toastMsg) {
        ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(activity, toastMsg, Toast.LENGTH_SHORT).show();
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
        if (text.contains("\n") || text.contains("\r")) {
            String[] lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
            String preview = text.length() > 300 ? text.substring(0, 300) + "\n…（共 " + text.length() + " 字符）" : text;
            new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                    .setTitle("确认多行粘贴（" + lines.length + " 行）")
                    .setMessage(preview)
                    .setPositiveButton("粘贴执行", (d, w) -> {
                        sendRawToActive(text);
                        Toast.makeText(activity, "已粘贴 " + lines.length + " 行到终端", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        sendRawToActive(text);
        Toast.makeText(activity, "已粘贴 " + text.length() + " 字符到终端", Toast.LENGTH_SHORT).show();
    }

    private void showColorSchemeDialog() {
        TerminalSessionManager.ColorScheme[] schemes = TerminalSessionManager.ColorScheme.values();
        String[] labels = new String[schemes.length];
        int checked = 0;
        for (int i = 0; i < schemes.length; i++) {
            labels[i] = schemes[i].label;
            if (schemes[i] == currentScheme) checked = i;
        }
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("选择终端配色方案")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    currentScheme = schemes[which];
                    for (TerminalView tv : views.values()) {
                        tv.setColorScheme(currentScheme);
                    }
                    Toast.makeText(activity, "已切换配色：" + currentScheme.label, Toast.LENGTH_SHORT).show();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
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
        while (cmdHistory.size() > 30) cmdHistory.remove(cmdHistory.size() - 1);
    }

    private void showCommandHistoryDialog() {
        List<String> items = new ArrayList<>();
        for (String h : cmdHistory) items.add("[历史] " + h);
        String[] presets = {
                "source /persist/dev/profile.sh && env | grep persist",
                "docker ps -a --format 'table {{.Names}}\\t{{.Status}}\\t{{.Ports}}'",
                "podman ps -a",
                "docker stats --no-stream",
                "df -h /persist && free -m",
                "uname -a && cat /etc/os-release",
                "top",
                "ls -la /persist/apps /persist/workspaces"
        };
        for (String pr : presets) items.add("[常用] " + pr);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("终端命令历史与快捷命令")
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
