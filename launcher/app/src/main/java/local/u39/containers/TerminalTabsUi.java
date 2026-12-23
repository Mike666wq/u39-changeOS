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
    private Button toggleInputBarBtn;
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

        // Header Row 1: Title + Status Badge (compact single line)
        LinearLayout headerTop = new LinearLayout(activity);
        headerTop.setOrientation(LinearLayout.HORIZONTAL);
        headerTop.setGravity(Gravity.CENTER_VERTICAL);
        headerTop.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 8), UiKit.dp(activity, 14), UiKit.dp(activity, 4));

        TextView titleTv = UiKit.text(activity, "多会话终端", 16, p.FG, true);
        headerTop.addView(titleTv, UiKit.gapEnd(activity, 10));

        TextView subTv = UiKit.text(activity, "UML / Docker / Podman / SSH / Android / Root / Debian", 11, p.MUTED, false);
        subTv.setSingleLine(true);
        subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headerTop.addView(subTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        statusBadge = UiKit.badge(activity, "未连接", p.MUTED, UiKit.withAlpha(p.EDGE, 140));
        headerTop.addView(statusBadge);
        page.addView(headerTop);

        // Header Row 2: Action Toolbar (scrollable single line)
        HorizontalScrollView actionsScroll = new HorizontalScrollView(activity);
        actionsScroll.setHorizontalScrollBarEnabled(false);
        actionsScroll.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 2), UiKit.dp(activity, 12), UiKit.dp(activity, 6));
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        Button newBtn = UiKit.button(activity, p, "+ 新建终端", UiKit.BtnStyle.PRIMARY, true);
        newBtn.setOnClickListener(v -> showNewTerminalDialog());
        actions.addView(newBtn, UiKit.gapEnd(activity, 4));

        Button renameBtn = UiKit.button(activity, p, "重命名", UiKit.BtnStyle.SECONDARY, true);
        renameBtn.setOnClickListener(v -> showRenameActiveDialog());
        actions.addView(renameBtn, UiKit.gapEnd(activity, 4));

        Button reconnBtn = UiKit.button(activity, p, "重连", UiKit.BtnStyle.SECONDARY, true);
        reconnBtn.setOnClickListener(v -> reconnectActive());
        actions.addView(reconnBtn, UiKit.gapEnd(activity, 4));

        Button discBtn = UiKit.button(activity, p, "断开", UiKit.BtnStyle.SECONDARY, true);
        discBtn.setOnClickListener(v -> disconnectActive());
        actions.addView(discBtn, UiKit.gapEnd(activity, 4));

        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.DANGER, true);
        closeBtn.setOnClickListener(v -> closeActiveTab());
        actions.addView(closeBtn, UiKit.gapEnd(activity, 4));

        Button clrBtn = UiKit.button(activity, p, "清屏", UiKit.BtnStyle.SECONDARY, true);
        clrBtn.setOnClickListener(v -> {
            TerminalView tv = activeTerminalView();
            if (tv != null) tv.clearAll();
        });
        actions.addView(clrBtn, UiKit.gapEnd(activity, 4));

        Button copyBtn = UiKit.button(activity, p, "复制/日志", UiKit.BtnStyle.SECONDARY, true);
        copyBtn.setOnClickListener(v -> showCopyAndLogMenu());
        actions.addView(copyBtn, UiKit.gapEnd(activity, 4));

        Button pasteBtn = UiKit.button(activity, p, "粘贴", UiKit.BtnStyle.SECONDARY, true);
        pasteBtn.setOnClickListener(v -> pasteClipboardToActive());
        actions.addView(pasteBtn, UiKit.gapEnd(activity, 4));

        Button themeBtn = UiKit.button(activity, p, "配色", UiKit.BtnStyle.SECONDARY, true);
        themeBtn.setOnClickListener(v -> showColorSchemeDialog());
        actions.addView(themeBtn, UiKit.gapEnd(activity, 4));

        Button zoomOutBtn = UiKit.button(activity, p, "A-", UiKit.BtnStyle.SECONDARY, true);
        zoomOutBtn.setOnClickListener(v -> adjustFontSize(-1.5f));
        actions.addView(zoomOutBtn, UiKit.gapEnd(activity, 4));

        Button zoomInBtn = UiKit.button(activity, p, "A+", UiKit.BtnStyle.SECONDARY, true);
        zoomInBtn.setOnClickListener(v -> adjustFontSize(1.5f));
        actions.addView(zoomInBtn, UiKit.gapEnd(activity, 4));

        Button kbBtn = UiKit.button(activity, p, "键盘", UiKit.BtnStyle.PRIMARY, true);
        kbBtn.setOnClickListener(v -> {
            TerminalView tv = activeTerminalView();
            if (tv != null) tv.showSoftKeyboard();
        });
        actions.addView(kbBtn, UiKit.gapEnd(activity, 4));

        toggleInputBarBtn = UiKit.button(activity, p, "输入条", UiKit.BtnStyle.SECONDARY, true);
        toggleInputBarBtn.setOnClickListener(v -> toggleCommandInputRow());
        actions.addView(toggleInputBarBtn, UiKit.gapEnd(activity, 4));

        Button termuxBtn = UiKit.button(activity, p, "Termux 联动", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        termuxBtn.setOnClickListener(v -> showTermuxLinkDialog());
        actions.addView(termuxBtn, UiKit.gapEnd(activity, 4));

        Button histBtn = UiKit.button(activity, p, "历史", UiKit.BtnStyle.SECONDARY, true);
        histBtn.setOnClickListener(v -> showCommandHistoryDialog());
        actions.addView(histBtn);

        actionsScroll.addView(actions);
        page.addView(actionsScroll);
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

        // Full v3.3 Soft-key bar: ESC, TAB, CTRL, ALT, SHIFT, arrows, HOME/END/PGUP/PGDN, Ctrl+C/D/Z/L
        HorizontalScrollView barScroll = new HorizontalScrollView(activity);
        barScroll.setBackgroundColor(0xff0b1016);
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 5), UiKit.dp(activity, 8), UiKit.dp(activity, 4));

        addSpecialKeyBtn(bar, "ESC", "ESC");
        addSpecialKeyBtn(bar, "TAB", "TAB");

        ctrlModBtn = UiKit.button(activity, p, "CTRL", UiKit.BtnStyle.SECONDARY, true);
        ctrlModBtn.setOnClickListener(v -> { stickyCtrl = !stickyCtrl; refreshModifierButtons(); });
        bar.addView(ctrlModBtn, UiKit.gapEnd(activity, 5));

        altModBtn = UiKit.button(activity, p, "ALT", UiKit.BtnStyle.SECONDARY, true);
        altModBtn.setOnClickListener(v -> { stickyAlt = !stickyAlt; refreshModifierButtons(); });
        bar.addView(altModBtn, UiKit.gapEnd(activity, 5));

        shiftModBtn = UiKit.button(activity, p, "SHIFT", UiKit.BtnStyle.SECONDARY, true);
        shiftModBtn.setOnClickListener(v -> { stickyShift = !stickyShift; refreshModifierButtons(); });
        bar.addView(shiftModBtn, UiKit.gapEnd(activity, 5));

        addSpecialKeyBtn(bar, "↑", "UP");
        addSpecialKeyBtn(bar, "↓", "DOWN");
        addSpecialKeyBtn(bar, "←", "LEFT");
        addSpecialKeyBtn(bar, "→", "RIGHT");
        addSpecialKeyBtn(bar, "HOME", "HOME");
        addSpecialKeyBtn(bar, "END", "END");
        addSpecialKeyBtn(bar, "PGUP", "PGUP");
        addSpecialKeyBtn(bar, "PGDN", "PGDN");
        addSpecialKeyBtn(bar, "Ctrl+C", "CTRL_C");
        addSpecialKeyBtn(bar, "Ctrl+D", "CTRL_D");
        addSpecialKeyBtn(bar, "Ctrl+Z", "CTRL_Z");
        addSpecialKeyBtn(bar, "Ctrl+L", "CTRL_L");

        barScroll.addView(bar);
        page.addView(barScroll);

        // Interactive command input bar (collapsed by default so terminal canvas gets full height; tap canvas to type!)
        inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundColor(0xff101820);
        inputRow.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 6), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        inputRow.setVisibility(View.GONE);

        Button prevHistBtn = UiKit.button(activity, p, "▲", UiKit.BtnStyle.SECONDARY, true);
        prevHistBtn.setOnClickListener(v -> stepHistory(1));
        inputRow.addView(prevHistBtn, UiKit.gapEnd(activity, 4));

        Button nextHistBtn = UiKit.button(activity, p, "▼", UiKit.BtnStyle.SECONDARY, true);
        nextHistBtn.setOnClickListener(v -> stepHistory(-1));
        inputRow.addView(nextHistBtn, UiKit.gapEnd(activity, 6));

        cmdInput = new EditText(activity);
        cmdInput.setHint("$ 输入命令回车执行（点击终端区可直接用蓝牙/USB键盘打字）…");
        cmdInput.setTextColor(p.terminalText);
        cmdInput.setHintTextColor(p.terminalHint);
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cmdInput.setSingleLine(true);
        cmdInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        cmdInput.setBackground(UiKit.roundBg(0xff161f29, UiKit.dp(activity, 6), 0xff30363d, UiKit.dp(activity, 1)));
        cmdInput.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));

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
            sendRawToActive(cmd + "\n");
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

        Button sendBtn = UiKit.button(activity, p, "发送", UiKit.BtnStyle.PRIMARY, true);
        sendBtn.setOnClickListener(v -> sendInput.run());
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sendLp.leftMargin = UiKit.dp(activity, 8);
        inputRow.addView(sendBtn, sendLp);

        page.addView(inputRow);
        return page;
    }

    private void addSpecialKeyBtn(LinearLayout bar, String label, String keyName) {
        Button kb = UiKit.button(activity, p, label, UiKit.BtnStyle.SECONDARY, true);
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
        bar.addView(kb, UiKit.gapEnd(activity, 5));
    }

    private void refreshModifierButtons() {
        applyModStyle(ctrlModBtn, stickyCtrl);
        applyModStyle(altModBtn, stickyAlt);
        applyModStyle(shiftModBtn, stickyShift);
    }

    private void applyModStyle(Button btn, boolean active) {
        if (btn == null) return;
        btn.setTextColor(active ? 0xffffffff : p.FG);
        btn.setBackground(UiKit.roundBg(active ? p.ACCENT : p.CARD, UiKit.dp(activity, 6),
                active ? p.ACCENT : p.EDGE, UiKit.dp(activity, 1)));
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
        tv.setAutoCrOnLf(!TerminalSessionManager.requiresUml(m.kind));
        tv.setSizeListener((c, r) -> {
            PtyClient.PtySession s = ptys.get(m.id);
            if (s != null && !s.isClosed()) bg.execute(() -> s.resize(c, r));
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

                LocalShellSession ls = LocalShellSession.open(
                        meta.kind, cols, rows, suPath, backendLabel, EnvironmentHub.DEBIAN_ROOT_PATH,
                        RootManager.INTERACTIVE_AUTH_TIMEOUT_MS,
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
                    ls.write(initialCmd + "\n");
                }
                ui.post(() -> {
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
            // Pipe-based local shell expects '\n' and does not echo typed characters; normalize & echo cleanly.
            String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
            TerminalView tv = views.get(id);
            if (tv != null && !"\u007f".equals(normalized) && !"\u0003".equals(normalized)) {
                String echo = normalized.replace("\n", "\r\n");
                byte[] eb = echo.getBytes(StandardCharsets.UTF_8);
                tv.feed(eb, eb.length);
            }
            bg.execute(() -> ls.write(normalized));
            return;
        }
        Toast.makeText(activity, "当前终端标签未连接，请点击「重连」", Toast.LENGTH_SHORT).show();
    }

    private void toggleCommandInputRow() {
        if (inputRow == null) return;
        boolean show = inputRow.getVisibility() != View.VISIBLE;
        inputRow.setVisibility(show ? View.VISIBLE : View.GONE);
        if (toggleInputBarBtn != null) {
            toggleInputBarBtn.setText(show ? "隐藏输入条" : "输入条");
        }
        if (show && cmdInput != null) {
            cmdInput.requestFocus();
        }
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
            Button tb = UiKit.button(activity, p, dot + m.title,
                    isAct ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            tb.setOnClickListener(v -> showSession(m.id));
            tb.setOnLongClickListener(v -> { showRenameDialog(m); return true; });
            tabBar.addView(tb, UiKit.gapEnd(activity, 6));
        }
        if (statusBadge != null) {
            if (active == null) {
                statusBadge.setText("无会话");
                statusBadge.setTextColor(p.MUTED);
            } else {
                String tag = TerminalSessionManager.kindLabel(active.kind)
                        + " · " + TerminalSessionManager.stateLabel(active.state);
                statusBadge.setText(tag);
                statusBadge.setTextColor(active.state == TerminalSessionManager.ConnState.CONNECTED ? p.ACCENT
                        : (active.state == TerminalSessionManager.ConnState.FAILED ? p.ERROR : p.MUTED));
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
