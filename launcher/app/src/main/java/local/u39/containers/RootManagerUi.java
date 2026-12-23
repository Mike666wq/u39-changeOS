package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Process;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * v3.2: Dedicated Root Management page ("Root 管理").
 * Provides full visibility into Root backend type, canonical path, version, app UID,
 * real/effective authorized identity, SELinux, daemon, lifecycle state, last verified time,
 * multi-backend conflicts, ADB security, backend switching, Android Root terminal dialog,
 * redacted diagnostics, and clearing saved verification state.
 */
final class RootManagerUi {
    static final String PREF_LAST_VERIFIED_MS = "root_last_verified_at_ms";

    interface Listener {
        void onRootStateUpdated(RootManager.RootSnapshot snapshot);
    }

    private final Activity act;
    private final ThemePalette p;
    private final SharedPreferences prefs;
    private final ExecutorService bg;
    private final Handler ui;
    private final RootManager.StateController controller;
    private final Listener listener;

    private TextView headerSubTv;
    private LinearLayout contentBox;

    RootManagerUi(Activity act, ThemePalette p, SharedPreferences prefs,
                  ExecutorService bg, Handler ui,
                  RootManager.StateController controller, Listener listener) {
        this.act = act;
        this.p = p;
        this.prefs = prefs;
        this.bg = bg;
        this.ui = ui;
        this.controller = controller;
        this.listener = listener;
        long savedTs = prefs != null ? prefs.getLong(PREF_LAST_VERIFIED_MS, 0L) : 0L;
        if (savedTs > 0 && controller.getPersistedLastVerifiedAtMs() == 0L) {
            controller.loadPersistedLastVerified(savedTs);
        }
    }

