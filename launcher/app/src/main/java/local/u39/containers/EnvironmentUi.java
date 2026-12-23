package local.u39.containers;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Process;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * 1.7 (1.6 completion): Cross-environment unified entry UI page.
 * Displays real identity, real path, live access state, and recoverable guidance for
 * UML Alpine Linux, Debian Chroot, and Android Host / Root.
 */
final class EnvironmentUi {
    interface HostCallbacks {
        void onOpenUmlTerminal();
        void onOpenDebianTerminal();
        void onToggleUmlEngine();
        void onOpenRootManager();
    }

    private final Activity act;
    private final ThemePalette p;
    private final GuestFiles files;
    private final SharedPreferences prefs;
    private final ExecutorService bg;
    private final Handler ui;
    private final RootManager.StateController rootController;
    private final HostCallbacks callbacks;

    private TextView lastCheckTv;
    private LinearLayout cardsContainer;
    private TextView diagOutputTv;
    private volatile boolean debianActionBusy = false;
    private String debianBusyLabel = "";

    EnvironmentUi(Activity act, ThemePalette p, GuestFiles files, SharedPreferences prefs,
                  ExecutorService bg, Handler ui, RootManager.StateController rootController,
                  HostCallbacks callbacks) {
        this.act = act;
        this.p = p;
        this.files = files;
        this.prefs = prefs;
        this.bg = bg;
        this.ui = ui;
        this.rootController = rootController != null ? rootController : new RootManager.StateController();
        this.callbacks = callbacks;
        long savedTs = prefs != null ? prefs.getLong(RootManagerUi.PREF_LAST_VERIFIED_MS, 0L) : 0L;
        if (savedTs > 0 && this.rootController.getPersistedLastVerifiedAtMs() == 0L) {
            this.rootController.loadPersistedLastVerified(savedTs);
        }
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(act);
        page.setOrientation(LinearLayout.VERTICAL);

        // Header bar
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 14), UiKit.dp(act, 20), UiKit.dp(act, 12));

        LinearLayout titleCol = new LinearLayout(act);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(act, "跨环境统一入口（UML / Debian / Android）", 18, p.FG, true));
        lastCheckTv = UiKit.text(act, "严格区分三套环境身份与路径 · 默认免 Root 只读探测", 12, p.MUTED, false);
        titleCol.addView(lastCheckTv, UiKit.gapTop(act, 2));
        bar.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button refreshBtn = UiKit.button(act, p, "刷新探测", UiKit.BtnStyle.SECONDARY, true);
        refreshBtn.setOnClickListener(v -> refreshAll(false));
        bar.addView(refreshBtn);
        page.addView(bar);
        page.addView(UiKit.divider(act, p, false));

        ScrollView scroll = new ScrollView(act);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 14), UiKit.dp(act, 20), UiKit.dp(act, 24));

        cardsContainer = new LinearLayout(act);
        cardsContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(cardsContainer);

        // Live diagnostic output card
        LinearLayout diagCard = UiKit.panel(act, p);
        diagCard.addView(UiKit.text(act, "最近一次环境探测 / 自检输出（只读）", 14, p.FG, true));
        diagOutputTv = UiKit.mono(act, "尚未执行按需自检或 Root 探测；默认仅使用普通应用 UID 只读展示。", 11, p.MUTED);
        diagOutputTv.setTextIsSelectable(true);
        diagOutputTv.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
        diagOutputTv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(act, 6), p.EDGE, UiKit.dp(act, 1)));
        diagCard.addView(diagOutputTv, UiKit.gapTop(act, 8));
        body.addView(diagCard, UiKit.gapTop(act, 12));

        // Security boundary explanation
        LinearLayout secCard = UiKit.panel(act, p);
        secCard.addView(UiKit.text(act, "身份隔离与安全边界", 14, p.FG, true));
        secCard.addView(UiKit.text(act,
                "1. UML Alpine 始终由 Android 普通应用 UID 启动，客体内部 root 仅在虚拟机内有效，与 Android Root 完全隔离。\n"
                        + "2. Debian Chroot（/data/local/linux/deb13）与 Termux 原样保留，仅在用户主动点击时执行只读探测或跳转。\n"
                        + "3. 任何权限拒绝（Permission denied）均自动回退并给出恢复路径，绝不静默提权、不修改 SELinux 或宿主内核。",
                12, p.MUTED, false), UiKit.gapTop(act, 6));
        body.addView(secCard, UiKit.gapTop(act, 12));

        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    void refreshAll(boolean allowRootForDebian) {
        final long seq = rootController.nextRequestSeq();
        if (lastCheckTv != null) {
            lastCheckTv.setText(allowRootForDebian ? "正在执行按需 Root 只读探测 Debian 状态…" : "正在刷新三套环境只读状态…");
        }
        bg.execute(() -> {
            long now = System.currentTimeMillis();
            RootManager.ManagerChecker mgrChecker = RootManagerUi.createManagerChecker(act);
            RootManager.RootSnapshot freshRoot = RootManager.inspectReadOnly(
                    RootManager.DEFAULT_CANDIDATES, RootManager.DEFAULT_PATH_CHECKER,
                    EnvironmentHub.DEFAULT_RUNNER, rootController.getPreferredBackend(), mgrChecker, now);
            boolean applied = rootController.applyReadOnly(seq, freshRoot, now);
            RootManager.RootSnapshot rootSnap = rootController.getCurrent();
            if (rootSnap == null) rootSnap = freshRoot;
            String suBinary = rootSnap.suBinary;
            boolean hasDebMgr = isPackageInstalled(EnvironmentHub.PKG_DEBIAN_MANAGER);
            boolean hasTermux = isPackageInstalled(EnvironmentHub.PKG_TERMUX);
            int cpus = prefs.getInt("vm_cpus", 2);
            int memMb = prefs.getInt("vm_mem_mb", 512);
            String appUid = "uid=" + Process.myUid();

            long diskLen = files.disk().length();
            EnvironmentHub.EnvSnapshot uml = EnvironmentHub.probeUml(
                    files.home, diskLen, GuestService.running, GuestService.ready,
                    GuestService.canSend(), cpus, memMb, appUid, now);
            long debTimeout = (rootSnap.verifiedInCurrentSession && rootSnap.lifecycleState == RootManager.AuthLifecycleState.VERIFIED)
                    ? RootManager.COMMAND_TIMEOUT_MS : RootManager.INTERACTIVE_AUTH_TIMEOUT_MS;
            EnvironmentHub.EnvSnapshot deb = EnvironmentHub.probeDebian(
                    allowRootForDebian, suBinary, hasDebMgr, EnvironmentHub.DEFAULT_RUNNER,
                    debTimeout, rootController, now);
            if (allowRootForDebian && rootController.getCurrent() != null) {
                rootSnap = rootController.getCurrent();
            }
            EnvironmentHub.EnvSnapshot android = EnvironmentHub.probeAndroid(
                    files.home, suBinary, hasDebMgr, hasTermux, EnvironmentHub.DEFAULT_RUNNER, now);

            final RootManager.RootSnapshot finalRootSnap = rootSnap;
            final EnvironmentHub.HostMemorySnapshot hostMem = EnvironmentHub.readHostMemory();
            ui.post(() -> {
                if (applied || allowRootForDebian) {
                    renderSnapshots(uml, deb, android, finalRootSnap, hostMem, suBinary, hasDebMgr, hasTermux, allowRootForDebian);
                }
            });
        });
    }

    private void renderSnapshots(EnvironmentHub.EnvSnapshot uml, EnvironmentHub.EnvSnapshot deb,
                                 EnvironmentHub.EnvSnapshot android, RootManager.RootSnapshot rootSnap,
                                 EnvironmentHub.HostMemorySnapshot hostMem,
                                 String suBinary, boolean hasDebMgr, boolean hasTermux, boolean rootProbed) {
        if (cardsContainer == null) return;
        cardsContainer.removeAllViews();
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(uml.checkedAtMs));
        if (lastCheckTv != null) {
            String memStr = (hostMem != null && hostMem.totalKb > 0) ? (" · " + hostMem.formatSummary()) : "";
            lastCheckTv.setText("最近探测：" + ts + memStr + " · SELinux 保持原状");
        }

        if (rootSnap != null && rootSnap.adbSecureRisk) {
            TextView warnBanner = UiKit.text(act, RootManager.formatAdbWarning(rootSnap), 12, p.WARN, true);
            warnBanner.setPadding(UiKit.dp(act, 12), UiKit.dp(act, 9), UiKit.dp(act, 12), UiKit.dp(act, 9));
            warnBanner.setBackground(UiKit.roundBg(UiKit.withAlpha(p.WARN, p.dark ? 36 : 22),
                    UiKit.dp(act, 8), UiKit.withAlpha(p.WARN, 120), UiKit.dp(act, 1)));
            cardsContainer.addView(warnBanner);
            cardsContainer.addView(buildRootManagerCard(rootSnap), UiKit.gapTop(act, 10));
            cardsContainer.addView(buildEnvCard(uml, suBinary, hasDebMgr, hasTermux), UiKit.gapTop(act, 10));
        } else if (rootSnap != null) {
            cardsContainer.addView(buildRootManagerCard(rootSnap));
            cardsContainer.addView(buildEnvCard(uml, suBinary, hasDebMgr, hasTermux), UiKit.gapTop(act, 10));
        } else {
            cardsContainer.addView(buildEnvCard(uml, suBinary, hasDebMgr, hasTermux));
        }
        cardsContainer.addView(buildEnvCard(deb, suBinary, hasDebMgr, hasTermux), UiKit.gapTop(act, 10));
        cardsContainer.addView(buildEnvCard(android, suBinary, hasDebMgr, hasTermux), UiKit.gapTop(act, 10));

        if (rootProbed && diagOutputTv != null) {
            diagOutputTv.setText("[Debian 按需 Root 探测 @ " + ts + "]\n状态：" + deb.state.label
                    + " — " + deb.statusText + "\n" + deb.detail
                    + (deb.recoveryHint.isEmpty() ? "" : "\n建议：" + deb.recoveryHint));
        }
    }

    private View buildRootManagerCard(RootManager.RootSnapshot snap) {
        LinearLayout card = UiKit.panel(act, p);
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        int statusColor = rootLifecycleColor(snap.lifecycleState);
        head.addView(UiKit.dot(act, statusColor, 9, 8));
        head.addView(UiKit.text(act, "RootManager 多后端管理（" + snap.primaryBackend.label + "）", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiKit.badge(act, snap.lifecycleState.label, statusColor, UiKit.withAlpha(statusColor, p.dark ? 45 : 28)));
        card.addView(head);

        String suText = snap.suBinary != null ? snap.suBinary : "未检测到";
        String daemonText = snap.daemonState.isEmpty() ? "未知" : snap.daemonState;
        String adbText = snap.adbSecure.isEmpty() ? "未知" : (snap.adbSecure + (snap.adbSecureRisk ? "（免授权风险）" : ""));
        card.addView(UiKit.mono(act, "主路径：" + suText + " | sudaemon：" + daemonText + " | ro.adb.secure：" + adbText, 11, p.FG),
                UiKit.gapTop(act, 6));
        if (snap.identity != null && snap.identity.status != RootManager.IdentityStatus.NOT_VERIFIED) {
            card.addView(UiKit.mono(act, "实测身份：" + snap.identity.formatSummary() + " [" + snap.identity.status.label + "]",
                    11, snap.identity.isFullRoot() ? p.ACCENT : p.WARN), UiKit.gapTop(act, 3));
        }
        if (snap.lastVerifiedAtMs > 0) {
            String vts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(snap.lastVerifiedAtMs));
            String vLabel = snap.verifiedInCurrentSession ? "当前已验证于 " + vts : "最近验证成功：" + vts + "（当前会话未验证/已过期）";
            card.addView(UiKit.text(act, vLabel, 11, snap.verifiedInCurrentSession ? p.ACCENT : p.MUTED, false), UiKit.gapTop(act, 2));
        }
        if (!snap.detail.isEmpty()) {
            card.addView(UiKit.text(act, snap.detail, 12, p.MUTED, false), UiKit.gapTop(act, 4));
        }
        if (snap.coexistenceWarning) {
            TextView coexTv = UiKit.text(act, "共存警告：检测到多个不同 Root 后端候选并存（已排除符号链接），可能引发授权冲突。", 12, p.WARN, false);
            coexTv.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 6), UiKit.dp(act, 10), UiKit.dp(act, 6));
            coexTv.setBackground(UiKit.roundBg(UiKit.withAlpha(p.WARN, p.dark ? 28 : 18),
                    UiKit.dp(act, 6), UiKit.withAlpha(p.WARN, 90), UiKit.dp(act, 1)));
            card.addView(coexTv, UiKit.gapTop(act, 6));
        }
        if (!snap.recoveryHint.isEmpty()) {
            card.addView(UiKit.text(act, "说明：" + snap.recoveryHint, 12, p.MUTED, false), UiKit.gapTop(act, 5));
        }

        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        Button verifyBtn = UiKit.button(act, p, "显式验证 Root UID", UiKit.BtnStyle.SECONDARY, true);
        verifyBtn.setOnClickListener(v -> runRootVerifyExplicitAsync(snap));
        actions.addView(verifyBtn, UiKit.gapEnd(act, 8));
        Button openRootMgrBtn = UiKit.button(act, p, "打开 Root 管理页", UiKit.BtnStyle.PRIMARY, true);
        openRootMgrBtn.setOnClickListener(v -> { if (callbacks != null) callbacks.onOpenRootManager(); });
        actions.addView(openRootMgrBtn, UiKit.gapEnd(act, 8));
        Button noteBtn = UiKit.button(act, p, "只读刷新", UiKit.BtnStyle.GHOST, true);
        noteBtn.setOnClickListener(v -> refreshAll(false));
        actions.addView(noteBtn);
        card.addView(actions, UiKit.gapTop(act, 8));
        return card;
    }

    private View buildEnvCard(EnvironmentHub.EnvSnapshot snap, String suBinary,
                              boolean hasDebMgr, boolean hasTermux) {
        LinearLayout card = UiKit.panel(act, p);

        // Title + State badge row
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        int dotColor = stateColor(snap.state);
        head.addView(UiKit.dot(act, dotColor, 9, 8));
        head.addView(UiKit.text(act, snap.title, 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiKit.badge(act, snap.state.label, dotColor, UiKit.withAlpha(dotColor, p.dark ? 45 : 28)));
        card.addView(head);

        card.addView(UiKit.mono(act, "真实身份：" + snap.identity, 11, p.FG), UiKit.gapTop(act, 6));
        card.addView(UiKit.mono(act, "真实路径：" + snap.realPath, 11, p.MUTED), UiKit.gapTop(act, 3));
        card.addView(UiKit.text(act, "当前状态：" + snap.statusText, 12, p.FG, false), UiKit.gapTop(act, 5));
        if (!snap.detail.isEmpty()) {
            card.addView(UiKit.text(act, snap.detail, 12, p.MUTED, false), UiKit.gapTop(act, 3));
        }
        if (!snap.recoveryHint.isEmpty()) {
            int hintColor = (snap.state == EnvironmentHub.AccessState.PERMISSION_DENIED
                    || snap.state == EnvironmentHub.AccessState.ERROR) ? p.WARN : p.MUTED;
            TextView hintTv = UiKit.text(act, "恢复与指引：" + snap.recoveryHint, 12, hintColor, false);
            hintTv.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 6), UiKit.dp(act, 10), UiKit.dp(act, 6));
            hintTv.setBackground(UiKit.roundBg(UiKit.withAlpha(hintColor, p.dark ? 28 : 18),
                    UiKit.dp(act, 6), UiKit.withAlpha(hintColor, 90), UiKit.dp(act, 1)));
            card.addView(hintTv, UiKit.gapTop(act, 6));
        }

        // Action buttons
        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        if (snap.id == EnvironmentHub.EnvId.UML_ALPINE) {
            boolean umlReady = GuestService.running && GuestService.ready && !GuestService.stopping;
            boolean umlBusy = GuestService.starting || GuestService.stopping || GuestService.busy;

            Button termBtn = UiKit.button(act, p, "打开 UML 终端",
                    umlReady ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            setBtnEnabled(termBtn, umlReady);
            termBtn.setOnClickListener(v -> { if (callbacks != null) callbacks.onOpenUmlTerminal(); });
            actions.addView(termBtn, UiKit.gapEnd(act, 8));

            String pwrLabel = umlBusy ? (GuestService.stopping ? "关机中…" : "启动中…")
                    : (GuestService.running ? "关闭 Linux" : "启动 Linux");
            UiKit.BtnStyle pwrStyle = umlBusy ? UiKit.BtnStyle.SECONDARY
                    : (GuestService.running ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.PRIMARY);
            Button pwrBtn = UiKit.button(act, p, pwrLabel, pwrStyle, true);
            setBtnEnabled(pwrBtn, !umlBusy);
            pwrBtn.setOnClickListener(v -> { if (callbacks != null) callbacks.onToggleUmlEngine(); });
            actions.addView(pwrBtn);
        } else if (snap.id == EnvironmentHub.EnvId.DEBIAN_CHROOT) {
            HorizontalScrollView actionScroll = new HorizontalScrollView(act);
            actionScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout debActions = new LinearLayout(act);
            debActions.setOrientation(LinearLayout.HORIZONTAL);
            debActions.setGravity(Gravity.CENTER_VERTICAL);

            boolean hasSu = suBinary != null && !suBinary.trim().isEmpty();
            boolean debRunning = snap.state == EnvironmentHub.AccessState.READY;
            boolean debAbsent = snap.state == EnvironmentHub.AccessState.ABSENT;
            boolean debUnprobed = snap.state == EnvironmentHub.AccessState.PERMISSION_DENIED
                    || snap.state == EnvironmentHub.AccessState.UNKNOWN;
            boolean busy = debianActionBusy;

            Button probeBtn = UiKit.button(act, p, busy ? "探测中…" : "按需 Root 探测状态",
                    debUnprobed ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            setBtnEnabled(probeBtn, !busy);
            probeBtn.setOnClickListener(v -> refreshAll(true));
            debActions.addView(probeBtn, UiKit.gapEnd(act, 6));

            boolean canStart = hasSu && !busy && !debRunning && !debAbsent;
            Button startDebBtn = UiKit.button(act, p,
                    debRunning ? "Debian 运行中" : (busy && !debianBusyLabel.isEmpty() ? debianBusyLabel : "启动 Debian 13"),
                    canStart && !debUnprobed ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            setBtnEnabled(startDebBtn, canStart);
            startDebBtn.setOnClickListener(v -> runDebianActionAsync(EnvironmentHub.DebianAction.START, suBinary));
            debActions.addView(startDebBtn, UiKit.gapEnd(act, 6));

            boolean canStop = hasSu && !busy && debRunning;
            Button stopDebBtn = UiKit.button(act, p, "停止 Debian 13",
                    canStop ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.SECONDARY, true);
            setBtnEnabled(stopDebBtn, canStop);
            stopDebBtn.setOnClickListener(v -> runDebianActionAsync(EnvironmentHub.DebianAction.STOP, suBinary));
            debActions.addView(stopDebBtn, UiKit.gapEnd(act, 6));

            boolean canHealth = hasSu && !busy && !debAbsent;
            Button healthBtn = UiKit.button(act, p, "挂载健康检查", UiKit.BtnStyle.GHOST, true);
            setBtnEnabled(healthBtn, canHealth);
            healthBtn.setOnClickListener(v -> runDebianActionAsync(EnvironmentHub.DebianAction.HEALTH, suBinary));
            debActions.addView(healthBtn, UiKit.gapEnd(act, 6));

            boolean canDebTerm = hasSu && !busy && debRunning;
            Button debTermBtn = UiKit.button(act, p, "进入 Debian 终端",
                    canDebTerm ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            setBtnEnabled(debTermBtn, canDebTerm);
            debTermBtn.setOnClickListener(v -> { if (callbacks != null) callbacks.onOpenDebianTerminal(); });
            debActions.addView(debTermBtn, UiKit.gapEnd(act, 6));

            if (hasDebMgr) {
                Button openDebBtn = UiKit.button(act, p, "打开原 Debian 管理器", UiKit.BtnStyle.GHOST, true);
                openDebBtn.setOnClickListener(v -> launchExternalApp(EnvironmentHub.PKG_DEBIAN_MANAGER, "原 Debian 管理器"));
                debActions.addView(openDebBtn);
            }
            actionScroll.addView(debActions);
            actions.addView(actionScroll, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else if (snap.id == EnvironmentHub.EnvId.ANDROID_HOST) {
            Button diagBtn = UiKit.button(act, p, "宿主只读自检 (免 Root)", UiKit.BtnStyle.SECONDARY, true);
            diagBtn.setOnClickListener(v -> runAndroidDiagAsync());
            actions.addView(diagBtn, UiKit.gapEnd(act, 8));

            Button rootBtn = UiKit.button(act, p, "按需测试 Root 身份", UiKit.BtnStyle.GHOST, true);
            rootBtn.setOnClickListener(v -> runRootCheckAsync(suBinary));
            actions.addView(rootBtn, UiKit.gapEnd(act, 8));

            if (hasTermux) {
                Button termuxBtn = UiKit.button(act, p, "打开 Termux", UiKit.BtnStyle.GHOST, true);
                termuxBtn.setOnClickListener(v -> launchExternalApp(EnvironmentHub.PKG_TERMUX, "Termux"));
                actions.addView(termuxBtn);
            }
        }

        card.addView(actions, UiKit.gapTop(act, 8));
        return card;
    }

    private void setBtnEnabled(Button btn, boolean enabled) {
        if (btn == null) return;
        btn.setEnabled(enabled);
        btn.setAlpha(enabled ? 1.0f : 0.38f);
    }

    private void runDebianActionAsync(EnvironmentHub.DebianAction action, String suBinary) {
        if (debianActionBusy) return;
        debianActionBusy = true;
        debianBusyLabel = action.label + "中…";
        if (diagOutputTv != null) {
            diagOutputTv.setText("[Debian 13] 正在通过 Android Root 执行：" + action.label + "（最长等待 45s 授权）…");
        }
        bg.execute(() -> {
            RootManager.RootSnapshot cur = rootController.getCurrent();
            long timeoutMs = (cur != null && cur.verifiedInCurrentSession
                    && cur.lifecycleState == RootManager.AuthLifecycleState.VERIFIED)
                    ? RootManager.COMMAND_TIMEOUT_MS : RootManager.INTERACTIVE_AUTH_TIMEOUT_MS;
            EnvironmentHub.DebianActionResult res = EnvironmentHub.controlDebian(
                    action, suBinary, EnvironmentHub.DEFAULT_RUNNER, timeoutMs, rootController, System.currentTimeMillis());
            ui.post(() -> {
                debianActionBusy = false;
                debianBusyLabel = "";
                String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                if (diagOutputTv != null) {
                    diagOutputTv.setText("[Debian 13 " + action.label + " @ " + ts + "] "
                            + (res.ok ? "成功" : "未完成") + "\n" + res.summary);
                }
                Toast.makeText(act, action.label + (res.ok ? "：成功" : "：" + res.summary), Toast.LENGTH_SHORT).show();
                refreshAll(res.ok || action == EnvironmentHub.DebianAction.START || action == EnvironmentHub.DebianAction.STOP);
            });
        });
    }

    private void runAndroidDiagAsync() {
        if (diagOutputTv != null) diagOutputTv.setText("正在执行 Android 普通沙箱只读自检…");
        bg.execute(() -> {
            String out = EnvironmentHub.runAndroidSandboxDiag(EnvironmentHub.DEFAULT_RUNNER);
            ui.post(() -> { if (diagOutputTv != null) diagOutputTv.setText(out); });
        });
    }

    private void runRootCheckAsync(String suBinary) {
        RootManager.RootSnapshot base = rootController.getCurrent();
        if (base == null || (base.suBinary == null && suBinary != null)) {
            base = new RootManager.RootSnapshot(
                    RootManager.classifyBackend(suBinary, ""), suBinary,
                    suBinary == null ? java.util.Collections.emptyList() : java.util.Collections.singletonList(suBinary),
                    "", "", false, false,
                    suBinary == null ? RootManager.RootStatus.ABSENT : RootManager.RootStatus.BINARY_FOUND_UNVERIFIED,
                    "", "", "", System.currentTimeMillis());
        }
        runRootVerifyExplicitAsync(base);
    }

    private void runRootVerifyExplicitAsync(RootManager.RootSnapshot base) {
        final long seq = rootController.nextRequestSeq();
        rootController.markAwaitingAuth(seq, System.currentTimeMillis());
        if (diagOutputTv != null) diagOutputTv.setText("正在按需执行严格 Root UID/EUID 身份核验（最长等待 45s，拒绝不自动绕过）…");
        bg.execute(() -> {
            RootManager.ManagerChecker mgrChecker = RootManagerUi.createManagerChecker(act);
            RootManager.RootSnapshot verified = RootManager.verifyExplicit(
                    base, EnvironmentHub.DEFAULT_RUNNER, mgrChecker,
                    RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, System.currentTimeMillis());
            boolean applied = rootController.applyExplicitVerification(seq, verified, System.currentTimeMillis());
            if (applied && verified.lifecycleState == RootManager.AuthLifecycleState.VERIFIED && prefs != null) {
                prefs.edit().putLong(RootManagerUi.PREF_LAST_VERIFIED_MS, verified.lastVerifiedAtMs).apply();
            }
            ui.post(() -> {
                if (applied && diagOutputTv != null) {
                    String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(verified.checkedAtMs));
                    diagOutputTv.setText("[RootManager 显式核验 @ " + ts + "] " + verified.primaryBackend.label
                            + " · " + verified.lifecycleState.label + "\n" + verified.detail
                            + (verified.recoveryHint.isEmpty() ? "" : "\n建议：" + verified.recoveryHint));
                }
                if (applied) refreshAll(false);
            });
        });
    }

    private int rootLifecycleColor(RootManager.AuthLifecycleState state) {
        if (state == null) return p.MUTED;
        switch (state) {
            case VERIFIED: return p.ACCENT;
            case USER_DENIED:
            case POLICY_DENIED:
            case DENIED_UNKNOWN:
            case DENIED:
            case REVOKED:
            case MANAGER_MISSING:
            case MANAGER_UNAVAILABLE:
            case TIMEOUT:
            case DAEMON_STOPPED:
            case SERVICE_UNAVAILABLE:
            case IDENTITY_FAILED:
            case ERROR:
            case STALE:
            case RECENTLY_VERIFIED_STALE: return p.WARN;
            case AUTH_PENDING:
            case AWAITING_AUTH:
            case BACKEND_FOUND:
            case UNCHECKED:
            case NO_SU:
            case ABSENT:
            default: return p.MUTED;
        }
    }

    private boolean isPackageInstalled(String pkg) {
        try {
            act.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private void launchExternalApp(String pkg, String label) {
        Intent i = act.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) {
            Toast.makeText(act, "未找到可启动的 " + label + " (" + pkg + ")", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, "无法打开 " + label + "：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private int stateColor(EnvironmentHub.AccessState state) {
        switch (state) {
            case READY: return p.ACCENT;
            case PERMISSION_DENIED: return p.WARN;
            case ERROR: return p.ERROR;
            case STOPPED:
            case ABSENT:
            default: return p.MUTED;
        }
    }
}
