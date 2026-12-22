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
        void onToggleUmlEngine();
    }

    private final Activity act;
    private final ThemePalette p;
    private final GuestFiles files;
    private final SharedPreferences prefs;
    private final ExecutorService bg;
    private final Handler ui;
    private final HostCallbacks callbacks;

    private TextView lastCheckTv;
    private LinearLayout cardsContainer;
    private TextView diagOutputTv;
    private volatile boolean probing;

    EnvironmentUi(Activity act, ThemePalette p, GuestFiles files, SharedPreferences prefs,
                  ExecutorService bg, Handler ui, HostCallbacks callbacks) {
        this.act = act;
        this.p = p;
        this.files = files;
        this.prefs = prefs;
        this.bg = bg;
        this.ui = ui;
        this.callbacks = callbacks;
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
        if (probing) return;
        probing = true;
        if (lastCheckTv != null) {
            lastCheckTv.setText(allowRootForDebian ? "正在执行按需 Root 只读探测 Debian 状态…" : "正在刷新三套环境只读状态…");
        }
        bg.execute(() -> {
            long now = System.currentTimeMillis();
            String suBinary = EnvironmentHub.detectSuBinary(EnvironmentHub.DEFAULT_SU_CANDIDATES);
            boolean hasDebMgr = isPackageInstalled(EnvironmentHub.PKG_DEBIAN_MANAGER);
            boolean hasTermux = isPackageInstalled(EnvironmentHub.PKG_TERMUX);
            int cpus = prefs.getInt("vm_cpus", 2);
            int memMb = prefs.getInt("vm_mem_mb", 512);
            String appUid = "uid=" + Process.myUid();

            long diskLen = new java.io.File(files.home, "data.img").length();
            EnvironmentHub.EnvSnapshot uml = EnvironmentHub.probeUml(
                    files.home, diskLen, GuestService.running, GuestService.ready,
                    GuestService.canSend(), cpus, memMb, appUid, now);
            EnvironmentHub.EnvSnapshot deb = EnvironmentHub.probeDebian(
                    allowRootForDebian, suBinary, hasDebMgr, EnvironmentHub.DEFAULT_RUNNER, now);
            EnvironmentHub.EnvSnapshot android = EnvironmentHub.probeAndroid(
                    files.home, suBinary, hasDebMgr, hasTermux, EnvironmentHub.DEFAULT_RUNNER, now);

            ui.post(() -> {
                probing = false;
                renderSnapshots(uml, deb, android, suBinary, hasDebMgr, hasTermux, allowRootForDebian);
            });
        });
    }

    private void renderSnapshots(EnvironmentHub.EnvSnapshot uml, EnvironmentHub.EnvSnapshot deb,
                                 EnvironmentHub.EnvSnapshot android, String suBinary,
                                 boolean hasDebMgr, boolean hasTermux, boolean rootProbed) {
        if (cardsContainer == null) return;
        cardsContainer.removeAllViews();
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(uml.checkedAtMs));
        if (lastCheckTv != null) {
            lastCheckTv.setText("最近探测：" + ts + " · 三套环境身份独立 · SELinux 保持原状");
        }

        cardsContainer.addView(buildEnvCard(uml, suBinary, hasDebMgr, hasTermux));
        cardsContainer.addView(buildEnvCard(deb, suBinary, hasDebMgr, hasTermux), UiKit.gapTop(act, 10));
        cardsContainer.addView(buildEnvCard(android, suBinary, hasDebMgr, hasTermux), UiKit.gapTop(act, 10));

        if (rootProbed && diagOutputTv != null) {
            diagOutputTv.setText("[Debian 按需 Root 探测 @ " + ts + "]\n状态：" + deb.state.label
                    + " — " + deb.statusText + "\n" + deb.detail
                    + (deb.recoveryHint.isEmpty() ? "" : "\n建议：" + deb.recoveryHint));
        }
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
            Button termBtn = UiKit.button(act, p, "打开 UML 终端", UiKit.BtnStyle.PRIMARY, true);
            termBtn.setOnClickListener(v -> { if (callbacks != null) callbacks.onOpenUmlTerminal(); });
            actions.addView(termBtn, UiKit.gapEnd(act, 8));

            Button pwrBtn = UiKit.button(act, p, GuestService.running ? "关闭 Linux" : "启动 Linux",
                    UiKit.BtnStyle.SECONDARY, true);
            pwrBtn.setOnClickListener(v -> { if (callbacks != null) callbacks.onToggleUmlEngine(); });
            actions.addView(pwrBtn);
        } else if (snap.id == EnvironmentHub.EnvId.DEBIAN_CHROOT) {
            Button probeBtn = UiKit.button(act, p, "按需 Root 探测状态", UiKit.BtnStyle.SECONDARY, true);
            probeBtn.setOnClickListener(v -> refreshAll(true));
            actions.addView(probeBtn, UiKit.gapEnd(act, 8));

            Button openDebBtn = UiKit.button(act, p,
                    hasDebMgr ? "打开原 Debian 管理器" : "原 Debian 管理器未安装",
                    UiKit.BtnStyle.GHOST, true);
            openDebBtn.setEnabled(hasDebMgr);
            openDebBtn.setOnClickListener(v -> launchExternalApp(EnvironmentHub.PKG_DEBIAN_MANAGER, "原 Debian 管理器"));
            actions.addView(openDebBtn);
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

    private void runAndroidDiagAsync() {
        if (diagOutputTv != null) diagOutputTv.setText("正在执行 Android 普通沙箱只读自检…");
        bg.execute(() -> {
            String out = EnvironmentHub.runAndroidSandboxDiag(EnvironmentHub.DEFAULT_RUNNER);
            ui.post(() -> { if (diagOutputTv != null) diagOutputTv.setText(out); });
        });
    }

    private void runRootCheckAsync(String suBinary) {
        if (diagOutputTv != null) diagOutputTv.setText("正在按需执行只读 Root 身份核验（拒绝授权将自动回退）…");
        bg.execute(() -> {
            String out = EnvironmentHub.probeAndroidRootExplicit(suBinary, EnvironmentHub.DEFAULT_RUNNER);
            ui.post(() -> { if (diagOutputTv != null) diagOutputTv.setText(out); });
        });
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