    static RootManager.ManagerChecker createManagerChecker(Context ctx) {
        if (ctx == null) return pkg -> RootManager.ManagerState.UNKNOWN;
        PackageManager pm = ctx.getPackageManager();
        return pkg -> {
            if (pkg == null || pkg.isEmpty()) return RootManager.ManagerState.NOT_APPLICABLE;
            try {
                pm.getPackageInfo(pkg, 0);
                return pm.getLaunchIntentForPackage(pkg) != null
                        ? RootManager.ManagerState.INSTALLED_LAUNCHABLE
                        : RootManager.ManagerState.INSTALLED_NOT_LAUNCHABLE;
            } catch (PackageManager.NameNotFoundException e) {
                return RootManager.ManagerState.MISSING;
            } catch (Exception e) {
                return RootManager.ManagerState.UNKNOWN;
            }
        };
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(act);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 14), UiKit.dp(act, 20), UiKit.dp(act, 12));

        LinearLayout titleCol = new LinearLayout(act);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(act, "Root 权限管理中心（v4.2）", 18, p.FG, true));
        headerSubTv = UiKit.text(act, "严格区分 Android 宿主 Root 与 UML 客体内部 Root · 默认零静默提权", 12, p.MUTED, false);
        titleCol.addView(headerSubTv, UiKit.gapTop(act, 2));
        bar.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button redetectBtn = UiKit.button(act, p, "重新检测", UiKit.BtnStyle.SECONDARY, true);
        redetectBtn.setOnClickListener(v -> refreshReadOnly());
        bar.addView(redetectBtn, UiKit.gapEnd(act, 8));

        Button verifyBtn = UiKit.button(act, p, "显式验证 Root", UiKit.BtnStyle.PRIMARY, true);
        verifyBtn.setOnClickListener(v -> runExplicitVerify());
        bar.addView(verifyBtn);

        page.addView(bar);
        page.addView(UiKit.divider(act, p, false));

        ScrollView scroll = new ScrollView(act);
        contentBox = new LinearLayout(act);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 14), UiKit.dp(act, 20), UiKit.dp(act, 24));
        scroll.addView(contentBox);

        page.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        render(controller.getCurrent());
        return page;
    }

    void refreshReadOnly() {
        final long seq = controller.nextRequestSeq();
        if (headerSubTv != null) {
            headerSubTv.setText("正在执行纯只读后端、管理器与服务探测（不触发 su 弹窗）…");
        }
        bg.execute(() -> {
            long now = System.currentTimeMillis();
            RootManager.Backend preferred = controller.getPreferredBackend();
            RootManager.ManagerChecker mgrChecker = createManagerChecker(act);
            RootManager.RootSnapshot fresh = RootManager.inspectReadOnly(
                    RootManager.DEFAULT_CANDIDATES,
                    RootManager.DEFAULT_PATH_CHECKER,
                    EnvironmentHub.DEFAULT_RUNNER,
                    preferred,
                    mgrChecker,
                    now);
            boolean applied = controller.applyReadOnly(seq, fresh, now);
            RootManager.RootSnapshot latest = controller.getCurrent();
            ui.post(() -> {
                if (applied) {
                    render(latest);
                    if (listener != null) listener.onRootStateUpdated(latest);
                }
            });
        });
    }

    void runExplicitVerify() {
        final long seq = controller.nextRequestSeq();
        long startNow = System.currentTimeMillis();
        controller.markAwaitingAuth(seq, startNow);
        render(controller.getCurrent());
        if (headerSubTv != null) {
            headerSubTv.setText("等待用户授权与严格 UID/EUID 身份核验（交互超时 45s）…");
        }
        bg.execute(() -> {
            long now = System.currentTimeMillis();
            RootManager.ManagerChecker mgrChecker = createManagerChecker(act);
            RootManager.RootSnapshot base = controller.getCurrent();
            if (base == null || base.primaryBackend == RootManager.Backend.NONE) {
                base = RootManager.inspectReadOnly(
                        RootManager.DEFAULT_CANDIDATES,
                        RootManager.DEFAULT_PATH_CHECKER,
                        EnvironmentHub.DEFAULT_RUNNER,
                        controller.getPreferredBackend(),
                        mgrChecker,
                        now);
            }
            RootManager.RootSnapshot verified = RootManager.verifyExplicit(
                    base, EnvironmentHub.DEFAULT_RUNNER, mgrChecker,
                    RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, System.currentTimeMillis());
            boolean applied = controller.applyExplicitVerification(seq, verified, System.currentTimeMillis());
            if (applied && verified.lifecycleState == RootManager.AuthLifecycleState.VERIFIED && prefs != null) {
                prefs.edit().putLong(PREF_LAST_VERIFIED_MS, verified.lastVerifiedAtMs).apply();
            }
            RootManager.RootSnapshot latest = controller.getCurrent();
            ui.post(() -> {
                if (applied) {
                    render(latest);
                    if (listener != null) listener.onRootStateUpdated(latest);
                }
            });
        });
    }

    void render(RootManager.RootSnapshot snap) {
        if (contentBox == null) return;
        contentBox.removeAllViews();

        if (snap == null) {
            LinearLayout empty = UiKit.panel(act, p);
            empty.addView(UiKit.text(act, "状态：未检测", 15, p.FG, true));
            empty.addView(UiKit.text(act, "点击右上角「重新检测」执行只读环境扫描，不会触发 Root 授权弹窗。", 12, p.MUTED, false),
                    UiKit.gapTop(act, 6));
            contentBox.addView(empty);
            return;
        }

        String checkedTs = formatTime(snap.checkedAtMs);
        if (headerSubTv != null) {
            headerSubTv.setText("最近探测：" + checkedTs + " · 生命周期：" + snap.lifecycleState.label
                    + " · 严格区分 Android 宿主 Root 与 UML 客体内部 Root");
        }

        // 1. ADB Security Warning Banner
        if (snap.adbSecureRisk) {
            TextView warn = UiKit.text(act, RootManager.formatAdbWarning(snap), 12, p.WARN, true);
            warn.setPadding(UiKit.dp(act, 12), UiKit.dp(act, 9), UiKit.dp(act, 12), UiKit.dp(act, 9));
            warn.setBackground(UiKit.roundBg(UiKit.withAlpha(p.WARN, p.dark ? 36 : 22),
                    UiKit.dp(act, 8), UiKit.withAlpha(p.WARN, 120), UiKit.dp(act, 1)));
            contentBox.addView(warn);
        }

        // 2. Root Status & Identity Overview Card
        LinearLayout card = UiKit.panel(act, p);
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        int stColor = lifecycleColor(snap.lifecycleState);
        head.addView(UiKit.dot(act, stColor, 9, 8));
        head.addView(UiKit.text(act, "当前 Root 状态：" + snap.primaryBackend.label, 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiKit.badge(act, snap.lifecycleState.label, stColor, UiKit.withAlpha(stColor, p.dark ? 45 : 28)));
        card.addView(head);

        String pathText = snap.suBinary == null ? "未检测到"
                : (snap.canonicalSuPath.equals(snap.suBinary)
                ? snap.suBinary
                : snap.suBinary + " → " + snap.canonicalSuPath);
        String verText = snap.backendVersion.isEmpty()
                ? (snap.primaryBackend == RootManager.Backend.NONE ? "未安装" : "未识别（只读探测不伪造）")
                : snap.backendVersion;
        String appUidText = "uid=" + Process.myUid() + "（当前 Android 应用沙箱）";
        String authIdText = snap.identity.formatSummary() + " [" + snap.identity.status.label + "]";
        String selinuxText = snap.selinuxMode.isEmpty() ? "未知" : snap.selinuxMode;
        String daemonText = snap.daemonState.isEmpty() ? "不适用 / 未上报" : snap.daemonState;
        String adbText = snap.adbSecure.isEmpty() ? "未知"
                : (snap.adbSecure + (snap.adbSecureRisk ? "（免授权风险）" : "（已启用授权校验）"));
        String conflictText = snap.coexistenceWarning
                ? "存在冲突风险（检测到多个不同 Root 实现）"
                : "无冲突（已对符号链接做规范路径去重）";
        String lastVerText;
        if (snap.verifiedInCurrentSession && snap.lastVerifiedAtMs > 0) {
            lastVerText = "当前已验证 · 验证于 " + formatDateTime(snap.lastVerifiedAtMs);
        } else if (snap.lastVerifiedAtMs > 0) {
            lastVerText = "仅保留历史记录（最近验证成功：" + formatDateTime(snap.lastVerifiedAtMs) + "，当前会话未验证/已过期）";
        } else {
            lastVerText = "尚未验证";
        }

        String mgrPkg = snap.primaryBackend.managerPackage.isEmpty() ? "无" : snap.primaryBackend.managerPackage;
        String mgrText = mgrPkg + "（" + snap.managerState.label + "）";
        String infoBlock = "当前 Root 类型：" + snap.primaryBackend.label + "\n"
                + "SU 实际路径：" + pathText + "\n"
                + "授权管理器：" + mgrText + "\n"
                + "Root 后端版本：" + verText + "\n"
                + "当前应用 UID：" + appUidText + "\n"
                + "实际授权身份：" + authIdText + "\n"
                + "SELinux 状态：" + selinuxText + " · Daemon 状态：" + daemonText + "\n"
                + "超时策略：交互授权 45s · 普通命令 8s\n"
                + "授权结果与时间：" + lastVerText + "\n"
                + "多后端冲突：" + conflictText + "\n"
                + "ADB 安全状态：ro.adb.secure=" + adbText;

        TextView infoTv = UiKit.mono(act, infoBlock, 11, p.FG);
        infoTv.setTextIsSelectable(true);
        card.addView(infoTv, UiKit.gapTop(act, 8));

        if (!snap.detail.isEmpty()) {
            card.addView(UiKit.text(act, "诊断摘要：" + snap.detail, 12, p.MUTED, false), UiKit.gapTop(act, 6));
        }
        if (!snap.recoveryHint.isEmpty()) {
            int hintColor = (snap.lifecycleState.isDeniedFamily()
                    || snap.lifecycleState == RootManager.AuthLifecycleState.TIMEOUT
                    || snap.lifecycleState.isDaemonDown()
                    || snap.lifecycleState == RootManager.AuthLifecycleState.MANAGER_MISSING
                    || snap.lifecycleState == RootManager.AuthLifecycleState.MANAGER_UNAVAILABLE
                    || snap.lifecycleState == RootManager.AuthLifecycleState.IDENTITY_FAILED
                    || snap.lifecycleState == RootManager.AuthLifecycleState.ERROR
                    || snap.lifecycleState.isStale())
                    ? p.WARN : p.MUTED;
            TextView hintTv = UiKit.text(act, "建议：" + snap.recoveryHint, 12, hintColor, false);
            hintTv.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 6), UiKit.dp(act, 10), UiKit.dp(act, 6));
            hintTv.setBackground(UiKit.roundBg(UiKit.withAlpha(hintColor, p.dark ? 28 : 18),
                    UiKit.dp(act, 6), UiKit.withAlpha(hintColor, 90), UiKit.dp(act, 1)));
            card.addView(hintTv, UiKit.gapTop(act, 6));
        }

        // Action row 1
        LinearLayout row1 = new LinearLayout(act);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        Button rootTermBtn = UiKit.button(act, p, "打开 Android Root 终端", UiKit.BtnStyle.PRIMARY, true);
        rootTermBtn.setEnabled(snap.primaryBackend != RootManager.Backend.NONE && snap.suBinary != null);
        rootTermBtn.setOnClickListener(v -> showAndroidRootTerminalDialog(snap));
        row1.addView(rootTermBtn, UiKit.gapEnd(act, 8));

        Button openMgrBtn = UiKit.button(act, p, "进入对应 Root 管理器", UiKit.BtnStyle.SECONDARY, true);
        openMgrBtn.setOnClickListener(v -> openRootManagerApp(snap.primaryBackend));
        row1.addView(openMgrBtn);
        card.addView(row1, UiKit.gapTop(act, 10));

        // Action row 2
        LinearLayout row2 = new LinearLayout(act);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);

        Button logBtn = UiKit.button(act, p, "查看脱敏诊断日志", UiKit.BtnStyle.GHOST, true);
        logBtn.setOnClickListener(v -> showRedactedDiagDialog());
        row2.addView(logBtn, UiKit.gapEnd(act, 8));

        Button clearBtn = UiKit.button(act, p, "清除本应用验证缓存", UiKit.BtnStyle.GHOST, true);
        clearBtn.setOnClickListener(v -> clearSavedState());
        row2.addView(clearBtn);
        card.addView(row2, UiKit.gapTop(act, 6));

        contentBox.addView(card, snap.adbSecureRisk ? UiKit.gapTop(act, 10) : new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 2b. Active Root Sessions Card (clearly separated from system revoke & app cache clear)
        contentBox.addView(buildActiveSessionsCard(), UiKit.gapTop(act, 12));

        // 3. Multi-Backend Matrix Card (never fakes uninstalled backends)
        contentBox.addView(buildBackendsMatrixCard(snap), UiKit.gapTop(act, 12));

        // 4. Strict Identity Isolation & Action Semantics Note
        LinearLayout isoCard = UiKit.panel(act, p);
        isoCard.addView(UiKit.text(act, "权限边界、操作语义与身份隔离声明", 14, p.FG, true));
        isoCard.addView(UiKit.text(act,
                "1. 「清除本应用验证缓存」仅清除本应用记录，不终止既有 Root 终端，也不撤销系统授权。\n"
                        + "2. 「关闭活动 Root 会话」会立即终止已打开的 Root 子进程，但不影响 PHH Superuser 中的系统授权策略。\n"
                        + "3. 「撤销未来系统授权」需在 PHH Superuser 中删除本应用记录；撤销后新建请求会被拒绝，但既有会话需手动关闭。\n"
                        + "4. UML 客体内部 Root 仅在独立用户态 Linux 虚拟机内有效，与 Android 宿主 Root 严格隔离。",
                12, p.MUTED, false), UiKit.gapTop(act, 6));
        contentBox.addView(isoCard, UiKit.gapTop(act, 12));
    }

    private View buildActiveSessionsCard() {
        LinearLayout card = UiKit.panel(act, p);
        List<RootManager.ActiveRootSession> sessions = controller.listActiveSessions();
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(act, "活动 Android Root 会话（" + sessions.size() + "）", 14, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (!sessions.isEmpty()) {
            Button closeAllBtn = UiKit.button(act, p, "关闭全部 Root 会话", UiKit.BtnStyle.SECONDARY, true);
            closeAllBtn.setOnClickListener(v -> {
                int n = controller.closeAllActiveSessions(System.currentTimeMillis());
                Toast.makeText(act, "已关闭 " + n + " 个既有 Root 终端会话（不影响系统授权策略）", Toast.LENGTH_SHORT).show();
                render(controller.getCurrent());
            });
            head.addView(closeAllBtn);
        }
        card.addView(head);

        if (sessions.isEmpty()) {
            card.addView(UiKit.text(act, "当前无活动中的 Android Root / Debian Chroot 终端会话。", 12, p.MUTED, false),
                    UiKit.gapTop(act, 4));
            return card;
        }
        for (RootManager.ActiveRootSession s : sessions) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 6), UiKit.dp(act, 10), UiKit.dp(act, 6));
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(act, 6), p.EDGE, UiKit.dp(act, 1)));

            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(UiKit.text(act, s.label + "（" + s.kind + "）", 13, p.FG, true));
            col.addView(UiKit.mono(act, "后端：" + s.suBinary + " · 启动于 " + formatTime(s.startedAtMs), 11, p.MUTED),
                    UiKit.gapTop(act, 2));
            row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button closeOne = UiKit.button(act, p, "关闭会话", UiKit.BtnStyle.GHOST, true);
            closeOne.setOnClickListener(v -> {
                controller.closeActiveSession(s.sessionId, System.currentTimeMillis());
                Toast.makeText(act, "已关闭 Root 会话：" + s.label, Toast.LENGTH_SHORT).show();
                render(controller.getCurrent());
            });
            row.addView(closeOne);
            card.addView(row, UiKit.gapTop(act, 6));
        }
        return card;
    }

    private View buildBackendsMatrixCard(RootManager.RootSnapshot snap) {
        LinearLayout card = UiKit.panel(act, p);
        card.addView(UiKit.text(act, "多 Root 后端检测与切换（仅已安装项可切换）", 14, p.FG, true));
        card.addView(UiKit.text(act, "未安装的后端明确标注为「未安装」，绝不伪造已支持状态。", 12, p.MUTED, false),
                UiKit.gapTop(act, 2));

        Map<RootManager.Backend, RootManager.BackendCandidate> installedMap = new HashMap<>();
        for (RootManager.BackendCandidate c : snap.backendCandidates) {
            if (!installedMap.containsKey(c.backend)) installedMap.put(c.backend, c);
        }

        List<RootManager.Backend> displayOrder = Arrays.asList(
                RootManager.Backend.PHH_ROOT,
                RootManager.Backend.MAGISK,
                RootManager.Backend.KERNELSU,
                RootManager.Backend.UNKNOWN_SU);

        for (RootManager.Backend b : displayOrder) {
            RootManager.BackendCandidate cand = installedMap.get(b);
            if (b == RootManager.Backend.UNKNOWN_SU && cand == null) continue;

            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(act, 6), p.EDGE, UiKit.dp(act, 1)));

            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            boolean isCurrent = (cand != null && snap.primaryBackend == b);
            boolean isDenied = controller.isUserDenied(b);
            String title = b.label + (isCurrent ? "（当前选中）" : "");
            col.addView(UiKit.text(act, title, 13, p.FG, true));
            if (cand != null) {
                String sub = "路径：" + cand.path
                        + (cand.version.isEmpty() ? "" : " · 版本：" + cand.version)
                        + (isDenied ? " · 已由用户拒绝" : "");
                col.addView(UiKit.mono(act, sub, 11, isDenied ? p.WARN : p.MUTED), UiKit.gapTop(act, 2));
            } else {
                col.addView(UiKit.text(act, "未安装（未检测到对应二进制文件）", 11, p.MUTED, false), UiKit.gapTop(act, 2));
            }
            row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (cand == null) {
                row.addView(UiKit.badge(act, "未安装", p.MUTED, UiKit.withAlpha(p.EDGE, p.dark ? 45 : 30)));
            } else if (isCurrent) {
                row.addView(UiKit.badge(act, "当前后端", p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 45 : 28)));
            } else {
                Button sw = UiKit.button(act, p, "切换", UiKit.BtnStyle.SECONDARY, true);
                sw.setOnClickListener(v -> {
                    if (controller.selectBackend(b, System.currentTimeMillis())) {
                        Toast.makeText(act, "已切换目标后端为 " + b.label + "，正在重新检测…", Toast.LENGTH_SHORT).show();
                        refreshReadOnly();
                    }
                });
                row.addView(sw);
            }
            card.addView(row, UiKit.gapTop(act, 6));
        }
        return card;
    }

    private void showAndroidRootTerminalDialog(RootManager.RootSnapshot snap) {
        if (snap == null || snap.suBinary == null) {
            Toast.makeText(act, "当前未检测到可用 su 后端", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 12), UiKit.dp(act, 16), UiKit.dp(act, 8));

        root.addView(UiKit.text(act,
                "作用域：Android 宿主 Root（" + snap.primaryBackend.label + " · " + snap.suBinary + "），与 UML 客体内部 Root 完全隔离。",
                12, p.WARN, false));

        EditText cmdInput = new EditText(act);
        cmdInput.setHint("输入要在 Android 宿主 Root 下执行的命令，如 id; uname -a");
        cmdInput.setText("id; getenforce; uname -r");
        cmdInput.setSingleLine(true);
        root.addView(cmdInput, UiKit.gapTop(act, 8));

        TextView outTv = UiKit.mono(act, "就绪。点击「执行」将通过 " + snap.suBinary + " 执行命令并返回真实结果。", 11, p.FG);
        outTv.setTextIsSelectable(true);
        outTv.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
        outTv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(act, 6), p.EDGE, UiKit.dp(act, 1)));
        ScrollView sv = new ScrollView(act);
        sv.addView(outTv);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(act, 220));
        svLp.topMargin = UiKit.dp(act, 8);
        root.addView(sv, svLp);

        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("Android 宿主 Root 命令终端")
                .setView(root)
                .setPositiveButton("执行", null)
                .setNegativeButton("关闭", null)
                .create();
        dlg.setOnShowListener(d -> {
            Button execBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
            execBtn.setOnClickListener(v -> {
                String cmd = cmdInput.getText().toString().trim();
                if (cmd.isEmpty()) return;
                execBtn.setEnabled(false);
                outTv.setText("$ " + snap.suBinary + " -c " + cmd + "\n执行中…");
                bg.execute(() -> {
                    RootManager.RootSnapshot curSnap = controller.getCurrent();
                    long cmdTimeout = (curSnap != null && curSnap.verifiedInCurrentSession
                            && curSnap.lifecycleState == RootManager.AuthLifecycleState.VERIFIED)
                            ? RootManager.COMMAND_TIMEOUT_MS : RootManager.INTERACTIVE_AUTH_TIMEOUT_MS;
                    EnvironmentHub.CmdResult res = EnvironmentHub.DEFAULT_RUNNER.run(
                            Arrays.asList(snap.suBinary, "-c", cmd), cmdTimeout);
                    RootManager.RootSnapshot before = controller.getCurrent();
                    RootManager.RootSnapshot after = controller.recordOperationOutcome(
                            snap.primaryBackend, snap.suBinary, res.exitCode, res.timedOut,
                            res.permissionDenied, res.output, "Root命令终端", System.currentTimeMillis());
                    String statusLine = res.timedOut ? "[超时]"
                            : (res.permissionDenied || RootManager.isLikelyAuthDenial(res.exitCode, res.permissionDenied, res.output)
                            ? "[授权拒绝/失效 exit=" + res.exitCode + "]"
                            : "[exit=" + res.exitCode + "]");
                    String out = statusLine + "\n" + (res.output.isEmpty() ? "(无输出)" : RootManager.redactSensitive(res.output));
                    ui.post(() -> {
                        outTv.setText("$ " + cmd + "\n" + out);
                        execBtn.setEnabled(true);
                        if (after != null && after != before) {
                            render(after);
                            if (listener != null) listener.onRootStateUpdated(after);
                        }
                    });
                });
            });
        });
        dlg.show();
    }

    private void openRootManagerApp(RootManager.Backend backend) {
        if (backend != null && !backend.managerPackage.isEmpty()) {
            Intent launch = act.getPackageManager().getLaunchIntentForPackage(backend.managerPackage);
            if (launch != null) {
                try {
                    act.startActivity(launch);
                    return;
                } catch (Exception ignored) {}
            }
        }
        // Fallback: check if PHH Superuser or Magisk is installed via package query, else open Settings
        String pkgName = (backend == null || backend.managerPackage.isEmpty()) ? "对应 Root 管理器" : backend.managerPackage;
        boolean installed = false;
        if (backend != null && !backend.managerPackage.isEmpty()) {
            try {
                act.getPackageManager().getPackageInfo(backend.managerPackage, 0);
                installed = true;
            } catch (PackageManager.NameNotFoundException ignored) {}
        }
        if (!installed) {
            Toast.makeText(act, "未找到独立管理器应用（" + pkgName + "），正在打开系统设置…", Toast.LENGTH_SHORT).show();
            try {
                act.startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(act, "无法打开系统设置：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void showRedactedDiagDialog() {
        String log = controller.getRedactedDiagLog();
        new AlertDialog.Builder(act)
                .setTitle("Root 脱敏诊断日志")
                .setMessage(log)
                .setPositiveButton("复制日志", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("u39-root-diag", log));
                        Toast.makeText(act, "已复制脱敏诊断日志", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void clearSavedState() {
        if (prefs != null) {
            prefs.edit().remove(PREF_LAST_VERIFIED_MS).apply();
        }
        controller.clearSavedVerification(System.currentTimeMillis());
        RootManager.RootSnapshot latest = controller.getCurrent();
        render(latest);
        if (listener != null) listener.onRootStateUpdated(latest);
        Toast.makeText(act, "已清除本应用保存的 Root 验证状态", Toast.LENGTH_SHORT).show();
    }

    private int lifecycleColor(RootManager.AuthLifecycleState state) {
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

    private static String formatTime(long ms) {
        if (ms <= 0) return "--:--:--";
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ms));
    }

    private static String formatDateTime(long ms) {
        if (ms <= 0) return "未知";
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }
}
