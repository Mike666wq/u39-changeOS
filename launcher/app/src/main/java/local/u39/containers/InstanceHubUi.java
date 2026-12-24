package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 2.0 Unified Instances, Multi-Distro, Versioned Templates & Cross-Environment Hub UI.
 * Hosts 3 clean sub-tabs inside the "环境" navigation page:
 *   0: Linux 实例 (multi-instance registry, exclusive disk/port, safe switch)
 *   1: 发行版与模板 (SquashFS distro import + versioned ARM64 Compose templates)
 *   2: 跨环境入口 (1.7 UML / Debian Chroot / Android Host hub)
 */
final class InstanceHubUi {
    interface Callbacks {
        void onInstanceChanged();
        void onRequestImportDistro();
        void onImportTemplateToCompose(String name, String yaml);
        default void onImportTemplateToComposeWithEnv(String name, String yaml, String envContent) {
            onImportTemplateToCompose(name, yaml);
        }
        void onOpenUmlTerminal();
        void onOpenDebianTerminal();
        void onToggleUmlEngine();
    }

    private final Activity act;
    private final ThemePalette p;
    private final GuestFiles files;
    private final SharedPreferences prefs;
    private final ExecutorService bg;
    private final Handler ui;
    private final Callbacks cb;
    private final InstanceStore instanceStore;
    private final DistroStore distroStore;
    private final TemplateCatalog templateCatalog;
    private final RootManager.StateController rootController;
    private final EnvironmentUi crossEnvUi;
    private final RootManagerUi rootManagerUi;
    private final DevWorkspaceUi devWorkspaceUi;

    private int subTab = 0;
    private final Button[] subTabBtns = new Button[5];
    private final View[] subPanes = new View[5];
    private TextView activeBannerTv;
    private LinearLayout instancesListBox;
    private LinearLayout distrosListBox;
    private LinearLayout templateFilterBar;
    private LinearLayout templatesListBox;
    private String selectedTemplateCategory = "全部";
    private List<TemplateCatalog.TemplateEntry> cachedTemplates = Collections.emptyList();

    InstanceHubUi(Activity act, ThemePalette p, GuestFiles files, SharedPreferences prefs,
                  ExecutorService bg, Handler ui, RootManager.StateController sharedRootController, Callbacks cb) {
        this.act = act;
        this.p = p;
        this.files = files;
        this.prefs = prefs;
        this.bg = bg;
        this.ui = ui;
        this.cb = cb;
        this.instanceStore = new InstanceStore(files.home);
        this.distroStore = new DistroStore(files.home);
        this.templateCatalog = new TemplateCatalog(files.home);
        this.rootController = sharedRootController != null ? sharedRootController : new RootManager.StateController();
        this.crossEnvUi = new EnvironmentUi(act, p, files, prefs, bg, ui, rootController, new EnvironmentUi.HostCallbacks() {
            @Override public void onOpenUmlTerminal() { if (cb != null) cb.onOpenUmlTerminal(); }
            @Override public void onOpenDebianTerminal() { if (cb != null) cb.onOpenDebianTerminal(); }
            @Override public void onToggleUmlEngine() { if (cb != null) cb.onToggleUmlEngine(); }
            @Override public void onOpenRootManager() { selectSubTab(3); }
        });
        this.rootManagerUi = new RootManagerUi(act, p, prefs, bg, ui, rootController, null);
        this.devWorkspaceUi = new DevWorkspaceUi(act, p, files, bg, ui, new DevWorkspaceUi.Callbacks() {
            @Override public void onImportAgentTemplate(String name, String yaml) {
                if (cb != null) cb.onImportTemplateToCompose(name, yaml);
            }
            @Override public void onImportAgentTemplateWithEnv(String name, String yaml, String envContent) {
                if (cb != null) cb.onImportTemplateToComposeWithEnv(name, yaml, envContent);
            }
            @Override public void onOpenUmlTerminal() {
                if (cb != null) cb.onOpenUmlTerminal();
            }
        });
    }

    InstanceStore getInstanceStore() { return instanceStore; }
    DistroStore getDistroStore() { return distroStore; }

