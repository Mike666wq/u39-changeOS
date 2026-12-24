package local.u39.containers;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.concurrent.ExecutorService;

/**
 * v7.0-M2 macOS System Settings Dual-Pane Hub.
 * - Landscape: 184dp left category sidebar + right FrameLayout switching 5 pre-built ScrollViews
 *   (preserves DiskExpandUi / RecoveryUi / scroll state without removeAllViews flicker).
 * - Portrait: horizontally scrollable top category pill bar + full-width FrameLayout.
 */
final class SettingsHubUi {

    enum Category {
        COMPUTE_VM("计算与实例", VectorIcon.Kind.COMPUTE),
        HOST_PERMS("宿主与权限", VectorIcon.Kind.SHIELD),
        STORAGE_BACKUP("存储与备份", VectorIcon.Kind.BACKUP),
        UNATTENDED_ALERTS("无人值守与告警", VectorIcon.Kind.BELL),
        APPEARANCE_DIAG("外观与诊断", VectorIcon.Kind.SETTINGS);

        final String label;
        final VectorIcon.Kind icon;

        Category(String label, VectorIcon.Kind icon) {
            this.label = label;
            this.icon = icon;
        }
    }

    interface Host {
        GuestFiles activeFiles();
        PortForwardStore activePortStore();
        InstanceContext activeContext();
        SharedPreferences prefs();
        RootManager.StateController rootController();
        void onSaveVmResources(int cpus, int memMb, boolean autoCompose);
        void onSaveNetwork(boolean online, String proxyMode, String proxyHost, int proxyPort, String mirror);
        void onTestProxy(String host, String portStr);
        void onTestMirror(String mirror);
        void onRunSnapshot(boolean restore);
        void onStartFullBackupExport();
        void onStartFullBackupImport();
        void onRollbackGlobalUndo();
        void onClearGlobalUndo();
        View buildWebhookAlertPanel();
        void onShowOnboardingGuide();
        void onShowRedactedDiagnostics(boolean copy);
        void onShowVmEventLogs();
        void onOpenEnvSubTab();
        boolean isTempScreenVisible();
        boolean onToggleTempScreenVisible();
        void onApplyUiMode(ProductExperience.UiMode mode);
        void onApplyTheme(String themeId);
        void onRefreshDiagnostics();
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final android.os.Handler ui;
    private final Host host;

    private LinearLayout rootSplit;
    private View leftRailView, leftRailDivider, topPillsBar;
    private FrameLayout paneHost;
    private final ScrollView[] categoryPanes = new ScrollView[Category.values().length];
    private final LinearLayout[] leftItems = new LinearLayout[Category.values().length];
    private final ImageView[] leftIcons = new ImageView[Category.values().length];
    private final TextView[] leftLabels = new TextView[Category.values().length];
    private final Button[] topPills = new Button[Category.values().length];
    private int activeCategory = 0;

    // Embedded controllers & interactive widgets
    private final Button[] vmProfileBtns = new Button[4];
    private final Button[] vmCpuBtns = new Button[3];
    private final Button[] vmMemBtns = new Button[3];
    private int selectedCpus = 2, selectedMemMb = 512;
    private CheckBox autoComposeCheck, onlineCheck;
    private final Button[] proxyModeBtns = new Button[3];
    private String selectedProxyMode = "auto";
    private LinearLayout manualProxyRow;
    private EditText proxyHostInput, proxyPortInput, mirrorInput;
    private TextView vmResSummaryTv, netSummaryTv, snapshotInfoTv, globalUndoInfoTv, diagTv, rootStatusTv;
    private Button snapCreateBtn, snapRestoreBtn, backupExportBtn, backupImportBtn, globalUndoRollbackBtn, globalUndoClearBtn;
    private DiskExpandUi diskExpandUi;
    private RecoveryUi recoveryUi;
    private PortForwardUi portForwardUi;

    SettingsHubUi(Activity activity, ThemePalette p, ExecutorService bg, android.os.Handler ui, Host host) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
    }