    View buildPage() {
        LinearLayout page = new LinearLayout(act);
        page.setOrientation(LinearLayout.VERTICAL);

        // Top sub-tab bar (v6.8.0 scrollable so all 5 tabs keep full width in portrait)
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 10), UiKit.dp(act, 16), UiKit.dp(act, 10));

        String[] names = {"Linux 实例", "发行版与模板", "跨环境入口", "Root 管理", "开发与性能"};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            Button b = UiKit.button(act, p, names[i], i == 0 ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            b.setOnClickListener(v -> selectSubTab(idx));
            bar.addView(b, UiKit.gapEnd(act, 8));
            subTabBtns[i] = b;
        }
        page.addView(UiKit.scrollableRow(act, bar));
        page.addView(UiKit.divider(act, p, false));

        FrameLayout host = new FrameLayout(act);
        subPanes[0] = buildInstancesPane();
        subPanes[1] = buildDistrosAndTemplatesPane();
        subPanes[2] = crossEnvUi.buildPage();
        subPanes[3] = rootManagerUi.buildPage();
        subPanes[4] = devWorkspaceUi.buildPage();
        for (View v : subPanes) {
            v.setVisibility(View.GONE);
            host.addView(v, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        page.addView(host, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        selectSubTab(0);
        return page;
    }

    private View buildInstancesPane() {
        ScrollView scroll = new ScrollView(act);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 14), UiKit.dp(act, 20), UiKit.dp(act, 24));

        LinearLayout header = new LinearLayout(act);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(UiKit.text(act, "多 Linux 实例管理（2.0）", 17, p.FG, true));
        activeBannerTv = UiKit.text(act, "每实例独占数据盘、端口与认证会话；停机态安全切换", 12, p.MUTED, false);
        col.addView(activeBannerTv, UiKit.gapTop(act, 2));
        header.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button addBtn = UiKit.button(act, p, "+ 新建实例", UiKit.BtnStyle.PRIMARY, true);
        addBtn.setOnClickListener(v -> showCreateInstanceDialog());
        header.addView(addBtn);
        body.addView(header);

        instancesListBox = new LinearLayout(act);
        instancesListBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(instancesListBox, UiKit.gapTop(act, 12));

        LinearLayout note = UiKit.panel(act, p);
        note.addView(UiKit.text(act, "资源隔离与内存保护说明", 13, p.FG, true));
        note.addView(UiKit.text(act,
                "1. 每个实例拥有独立 data.img 持久盘、独立本机端口（默认 39488，新建从 39500 起步）与独立随机 128-bit 会话令牌。\n"
                        + "2. 平板宿主内存为 4 GB，为防止 OOM 杀进程与磁盘损坏，切换或删除实例仅在 Linux 停机状态下开放。",
                12, p.MUTED, false), UiKit.gapTop(act, 4));
        body.addView(note, UiKit.gapTop(act, 12));

        scroll.addView(body);
        return scroll;
    }

    private View buildDistrosAndTemplatesPane() {
        ScrollView scroll = new ScrollView(act);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 14), UiKit.dp(act, 20), UiKit.dp(act, 24));

        // Section 1: Multi-Distro SquashFS
        LinearLayout dHead = new LinearLayout(act);
        dHead.setOrientation(LinearLayout.HORIZONTAL);
        dHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout dCol = new LinearLayout(act);
        dCol.setOrientation(LinearLayout.VERTICAL);
        dCol.addView(UiKit.text(act, "多发行版根文件系统（ARM64 SquashFS）", 16, p.FG, true));
        dCol.addView(UiKit.text(act, "内置 Alpine 3.24.2；支持导入自定义 Debian / Ubuntu 等 ARM64 .sq 镜像并校验魔数与 SHA-256", 12, p.MUTED, false), UiKit.gapTop(act, 2));
        dHead.addView(dCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button impBtn = UiKit.button(act, p, "+ 导入 .sq 发行版", UiKit.BtnStyle.SECONDARY, true);
        impBtn.setOnClickListener(v -> { if (cb != null) cb.onRequestImportDistro(); });
        dHead.addView(impBtn);
        body.addView(dHead);

        distrosListBox = new LinearLayout(act);
        distrosListBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(distrosListBox, UiKit.gapTop(act, 10));

        // Section 2: Versioned Template Ecosystem
        body.addView(UiKit.text(act, "版本化 ARM64 Compose 模板生态", 16, p.FG, true), UiKit.gapTop(act, 18));
        body.addView(UiKit.text(act, "内置经过 ARM64 校验的模板（含版本号、内存预估、环境变量向导与 YAML 预览），支持按分类快速筛选", 12, p.MUTED, false), UiKit.gapTop(act, 2));

        HorizontalScrollView filterScroll = new HorizontalScrollView(act);
        filterScroll.setHorizontalScrollBarEnabled(false);
        templateFilterBar = new LinearLayout(act);
        templateFilterBar.setOrientation(LinearLayout.HORIZONTAL);
        filterScroll.addView(templateFilterBar);
        body.addView(filterScroll, UiKit.gapTop(act, 8));

        templatesListBox = new LinearLayout(act);
        templatesListBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(templatesListBox, UiKit.gapTop(act, 8));

        scroll.addView(body);
        return scroll;
    }

    void selectSubTab(int idx) {
        subTab = idx;
        for (int i = 0; i < 5; i++) {
            subPanes[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            boolean sel = (i == idx);
            subTabBtns[i].setBackground(sel
                    ? UiKit.rippleBg(p.ACCENT, UiKit.dp(act, 6), 0, 0, p.ripple)
                    : UiKit.rippleBg(p.CARD, UiKit.dp(act, 6), p.EDGE, UiKit.dp(act, 1), p.ripple));
            subTabBtns[i].setTextColor(sel ? 0xFFFFFFFF : p.FG);
        }
        refreshCurrentSubTab();
    }

    void onEngineStateChanged() {
        if (subTab == 0) refreshInstances();
        else if (subTab == 2) crossEnvUi.refreshAll(false);
    }

    void refreshCurrentSubTab() {
        if (subTab == 0) refreshInstances();
        else if (subTab == 1) refreshDistrosAndTemplates();
        else if (subTab == 2) crossEnvUi.refreshAll(false);
        else if (subTab == 3) rootManagerUi.refreshReadOnly();
        else devWorkspaceUi.refresh();
    }

    void refreshInstances() {
        bg.execute(() -> {
            int defCpus = prefs.getInt("vm_cpus", 2);
            int defMem = prefs.getInt("vm_mem_mb", 512);
            try {
                List<InstanceStore.InstanceSpec> list = instanceStore.listInstances(defCpus, defMem);
                InstanceStore.InstanceSpec active = instanceStore.activeInstance(defCpus, defMem);
                List<DistroStore.DistroInfo> distros = distroStore.listDistros();
                Map<String, String> distroNames = new HashMap<>();
                for (DistroStore.DistroInfo d : distros) distroNames.put(d.id, d.name);
                ui.post(() -> renderInstances(list, active, distroNames, defCpus, defMem));
            } catch (IOException e) {
                ui.post(() -> Toast.makeText(act, "读取实例列表失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void renderInstances(List<InstanceStore.InstanceSpec> list, InstanceStore.InstanceSpec active,
                                 Map<String, String> distroNames, int defCpus, int defMem) {
        if (instancesListBox == null) return;
        instancesListBox.removeAllViews();
        int showCpus = active.isDefault() ? defCpus : active.cpus;
        int showMem = active.isDefault() ? defMem : active.memMb;
        if (activeBannerTv != null) {
            activeBannerTv.setText("当前活动实例：" + active.name + "（" + showCpus + " 核 / " + showMem
                    + " MiB · 端口 :" + active.webPort + " · 共 " + list.size() + " 个实例）");
        }
        boolean running = GuestService.running || GuestService.starting || GuestService.busy;

        for (InstanceStore.InstanceSpec s : list) {
            boolean isActive = s.id.equals(active.id);
            LinearLayout card = UiKit.panel(act, p);
            if (isActive) {
                card.setBackground(UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 16 : 8),
                        UiKit.dp(act, 10), UiKit.withAlpha(p.ACCENT, 90), UiKit.dp(act, 1)));
            }

            LinearLayout head = new LinearLayout(act);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(UiKit.dot(act, isActive ? p.ACCENT : p.MUTED, 9, 8));
            head.addView(UiKit.text(act, s.name + (s.isDefault() ? "（默认）" : ""), 15, p.FG, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(UiKit.badge(act, isActive ? "当前实例" : "待切换",
                    isActive ? p.ACCENT : p.MUTED,
                    UiKit.withAlpha(isActive ? p.ACCENT : p.EDGE, p.dark ? 45 : 30)));
            card.addView(head);

            int c = s.isDefault() ? defCpus : s.cpus;
            int m = s.isDefault() ? defMem : s.memMb;
            File disk = instanceStore.resolveDiskFile(s);
            String diskChip = disk.isFile()
                    ? String.format(Locale.US, "数据盘 %.1f GiB", disk.length() / (1024.0 * 1024.0 * 1024.0))
                    : "待初始化 2.0 GiB";
            String dName = distroNames.getOrDefault(s.distroId, s.distroId);

            LinearLayout chips = new LinearLayout(act);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            chips.setGravity(Gravity.CENTER_VERTICAL);
            chips.addView(UiKit.badge(act, dName, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(act, 6));
            chips.addView(UiKit.badge(act, c + " 核 / " + m + " MiB", p.ACCENT, UiKit.withAlpha(p.ACCENT, 28)), UiKit.gapEnd(act, 6));
            chips.addView(UiKit.badge(act, "主端口 :" + s.webPort, p.WARN, UiKit.withAlpha(p.WARN, 28)), UiKit.gapEnd(act, 6));
            chips.addView(UiKit.badge(act, diskChip, p.FG, UiKit.withAlpha(p.EDGE, 90)));
            card.addView(chips, UiKit.gapTop(act, 8));

            card.addView(UiKit.text(act, "实例 ID：" + s.id + "  ·  路径：" + disk.getAbsolutePath(), 11, p.MUTED, false),
                    UiKit.gapTop(act, 6));

            LinearLayout acts = new LinearLayout(act);
            acts.setOrientation(LinearLayout.HORIZONTAL);
            if (!isActive) {
                Button swBtn = UiKit.button(act, p, running ? "运行中禁止切换" : "设为当前实例", UiKit.BtnStyle.PRIMARY, true);
                UiKit.setBtnEnabled(swBtn, !running);
                swBtn.setOnClickListener(v -> switchInstance(s));
                acts.addView(swBtn, UiKit.gapEnd(act, 8));
            }
            if (!s.isDefault()) {
                Button delBtn = UiKit.button(act, p, "删除实例", UiKit.BtnStyle.GHOST, true);
                UiKit.setBtnEnabled(delBtn, !running);
                delBtn.setOnClickListener(v -> confirmDeleteInstance(s));
                acts.addView(delBtn);
            }
            if (acts.getChildCount() > 0) card.addView(acts, UiKit.gapTop(act, 8));

            instancesListBox.addView(card, UiKit.gapTop(act, 8));
        }
    }

    private void switchInstance(InstanceStore.InstanceSpec spec) {
        bg.execute(() -> {
            int defCpus = prefs.getInt("vm_cpus", 2);
            int defMem = prefs.getInt("vm_mem_mb", 512);
            try {
                instanceStore.setActiveInstance(spec.id, GuestService.running || GuestService.starting, defCpus, defMem);
                ui.post(() -> {
                    Toast.makeText(act, "已切换当前实例为「" + spec.name + "」", Toast.LENGTH_SHORT).show();
                    refreshInstances();
                    if (cb != null) cb.onInstanceChanged();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(act, e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void confirmDeleteInstance(InstanceStore.InstanceSpec spec) {
        new AlertDialog.Builder(act)
                .setTitle("删除实例「" + spec.name + "」")
                .setMessage("将永久删除该实例的独立数据盘 (" + spec.id + ")，不会影响默认实例和其他实例。确认删除？")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认删除", (d, w) -> bg.execute(() -> {
                    int defCpus = prefs.getInt("vm_cpus", 2);
                    int defMem = prefs.getInt("vm_mem_mb", 512);
                    try {
                        instanceStore.deleteInstance(spec.id, GuestService.running || GuestService.starting, defCpus, defMem);
                        ui.post(() -> {
                            Toast.makeText(act, "已删除实例「" + spec.name + "」", Toast.LENGTH_SHORT).show();
                            refreshInstances();
                            if (cb != null) cb.onInstanceChanged();
                        });
                    } catch (Exception e) {
                        ui.post(() -> Toast.makeText(act, e.getMessage(), Toast.LENGTH_LONG).show());
                    }
                }))
                .show();
    }

    private void showCreateInstanceDialog() {
        bg.execute(() -> {
            try {
                List<DistroStore.DistroInfo> distros = distroStore.listDistros();
                ui.post(() -> openCreateDialogWithDistros(distros));
            } catch (IOException e) {
                ui.post(() -> Toast.makeText(act, "读取发行版失败", Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void openCreateDialogWithDistros(List<DistroStore.DistroInfo> distros) {
        LinearLayout form = new LinearLayout(act);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 12), UiKit.dp(act, 20), UiKit.dp(act, 8));

        EditText nameEt = new EditText(act);
        nameEt.setHint("实例名称（例如：实验环境 / Python 开发）");
        nameEt.setText("实验实例");
        form.addView(nameEt);

        Spinner distroSpin = new Spinner(act);
        List<String> dLabels = new ArrayList<>();
        for (DistroStore.DistroInfo d : distros) dLabels.add(d.name + " (" + d.version + ")");
        distroSpin.setAdapter(new ArrayAdapter<>(act, android.R.layout.simple_spinner_dropdown_item, dLabels));
        form.addView(UiKit.text(act, "发行版镜像：", 12, p.MUTED, false), UiKit.gapTop(act, 8));
        form.addView(distroSpin);

        Spinner cpuSpin = new Spinner(act);
        cpuSpin.setAdapter(new ArrayAdapter<>(act, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"2 核", "4 核", "1 核"}));
        form.addView(UiKit.text(act, "CPU 核数：", 12, p.MUTED, false), UiKit.gapTop(act, 8));
        form.addView(cpuSpin);

        Spinner memSpin = new Spinner(act);
        memSpin.setAdapter(new ArrayAdapter<>(act, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"512 MiB", "768 MiB", "1024 MiB"}));
        form.addView(UiKit.text(act, "内存上限：", 12, p.MUTED, false), UiKit.gapTop(act, 8));
        form.addView(memSpin);

        new AlertDialog.Builder(act)
                .setTitle("新建独立 Linux 实例")
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton("创建", (d, w) -> {
                    String name = nameEt.getText().toString();
                    String distroId = distros.get(Math.max(0, distroSpin.getSelectedItemPosition())).id;
                    int[] cpuMap = {2, 4, 1};
                    int[] memMap = {512, 768, 1024};
                    int cpus = cpuMap[Math.max(0, cpuSpin.getSelectedItemPosition())];
                    int mem = memMap[Math.max(0, memSpin.getSelectedItemPosition())];
                    bg.execute(() -> {
                        int defCpus = prefs.getInt("vm_cpus", 2);
                        int defMem = prefs.getInt("vm_mem_mb", 512);
                        try {
                            InstanceStore.InstanceSpec created = instanceStore.createInstance(
                                    name, distroId, cpus, mem, defCpus, defMem);
                            ui.post(() -> {
                                Toast.makeText(act, "已创建实例「" + created.name + "」(:" + created.webPort + ")", Toast.LENGTH_SHORT).show();
                                refreshInstances();
                            });
                        } catch (Exception e) {
                            ui.post(() -> Toast.makeText(act, "创建失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .show();
    }

    void refreshDistrosAndTemplates() {
        bg.execute(() -> {
            try {
                List<DistroStore.DistroInfo> distros = distroStore.listDistros();
                List<TemplateCatalog.TemplateEntry> templates = templateCatalog.listAll();
                ui.post(() -> renderDistrosAndTemplates(distros, templates));
            } catch (IOException e) {
                ui.post(() -> Toast.makeText(act, "读取发行版/模板失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void renderDistrosAndTemplates(List<DistroStore.DistroInfo> distros,
                                           List<TemplateCatalog.TemplateEntry> templates) {
        if (distrosListBox != null) {
            distrosListBox.removeAllViews();
            int curMem = prefs.getInt("vm_mem_mb", 512);
            for (DistroStore.DistroInfo d : distros) {
                DistroSpec.CheckResult check = DistroSpec.evaluate(d, curMem);
                LinearLayout card = UiKit.panel(act, p);
                LinearLayout head = new LinearLayout(act);
                head.setOrientation(LinearLayout.HORIZONTAL);
                head.setGravity(Gravity.CENTER_VERTICAL);
                head.addView(UiKit.text(act, d.name + " · " + d.version, 14, p.FG, true),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                head.addView(UiKit.badge(act, d.arch.toUpperCase(Locale.US), p.ACCENT, UiKit.withAlpha(p.ACCENT, 30)), UiKit.gapEnd(act, 6));
                int stColor = !check.compatible ? p.ERROR : (check.memoryTight ? p.WARN : p.INFO);
                head.addView(UiKit.badge(act, check.compatible ? (check.memoryTight ? "内存偏紧" : "规范兼容") : "不兼容",
                        stColor, UiKit.withAlpha(stColor, 30)));
                card.addView(head);
                String sz = d.sizeBytes > 0 ? String.format(Locale.US, "%.1f MiB", d.sizeBytes / (1024.0 * 1024.0)) : "首次启动释放";
                String shaShort = d.sha256.length() > 16 ? d.sha256.substring(0, 16) + "…" : d.sha256;
                card.addView(UiKit.mono(act, "ID: " + d.id + " · 体积: " + sz + " · SHA-256: " + shaShort, 11, p.MUTED), UiKit.gapTop(act, 4));
                card.addView(UiKit.text(act, "兼容评估：" + check.summary, 11, stColor, false), UiKit.gapTop(act, 3));
                distrosListBox.addView(card, UiKit.gapTop(act, 6));
            }
            // 2.7 Multi-Distro Compatibility Specification card (Alpine / Debian / Ubuntu ARM64)
            LinearLayout specCard = UiKit.panel(act, p);
            LinearLayout sh = new LinearLayout(act);
            sh.setOrientation(LinearLayout.HORIZONTAL);
            sh.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout scol = new LinearLayout(act);
            scol.setOrientation(LinearLayout.VERTICAL);
            scol.addView(UiKit.text(act, "多发行版兼容规范（Alpine / Debian / Ubuntu ARM64）", 14, p.FG, true));
            scol.addView(UiKit.text(act, "统一 SquashFS (hsqs/sqsh) · /sbin/u39-init · u39pty · 架构/运行库/内存门槛规范", 11, p.MUTED, false), UiKit.gapTop(act, 2));
            sh.addView(scol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button specBtn = UiKit.button(act, p, "查看完整规范", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            specBtn.setOnClickListener(v -> {
                TextView tv = UiKit.mono(act, DistroSpec.buildFullSpecText(), 12, p.FG);
                tv.setPadding(UiKit.dp(act, 18), UiKit.dp(act, 12), UiKit.dp(act, 18), UiKit.dp(act, 12));
                tv.setTextIsSelectable(true);
                ScrollView sv = new ScrollView(act);
                sv.addView(tv);
                new AlertDialog.Builder(act, p.dialogTheme)
                        .setTitle("U39 ARM64 UML 多发行版兼容规范")
                        .setView(sv)
                        .setPositiveButton("关闭", null).show();
            });
            sh.addView(specBtn);
            specCard.addView(sh);
            distrosListBox.addView(specCard, UiKit.gapTop(act, 8));
        }

        cachedTemplates = templates == null ? Collections.emptyList() : templates;
        renderTemplateFilterBar();
        renderFilteredTemplates();
    }

    private void renderTemplateFilterBar() {
        if (templateFilterBar == null) return;
        templateFilterBar.removeAllViews();
        List<String> cats = TemplateCatalog.collectCategories(cachedTemplates);
        if (!cats.contains(selectedTemplateCategory)) selectedTemplateCategory = "全部";
        for (String cat : cats) {
            boolean active = cat.equals(selectedTemplateCategory);
            Button chip = UiKit.button(act, p, cat, active ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            chip.setOnClickListener(v -> {
                selectedTemplateCategory = cat;
                renderTemplateFilterBar();
                renderFilteredTemplates();
            });
            templateFilterBar.addView(chip, UiKit.gapEnd(act, 6));
        }
    }

    private void renderFilteredTemplates() {
        if (templatesListBox == null) return;
        templatesListBox.removeAllViews();
        for (TemplateCatalog.TemplateEntry t : cachedTemplates) {
            if (!"全部".equals(selectedTemplateCategory) && !selectedTemplateCategory.equals(t.category)) {
                continue;
            }
            LinearLayout card = UiKit.panel(act, p);
            LinearLayout head = new LinearLayout(act);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(UiKit.text(act, t.name, 14, p.FG, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(UiKit.badge(act, t.version + " · " + t.category, p.ACCENT, UiKit.withAlpha(p.ACCENT, 30)));
            card.addView(head);
            card.addView(UiKit.text(act, t.summary, 12, p.MUTED, false), UiKit.gapTop(act, 4));
            card.addView(UiKit.mono(act, "架构: " + t.arch + " · 建议内存 ≥" + t.minMemMb + " MiB · SHA-256: " + t.sha256.substring(0, 12) + "…", 11, p.MUTED), UiKit.gapTop(act, 3));

            List<TemplateCatalog.EnvVarSpec> envSpecs = TemplateCatalog.envSpecsForTemplate(t);
            String envSummary = TemplateCatalog.summarizeEnvRequirements(t);
            int envColor = envSpecs.isEmpty() ? p.INFO : p.WARN;
            card.addView(UiKit.text(act, envSummary, 11, envColor, !envSpecs.isEmpty()), UiKit.gapTop(act, 4));

            LinearLayout btnRow = new LinearLayout(act);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            Button useBtn = UiKit.button(act, p,
                    envSpecs.isEmpty() ? "导入到编排编辑器" : "配置环境变量并导入",
                    UiKit.BtnStyle.SECONDARY, true);
            useBtn.setOnClickListener(v -> {
                if (envSpecs.isEmpty()) {
                    if (cb != null) cb.onImportTemplateToCompose(t.name, t.yaml);
                } else {
                    showTemplateEnvGuideDialog(t, envSpecs);
                }
            });
            btnRow.addView(useBtn, UiKit.gapEnd(act, 6));

            if (!envSpecs.isEmpty()) {
                Button infoBtn = UiKit.button(act, p, "变量说明", UiKit.BtnStyle.GHOST, true);
                infoBtn.setOnClickListener(v -> {
                    TextView tv = UiKit.text(act, TemplateCatalog.buildEnvGuideText(envSpecs), 12, p.FG, false);
                    tv.setPadding(UiKit.dp(act, 18), UiKit.dp(act, 12), UiKit.dp(act, 18), UiKit.dp(act, 12));
                    tv.setTextIsSelectable(true);
                    new AlertDialog.Builder(act, p.dialogTheme)
                            .setTitle("环境变量说明 · " + t.name)
                            .setView(tv)
                            .setPositiveButton("去填写并导入", (d, w) -> showTemplateEnvGuideDialog(t, envSpecs))
                            .setNegativeButton("关闭", null)
                            .show();
                });
                btnRow.addView(infoBtn, UiKit.gapEnd(act, 6));
            }

            Button yamlBtn = UiKit.button(act, p, "预览 YAML", UiKit.BtnStyle.GHOST, true);
            yamlBtn.setOnClickListener(v -> {
                TextView tv = UiKit.mono(act, t.yaml, 11, p.FG);
                tv.setPadding(UiKit.dp(act, 18), UiKit.dp(act, 12), UiKit.dp(act, 18), UiKit.dp(act, 12));
                tv.setTextIsSelectable(true);
                ScrollView ysv = new ScrollView(act);
                ysv.addView(tv);
                new AlertDialog.Builder(act, p.dialogTheme)
                        .setTitle("YAML 预览 · " + t.name)
                        .setView(ysv)
                        .setPositiveButton(envSpecs.isEmpty() ? "导入到编排" : "配置环境变量并导入", (d, w) -> {
                            if (envSpecs.isEmpty()) {
                                if (cb != null) cb.onImportTemplateToCompose(t.name, t.yaml);
                            } else {
                                showTemplateEnvGuideDialog(t, envSpecs);
                            }
                        })
                        .setNegativeButton("关闭", null)
                        .show();
            });
            btnRow.addView(yamlBtn);

            card.addView(UiKit.scrollableRow(act, btnRow), UiKit.gapTop(act, 6));
            templatesListBox.addView(card, UiKit.gapTop(act, 6));
        }
    }

    private void showTemplateEnvGuideDialog(TemplateCatalog.TemplateEntry entry,
                                            List<TemplateCatalog.EnvVarSpec> specs) {
        ScrollView sv = new ScrollView(act);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(act, 18), UiKit.dp(act, 12), UiKit.dp(act, 18), UiKit.dp(act, 8));
        box.addView(UiKit.text(act,
                "以下环境变量将按项目隔离保存为 .env（chmod 600），绝不写死到 compose.yml 中：",
                12, p.MUTED, false));

        Map<String, EditText> inputs = new LinkedHashMap<>();
        for (TemplateCatalog.EnvVarSpec s : specs) {
            LinearLayout hdr = new LinearLayout(act);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);
            hdr.addView(UiKit.text(act, s.label + " (" + s.key + ")", 13, p.FG, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            int badgeColor = s.required ? p.ERROR : p.INFO;
            hdr.addView(UiKit.badge(act, s.required ? "必填" : "可选", badgeColor, UiKit.withAlpha(badgeColor, 28)));
            box.addView(hdr, UiKit.gapTop(act, 10));

            if (!s.howToGet.isEmpty()) {
                box.addView(UiKit.text(act, s.howToGet, 11, p.MUTED, false), UiKit.gapTop(act, 2));
            }
            String hint = s.defaultValue.isEmpty()
                    ? ("请输入 " + s.key + (s.required ? "（必填）" : "（可留空）"))
                    : ("默认：" + s.defaultValue);
            EditText et = UiKit.input(act, p, hint, false);
            if (!s.defaultValue.isEmpty()) et.setText(s.defaultValue);
            if (s.secret) {
                et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            }
            box.addView(et, UiKit.gapTop(act, 4));

            if (s.secret) {
                LinearLayout tools = new LinearLayout(act);
                tools.setOrientation(LinearLayout.HORIZONTAL);
                final boolean[] visible = { false };
                Button visBtn = UiKit.button(act, p, "显示", UiKit.BtnStyle.GHOST, true);
                visBtn.setOnClickListener(v -> {
                    visible[0] = !visible[0];
                    et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                            | (visible[0] ? android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                                    : android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD));
                    et.setSelection(et.getText().length());
                    visBtn.setText(visible[0] ? "隐藏" : "显示");
                });
                tools.addView(visBtn, UiKit.gapEnd(act, 6));

                Button pasteBtn = UiKit.button(act, p, "粘贴", UiKit.BtnStyle.GHOST, true);
                pasteBtn.setOnClickListener(v -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) act.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(act);
                        if (cs != null && cs.length() > 0) {
                            et.setText(cs.toString().trim());
                            et.setSelection(et.getText().length());
                            Toast.makeText(act, "已粘贴至 " + s.key, Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    Toast.makeText(act, "剪贴板为空", Toast.LENGTH_SHORT).show();
                });
                tools.addView(pasteBtn, UiKit.gapEnd(act, 6));

                if (s.key.contains("PASS") || s.key.contains("ADMIN_TOKEN")) {
                    Button genBtn = UiKit.button(act, p, "随机强密码", UiKit.BtnStyle.GHOST, true);
                    genBtn.setOnClickListener(v -> {
                        String pw = TemplateCatalog.generateStrongPassword(16);
                        et.setText(pw);
                        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                        visible[0] = true;
                        visBtn.setText("隐藏");
                        et.setSelection(pw.length());
                        Toast.makeText(act, "已生成 16 位随机密码", Toast.LENGTH_SHORT).show();
                    });
                    tools.addView(genBtn);
                }
                box.addView(tools, UiKit.gapTop(act, 2));
            }
            inputs.put(s.key, et);
        }
        sv.addView(box);

        AlertDialog dlg = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("配置环境变量 · " + entry.name)
                .setView(sv)
                .setPositiveButton("导入并保存 .env", null)
                .setNeutralButton("仅导入 YAML", (d, w) -> {
                    if (cb != null) cb.onImportTemplateToCompose(entry.name, entry.yaml);
                })
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        Button pos = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (pos != null) {
            pos.setOnClickListener(v -> {
                Map<String, String> vals = new LinkedHashMap<>();
                for (Map.Entry<String, EditText> kv : inputs.entrySet()) {
                    vals.put(kv.getKey(), kv.getValue().getText().toString().trim());
                }
                List<String> missing = TemplateCatalog.findMissingRequired(specs, vals);
                if (!missing.isEmpty()) {
                    Toast.makeText(act, "请先填写必填项：" + String.join("、", missing) + "（或点「仅导入 YAML」稍后再填）", Toast.LENGTH_LONG).show();
                    EditText firstMissing = inputs.get(missing.get(0));
                    if (firstMissing != null) firstMissing.requestFocus();
                    return;
                }
                String envContent = TemplateCatalog.buildEnvContent(entry.name, specs, vals);
                if (cb != null) cb.onImportTemplateToComposeWithEnv(entry.name, entry.yaml, envContent);
                dlg.dismiss();
            });
        }
    }
}