    View buildPage() {
        rootSplit = new LinearLayout(activity);
        rootSplit.setOrientation(LinearLayout.HORIZONTAL);
        rootSplit.setBackgroundColor(p.BG);

        leftRailView = buildLeftCategoryRail();
        leftRailDivider = UiKit.divider(activity, p, true);
        topPillsBar = buildTopCategoryPills();

        rootSplit.addView(leftRailView, new LinearLayout.LayoutParams(UiKit.dp(activity, 184), LinearLayout.LayoutParams.MATCH_PARENT));
        rootSplit.addView(leftRailDivider);
        rootSplit.addView(topPillsBar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        paneHost = new FrameLayout(activity);
        paneHost.setBackgroundColor(p.BG);

        categoryPanes[0] = wrapScroll(buildComputeCategory());
        categoryPanes[1] = wrapScroll(buildHostPermsCategory());
        categoryPanes[2] = wrapScroll(buildStorageBackupCategory());
        categoryPanes[3] = wrapScroll(buildUnattendedAlertsCategory());
        categoryPanes[4] = wrapScroll(buildAppearanceDiagCategory());

        for (ScrollView sv : categoryPanes) {
            sv.setVisibility(View.GONE);
            paneHost.addView(sv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        rootSplit.addView(paneHost, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        applyResponsiveLayout();
        selectCategory(0);
        return rootSplit;
    }

    void applyResponsiveLayout() {
        if (rootSplit == null || paneHost == null) return;
        boolean compact = UiKit.isCompact(activity);
        rootSplit.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (leftRailView != null) leftRailView.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (leftRailDivider != null) leftRailDivider.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (topPillsBar != null) topPillsBar.setVisibility(compact ? View.VISIBLE : View.GONE);
        paneHost.setLayoutParams(compact
                ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
                : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
    }

    void selectCategory(int idx) {
        Category[] cats = Category.values();
        if (idx < 0 || idx >= cats.length) idx = 0;
        activeCategory = idx;
        for (int i = 0; i < cats.length; i++) {
            boolean sel = (i == idx);
            if (categoryPanes[i] != null) categoryPanes[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            if (leftItems[i] != null) {
                leftItems[i].setBackground(sel
                        ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24), UiKit.dp(activity, 8), 0, 0)
                        : null);
            }
            if (leftIcons[i] != null) {
                leftIcons[i].setImageDrawable(VectorIcon.drawable(activity, cats[i].icon, sel ? p.ACCENT : p.MUTED, 16));
            }
            if (leftLabels[i] != null) {
                leftLabels[i].setTextColor(sel ? p.ACCENT : p.FG);
                leftLabels[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
            if (topPills[i] != null) {
                topPills[i].setBackground(sel
                        ? UiKit.rippleBg(p.ACCENT, UiKit.dp(activity, 8), 0, 0, p.ripple)
                        : UiKit.rippleBg(p.CARD, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1), p.ripple));
                topPills[i].setTextColor(sel ? p.onAccent : p.FG);
                topPills[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
        }
        if (idx == 4) host.onRefreshDiagnostics();
    }

    private View buildLeftCategoryRail() {
        ScrollView sv = new ScrollView(activity);
        sv.setBackgroundColor(p.SIDEBAR_BG);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12));

        TextView hdr = UiKit.text(activity, "SYSTEM SETTINGS", 10, p.MUTED, true);
        hdr.setLetterSpacing(0.08f);
        hdr.setPadding(UiKit.dp(activity, 8), 0, UiKit.dp(activity, 8), UiKit.dp(activity, 8));
        box.addView(hdr);

        Category[] cats = Category.values();
        for (int i = 0; i < cats.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 9), UiKit.dp(activity, 10), UiKit.dp(activity, 9));

            ImageView iv = VectorIcon.view(activity, cats[i].icon, p.MUTED, 16);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiKit.dp(activity, 16), UiKit.dp(activity, 16));
            ilp.setMarginEnd(UiKit.dp(activity, 8));
            item.addView(iv, ilp);

            TextView lbl = UiKit.text(activity, cats[i].label, 13, p.FG, false);
            lbl.setSingleLine(true);
            item.addView(lbl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            item.setOnClickListener(v -> selectCategory(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = UiKit.dp(activity, 3);
            box.addView(item, lp);

            leftItems[i] = item;
            leftIcons[i] = iv;
            leftLabels[i] = lbl;
        }
        sv.addView(box);
        return sv;
    }

    private View buildTopCategoryPills() {
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(p.CARD_ELEVATED);

        LinearLayout strip = new LinearLayout(activity);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 8), UiKit.dp(activity, 12), UiKit.dp(activity, 8));
        Category[] cats = Category.values();
        for (int i = 0; i < cats.length; i++) {
            final int idx = i;
            Button b = UiKit.button(activity, p, cats[i].label, UiKit.BtnStyle.SECONDARY, true);
            b.setOnClickListener(v -> selectCategory(idx));
            strip.addView(b, UiKit.gapEnd(activity, 6));
            topPills[i] = b;
        }
        outer.addView(UiKit.scrollableRow(activity, strip));
        outer.addView(UiKit.divider(activity, p, false));
        return outer;
    }

    private ScrollView wrapScroll(LinearLayout content) {
        ScrollView sv = new ScrollView(activity);
        content.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 24));
        sv.addView(content);
        return sv;
    }

    // Category 0: 计算与实例
    private LinearLayout buildComputeCategory() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        UiKit.FormSection vmSec = UiKit.formSection(activity, p, "Linux 虚拟机计算资源（ARM64 UML）");
        vmResSummaryTv = UiKit.mono(activity, "", 11, p.MUTED);
        vmSec.addRow(vmResSummaryTv);

        LinearLayout profileRow = new LinearLayout(activity);
        profileRow.setOrientation(LinearLayout.HORIZONTAL);
        profileRow.setGravity(Gravity.CENTER_VERTICAL);
        profileRow.addView(UiKit.text(activity, "资源档位：", 12, p.FG, true), UiKit.gapEnd(activity, 8));
        ServerPolicy.ResourceProfile[] profiles = ServerPolicy.ResourceProfile.values();
        for (int i = 0; i < profiles.length; i++) {
            final ServerPolicy.ResourceProfile prof = profiles[i];
            Button pb = UiKit.button(activity, p, prof.label, UiKit.BtnStyle.SECONDARY, true);
            pb.setOnClickListener(v -> {
                if (prof != ServerPolicy.ResourceProfile.CUSTOM) {
                    selectedCpus = prof.cpus;
                    selectedMemMb = prof.memMb;
                }
                updateVmResourceUi();
            });
            vmProfileBtns[i] = pb;
            profileRow.addView(pb, UiKit.gapEnd(activity, 6));
        }
        vmSec.addRow(UiKit.scrollableRow(activity, profileRow));

        LinearLayout cpuRow = new LinearLayout(activity);
        cpuRow.setOrientation(LinearLayout.HORIZONTAL);
        cpuRow.setGravity(Gravity.CENTER_VERTICAL);
        cpuRow.addView(UiKit.text(activity, "CPU 核数：", 12, p.FG, true), UiKit.gapEnd(activity, 8));
        int[] cpuVals = {1, 2, 4};
        for (int i = 0; i < 3; i++) {
            final int cv = cpuVals[i];
            Button cb = UiKit.button(activity, p, cv + " 核", UiKit.BtnStyle.SECONDARY, true);
            cb.setOnClickListener(v -> { selectedCpus = cv; updateVmResourceUi(); });
            vmCpuBtns[i] = cb;
            cpuRow.addView(cb, UiKit.gapEnd(activity, 6));
        }
        vmSec.addRow(UiKit.scrollableRow(activity, cpuRow));

        LinearLayout memRow = new LinearLayout(activity);
        memRow.setOrientation(LinearLayout.HORIZONTAL);
        memRow.setGravity(Gravity.CENTER_VERTICAL);
        memRow.addView(UiKit.text(activity, "内存大小：", 12, p.FG, true), UiKit.gapEnd(activity, 8));
        int[] memVals = {512, 768, 1024};
        for (int i = 0; i < 3; i++) {
            final int mv = memVals[i];
            Button mb = UiKit.button(activity, p, mv + " MiB", UiKit.BtnStyle.SECONDARY, true);
            mb.setOnClickListener(v -> { selectedMemMb = mv; updateVmResourceUi(); });
            vmMemBtns[i] = mb;
            memRow.addView(mb, UiKit.gapEnd(activity, 6));
        }
        vmSec.addRow(UiKit.scrollableRow(activity, memRow));

        autoComposeCheck = new CheckBox(activity);
        autoComposeCheck.setText("开机自动部署默认 Compose 项目（关闭则仅启动 Linux + Docker + 终端）");
        autoComposeCheck.setTextColor(p.FG);
        autoComposeCheck.setTextSize(12);
        vmSec.addRow(autoComposeCheck);

        LinearLayout actRow = new LinearLayout(activity);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        Button saveVmBtn = UiKit.button(activity, p, "保存资源配置", UiKit.BtnStyle.PRIMARY, true);
        saveVmBtn.setOnClickListener(v -> host.onSaveVmResources(selectedCpus, selectedMemMb, autoComposeCheck.isChecked()));
        actRow.addView(saveVmBtn, UiKit.gapEnd(activity, 8));
        Button envBtn = UiKit.button(activity, p, "管理多实例与发行版 →", UiKit.BtnStyle.SECONDARY, true);
        envBtn.setOnClickListener(v -> host.onOpenEnvSubTab());
        actRow.addView(envBtn);
        vmSec.addRow(UiKit.scrollableRow(activity, actRow));
        body.addView(vmSec.wrapper);

        return body;
    }

    // Category 1: 宿主与权限
    private LinearLayout buildHostPermsCategory() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        UiKit.FormSection rootSec = UiKit.formSection(activity, p, "Android 宿主、Root 与 Debian 13 Chroot");
        rootStatusTv = UiKit.mono(activity, "正在读取宿主与 Root 权限状态…", 11, p.MUTED);
        rootSec.addRow(rootStatusTv);

        LinearLayout rootActs = new LinearLayout(activity);
        rootActs.setOrientation(LinearLayout.HORIZONTAL);
        Button openEnvBtn = UiKit.button(activity, p, "打开多环境与跨环境入口 →", UiKit.BtnStyle.PRIMARY, true);
        openEnvBtn.setOnClickListener(v -> host.onOpenEnvSubTab());
        rootActs.addView(openEnvBtn, UiKit.gapEnd(activity, 8));
        Button logsBtn = UiKit.button(activity, p, "系统事件日志", UiKit.BtnStyle.SECONDARY, true);
        logsBtn.setOnClickListener(v -> host.onShowVmEventLogs());
        rootActs.addView(logsBtn);
        rootSec.addRow(UiKit.scrollableRow(activity, rootActs));
        body.addView(rootSec.wrapper);

        UiKit.FormSection privSec = UiKit.formSection(activity, p, "隐私与安全边界");
        privSec.addRow(UiKit.text(activity, "默认开启 FLAG_SECURE 防截图保护，保留 SELinux Enforcing 与本地 127.0.0.1 默认绑定。", 12, p.MUTED, false));
        Button secBtn = UiKit.button(activity, p, host.isTempScreenVisible() ? "恢复防截图" : "临时允许截图", UiKit.BtnStyle.SECONDARY, true);
        secBtn.setOnClickListener(v -> {
            boolean nowVisible = host.onToggleTempScreenVisible();
            secBtn.setText(nowVisible ? "恢复防截图" : "临时允许截图");
        });
        LinearLayout secWrap = new LinearLayout(activity);
        secWrap.addView(secBtn);
        privSec.addRow(secWrap);
        body.addView(privSec.wrapper, UiKit.gapTop(activity, 14));

        return body;
    }

    // Category 2: 存储与备份
    private LinearLayout buildStorageBackupCategory() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        UiKit.FormSection diskSec = UiKit.formSection(activity, p, "数据盘离线扩容（ext4 · 仅扩不缩）");
        diskSec.addRow(UiKit.text(activity, "先在隔离副本执行 e2fsck + resize2fs + 只读校验后再原子切换，并自动保留撤销副本。", 11, p.MUTED, false));
        diskExpandUi = new DiskExpandUi(activity, p, host.activeFiles(), bg, ui, this::refreshSummary);
        diskSec.addRow(diskExpandUi.buildSection());
        body.addView(diskSec.wrapper);

        UiKit.FormSection snapSec = UiKit.formSection(activity, p, "离线快照与完整环境备份（.zip / .u39enc）");
        snapshotInfoTv = UiKit.mono(activity, "", 11, p.MUTED);
        snapSec.addRow(snapshotInfoTv);

        LinearLayout snapRow = new LinearLayout(activity);
        snapRow.setOrientation(LinearLayout.HORIZONTAL);
        snapCreateBtn = UiKit.button(activity, p, "创建快照", UiKit.BtnStyle.SECONDARY, true);
        snapCreateBtn.setOnClickListener(v -> host.onRunSnapshot(false));
        snapRow.addView(snapCreateBtn, UiKit.gapEnd(activity, 6));
        snapRestoreBtn = UiKit.button(activity, p, "恢复快照", UiKit.BtnStyle.DANGER, true);
        snapRestoreBtn.setOnClickListener(v -> host.onRunSnapshot(true));
        snapRow.addView(snapRestoreBtn, UiKit.gapEnd(activity, 8));
        backupExportBtn = UiKit.button(activity, p, "导出完整环境 (.zip)", UiKit.BtnStyle.PRIMARY, true);
        backupExportBtn.setOnClickListener(v -> host.onStartFullBackupExport());
        snapRow.addView(backupExportBtn, UiKit.gapEnd(activity, 6));
        backupImportBtn = UiKit.button(activity, p, "导入完整环境 (.zip)", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        backupImportBtn.setOnClickListener(v -> host.onStartFullBackupImport());
        snapRow.addView(backupImportBtn);
        snapSec.addRow(UiKit.scrollableRow(activity, snapRow));

        globalUndoInfoTv = UiKit.mono(activity, "", 11, p.MUTED);
        snapSec.addRow(globalUndoInfoTv);

        LinearLayout undoRow = new LinearLayout(activity);
        undoRow.setOrientation(LinearLayout.HORIZONTAL);
        globalUndoRollbackBtn = UiKit.button(activity, p, "回退上次全局恢复", UiKit.BtnStyle.DANGER, true);
        globalUndoRollbackBtn.setOnClickListener(v -> host.onRollbackGlobalUndo());
        undoRow.addView(globalUndoRollbackBtn, UiKit.gapEnd(activity, 6));
        globalUndoClearBtn = UiKit.button(activity, p, "清理全局撤销副本", UiKit.BtnStyle.SECONDARY, true);
        globalUndoClearBtn.setOnClickListener(v -> host.onClearGlobalUndo());
        undoRow.addView(globalUndoClearBtn);
        snapSec.addRow(UiKit.scrollableRow(activity, undoRow));
        body.addView(snapSec.wrapper, UiKit.gapTop(activity, 14));

        return body;
    }

    // Category 3: 无人值守与告警
    private LinearLayout buildUnattendedAlertsCategory() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        recoveryUi = new RecoveryUi(activity, p, host.activeFiles(), bg, ui, this::refreshSummary);
        body.addView(recoveryUi.buildSection());

        View webhookPanel = host.buildWebhookAlertPanel();
        if (webhookPanel != null) {
            body.addView(webhookPanel, UiKit.gapTop(activity, 12));
        }
        return body;
    }

    // Category 4: 外观与诊断
    private LinearLayout buildAppearanceDiagCategory() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        // Theme & UI Mode
        UiKit.FormSection lookSec = UiKit.formSection(activity, p, "外观与界面模式");
        LinearLayout themeRow = new LinearLayout(activity);
        themeRow.setOrientation(LinearLayout.HORIZONTAL);
        themeRow.setGravity(Gravity.CENTER_VERTICAL);
        themeRow.addView(UiKit.text(activity, "配色主题：", 12, p.FG, true), UiKit.gapEnd(activity, 8));
        String curTheme = host.prefs().getString("theme", "dark");
        String[][] themes = {{"深空暗色", "dark"}, {"macOS 浅色", "light"}, {"跟随系统", "system"}};
        for (String[] t : themes) {
            boolean sel = curTheme.equals(t[1]);
            Button tb = UiKit.button(activity, p, t[0], sel ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.SECONDARY, true);
            tb.setOnClickListener(v -> host.onApplyTheme(t[1]));
            themeRow.addView(tb, UiKit.gapEnd(activity, 6));
        }
        lookSec.addRow(UiKit.scrollableRow(activity, themeRow));

        LinearLayout modeRow = new LinearLayout(activity);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        modeRow.addView(UiKit.text(activity, "界面模式：", 12, p.FG, true), UiKit.gapEnd(activity, 8));
        ProductExperience.UiMode curUiMode = ProductExperience.UiMode.fromId(host.prefs().getString("ui_mode", "pro"));
        for (ProductExperience.UiMode um : ProductExperience.UiMode.values()) {
            boolean sel = um == curUiMode;
            Button umb = UiKit.button(activity, p, um.label, sel ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.SECONDARY, true);
            umb.setOnClickListener(v -> host.onApplyUiMode(um));
            modeRow.addView(umb, UiKit.gapEnd(activity, 6));
        }
        lookSec.addRow(UiKit.scrollableRow(activity, modeRow));
        body.addView(lookSec.wrapper);

        // Network, Proxy & Registry Mirror
        UiKit.FormSection netSec = UiKit.formSection(activity, p, "网络代理与镜像加速源");
        netSummaryTv = UiKit.mono(activity, "", 11, p.MUTED);
        netSec.addRow(netSummaryTv);

        onlineCheck = new CheckBox(activity);
        onlineCheck.setText("允许 Linux 客体联网（修改后需重启 Linux 生效）");
        onlineCheck.setTextColor(p.FG);
        onlineCheck.setTextSize(12);
        netSec.addRow(onlineCheck);

        LinearLayout pModeRow = new LinearLayout(activity);
        pModeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] mLabels = {"自动(系统)", "手动代理", "直连(无代理)"};
        String[] mVals = {"auto", "manual", "none"};
        for (int i = 0; i < 3; i++) {
            final String mv = mVals[i];
            Button mb = UiKit.button(activity, p, mLabels[i], UiKit.BtnStyle.SECONDARY, true);
            mb.setOnClickListener(v -> { selectedProxyMode = mv; updateProxyModeUi(); });
            proxyModeBtns[i] = mb;
            pModeRow.addView(mb, UiKit.gapEnd(activity, 6));
        }
        netSec.addRow(UiKit.scrollableRow(activity, pModeRow));

        manualProxyRow = new LinearLayout(activity);
        manualProxyRow.setOrientation(LinearLayout.HORIZONTAL);
        manualProxyRow.setGravity(Gravity.CENTER_VERTICAL);
        proxyHostInput = UiKit.input(activity, p, "代理主机 (127.0.0.1)", true);
        manualProxyRow.addView(proxyHostInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f));
        proxyPortInput = UiKit.input(activity, p, "端口 (7890)", true);
        proxyPortInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams portLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f);
        portLp.setMarginStart(UiKit.dp(activity, 6));
        manualProxyRow.addView(proxyPortInput, portLp);

        Button clashBtn = UiKit.button(activity, p, "Clash 7890", UiKit.BtnStyle.SECONDARY, true);
        clashBtn.setOnClickListener(v -> { proxyHostInput.setText("127.0.0.1"); proxyPortInput.setText("7890"); });
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ml.setMarginStart(UiKit.dp(activity, 6));
        manualProxyRow.addView(clashBtn, ml);

        Button testProxyBtn = UiKit.button(activity, p, "测试代理", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        testProxyBtn.setOnClickListener(v -> host.onTestProxy(proxyHostInput.getText().toString().trim(), proxyPortInput.getText().toString().trim()));
        manualProxyRow.addView(testProxyBtn, ml);
        netSec.addRow(manualProxyRow);

        LinearLayout mirrorWrap = new LinearLayout(activity);
        mirrorWrap.setOrientation(LinearLayout.VERTICAL);
        mirrorWrap.addView(UiKit.text(activity, "Docker 镜像加速源（可选，写入 daemon.json）", 11, p.MUTED, false));
        LinearLayout mirrorRow = new LinearLayout(activity);
        mirrorRow.setOrientation(LinearLayout.HORIZONTAL);
        mirrorInput = UiKit.input(activity, p, "例如 https://docker.m.daocloud.io", true);
        mirrorRow.addView(mirrorInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button testMirrorBtn = UiKit.button(activity, p, "测试", UiKit.BtnStyle.SECONDARY, true);
        testMirrorBtn.setOnClickListener(v -> host.onTestMirror(mirrorInput.getText().toString().trim()));
        mirrorRow.addView(testMirrorBtn, ml);
        Button saveNetBtn = UiKit.button(activity, p, "保存网络配置", UiKit.BtnStyle.PRIMARY, true);
        saveNetBtn.setOnClickListener(v -> {
            int pt = 0;
            try { pt = Integer.parseInt(proxyPortInput.getText().toString().trim()); } catch (NumberFormatException ignored) {}
            host.onSaveNetwork(onlineCheck.isChecked(), selectedProxyMode,
                    proxyHostInput.getText().toString().trim(), pt, mirrorInput.getText().toString().trim());
        });
        mirrorRow.addView(saveNetBtn, ml);
        mirrorWrap.addView(mirrorRow, UiKit.gapTop(activity, 4));
        netSec.addRow(mirrorWrap);
        body.addView(netSec.wrapper, UiKit.gapTop(activity, 14));

        // Port Forward Quick Panel
        portForwardUi = new PortForwardUi(activity, p, host.activePortStore(), bg, ui, null);
        body.addView(portForwardUi.buildPanel(), UiKit.gapTop(activity, 14));

        // Diagnostics & Onboarding
        UiKit.FormSection diagSec = UiKit.formSection(activity, p, "诊断报告与使用向导");
        LinearLayout diagActRow = new LinearLayout(activity);
        diagActRow.setOrientation(LinearLayout.HORIZONTAL);
        Button viewDiagBtn = UiKit.button(activity, p, "查看脱敏诊断", UiKit.BtnStyle.SECONDARY, true);
        viewDiagBtn.setOnClickListener(v -> host.onShowRedactedDiagnostics(false));
        diagActRow.addView(viewDiagBtn, UiKit.gapEnd(activity, 8));
        Button copyDiagBtn = UiKit.button(activity, p, "复制脱敏诊断报告", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        copyDiagBtn.setOnClickListener(v -> host.onShowRedactedDiagnostics(true));
        diagActRow.addView(copyDiagBtn, UiKit.gapEnd(activity, 8));
        Button guideBtn = UiKit.button(activity, p, "使用向导与能力状态", UiKit.BtnStyle.SECONDARY, true);
        guideBtn.setOnClickListener(v -> host.onShowOnboardingGuide());
        diagActRow.addView(guideBtn);
        diagSec.addRow(UiKit.scrollableRow(activity, diagActRow));

        diagTv = UiKit.mono(activity, "正在检查…", 11, p.MUTED);
        diagSec.addRow(diagTv);
        body.addView(diagSec.wrapper, UiKit.gapTop(activity, 14));

        return body;
    }

    void loadState() {
        SharedPreferences prefs = host.prefs();
        selectedCpus = GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2));
        selectedMemMb = GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512));
        if (autoComposeCheck != null) autoComposeCheck.setChecked(prefs.getBoolean("auto_compose", false));
        updateVmResourceUi();

        if (onlineCheck != null) onlineCheck.setChecked(prefs.getBoolean("online", false));
        selectedProxyMode = prefs.getString("proxy_mode", "auto");
        if (proxyHostInput != null) proxyHostInput.setText(prefs.getString("proxy_host", "127.0.0.1"));
        int pt = prefs.getInt("proxy_port", 7890);
        if (proxyPortInput != null) proxyPortInput.setText(pt > 0 ? String.valueOf(pt) : "");
        if (mirrorInput != null) mirrorInput.setText(prefs.getString("registry_mirror", ""));
        updateProxyModeUi();
        refreshSummary();
    }

    void rebindInstance() {
        refreshSummary();
    }

    void refreshSummary() {
        SharedPreferences prefs = host.prefs();
        GuestFiles files = host.activeFiles();
        int cpus = GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2));
        int mem = GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512));
        boolean ac = prefs.getBoolean("auto_compose", false);
        ServerPolicy.ResourceProfile prof = ServerPolicy.ResourceProfile.match(cpus, mem);
        if (vmResSummaryTv != null) {
            vmResSummaryTv.setText("当前档位：" + prof.label + "（" + cpus + " 核 / " + mem + " MiB） · 开机自动部署 Compose=" + (ac ? "开启" : "关闭"));
        }
        boolean on = prefs.getBoolean("online", false);
        String mode = prefs.getString("proxy_mode", "auto");
        String ms = "manual".equals(mode) ? "手动代理" : ("none".equals(mode) ? "直连" : "跟随系统");
        if (netSummaryTv != null) netSummaryTv.setText("当前配置：" + (on ? "联网" : "离线") + " · 代理=" + ms);
        if (snapshotInfoTv != null && files != null) {
            snapshotInfoTv.setText(files.hasSnapshot()
                    ? "已有本地 " + GuestFiles.formatDiskSize(files.snapshotDiskSize()) + " 数据盘快照（停机后可恢复）"
                    : "暂无快照（停机后可创建）");
        }
        if (rootStatusTv != null) {
            RootManager.StateController rc = host.rootController();
            RootManager.RootSnapshot rs = rc != null ? rc.getCurrent() : null;
            boolean rootOk = rs != null && rs.verifiedInCurrentSession;
            rootStatusTv.setText("PHH Root：" + (rootOk ? "已验证授权" : "未授权/未检测")
                    + " · 容器运行时：" + ContainerRuntime.activeEngine().label
                    + " · 活跃实例：" + host.activeContext().displayName);
        }
        if (diskExpandUi != null) diskExpandUi.refresh();
        if (recoveryUi != null) recoveryUi.refresh();
        if (portForwardUi != null) portForwardUi.render();
        if (diagTv != null) diagTv.setText("六维健康状态：" + GuestService.health.summaryBadgeText());
        syncActionButtons();
    }

    void syncActionButtons() {
        boolean vmStopped = GuestService.idle();
        GuestFiles files = host.activeFiles();
        boolean hasDisk = files != null && files.validDisk();
        boolean hasSnap = files != null && files.hasSnapshot();
        UiKit.setBtnEnabled(snapCreateBtn, vmStopped && hasDisk, vmStopped ? "创建快照" : "停机后可快照");
        UiKit.setBtnEnabled(snapRestoreBtn, vmStopped && hasSnap);
        UiKit.setBtnEnabled(backupExportBtn, vmStopped && hasDisk);
        UiKit.setBtnEnabled(backupImportBtn, vmStopped);
        refreshGlobalUndoUi(vmStopped);
    }

    void refreshGlobalUndoUi(boolean vmStopped) {
        if (globalUndoInfoTv == null || host.activeFiles() == null) return;
        java.io.File undoDir = new java.io.File(host.activeFiles().home, "global_backup.undo");
        boolean exists = undoDir.isDirectory();
        if (exists) {
            long sz = computeDirBytes(undoDir);
            globalUndoInfoTv.setText("全局恢复撤销副本：" + GuestFiles.formatDiskSize(sz) + "（停机态可回退或清理释放空间）");
            globalUndoInfoTv.setVisibility(View.VISIBLE);
            UiKit.setBtnEnabled(globalUndoRollbackBtn, vmStopped);
            UiKit.setBtnEnabled(globalUndoClearBtn, vmStopped);
            if (globalUndoRollbackBtn != null) globalUndoRollbackBtn.setVisibility(View.VISIBLE);
            if (globalUndoClearBtn != null) globalUndoClearBtn.setVisibility(View.VISIBLE);
        } else {
            globalUndoInfoTv.setVisibility(View.GONE);
            if (globalUndoRollbackBtn != null) globalUndoRollbackBtn.setVisibility(View.GONE);
            if (globalUndoClearBtn != null) globalUndoClearBtn.setVisibility(View.GONE);
        }
    }

    private static long computeDirBytes(java.io.File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        java.io.File[] children = f.listFiles();
        if (children == null) return 0L;
        long total = 0L;
        for (java.io.File c : children) total += computeDirBytes(c);
        return total;
    }

    void setDiagText(String text) {
        if (diagTv != null) diagTv.setText(text);
    }

    private void updateVmResourceUi() {
        int[] cpuVals = {1, 2, 4};
        int[] memVals = {512, 768, 1024};
        ServerPolicy.ResourceProfile matched = ServerPolicy.ResourceProfile.match(selectedCpus, selectedMemMb);
        ServerPolicy.ResourceProfile[] profiles = ServerPolicy.ResourceProfile.values();
        for (int i = 0; i < profiles.length; i++) {
            if (vmProfileBtns[i] != null) styleSegButton(vmProfileBtns[i], profiles[i] == matched);
        }
        for (int i = 0; i < 3; i++) styleSegButton(vmCpuBtns[i], cpuVals[i] == selectedCpus);
        for (int i = 0; i < 3; i++) styleSegButton(vmMemBtns[i], memVals[i] == selectedMemMb);
    }

    private void updateProxyModeUi() {
        String[] mVals = {"auto", "manual", "none"};
        for (int i = 0; i < 3; i++) styleSegButton(proxyModeBtns[i], mVals[i].equals(selectedProxyMode));
        if (manualProxyRow != null) manualProxyRow.setVisibility("manual".equals(selectedProxyMode) ? View.VISIBLE : View.GONE);
    }

    private void styleSegButton(Button b, boolean selected) {
        if (b == null) return;
        b.setBackground(selected
                ? UiKit.rippleBg(UiKit.withAlpha(p.ACCENT, p.dark ? 45 : 26), UiKit.dp(activity, 8), p.ACCENT, UiKit.dp(activity, 1), p.ripple)
                : UiKit.rippleBg(p.CARD, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1), p.ripple));
        b.setTextColor(selected ? p.ACCENT : p.FG);
        b.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }
}
