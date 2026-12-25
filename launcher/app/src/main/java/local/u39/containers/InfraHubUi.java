package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * v7.0.0 Infra & Storage Hub UI (Finder-style /persist File Explorer + Docker Named Volumes).
 * Extracts file browsing, breadcrumb navigation, 64 KiB safe inline editing, and 4-state Docker
 * volume management out of MainActivity, routing all non-destructive inspectors into InspectorDrawer.
 */
final class InfraHubUi {

    interface Host {
        InspectorDrawer drawer();
        Arm64BuildWorkflow.BuildNode activeClusterNode();
        void onToggleEngine();
        void onRunDockerQuick(String cmd, String okMsg);
        void onShowRunContainerDrawer(String imageName, String mountSpec);
        void onShowTextViewer(String title, String body);
        void onRequestUploadFile();
        void onRequestDownloadFile(String suggestedName);
        void onVolumesChanged();
        void toast(String msg);
    }

    static final class BreadcrumbSegment {
        final String label;
        final String fullPath;

        BreadcrumbSegment(String label, String fullPath) {
            this.label = label;
            this.fullPath = fullPath;
        }
    }

    /** Pure-Java Finder breadcrumb builder: "/persist/apps/memos" -> [("/persist","/persist"), ("apps","/persist/apps"), ("memos","/persist/apps/memos")]. */
    static List<BreadcrumbSegment> buildBreadcrumbs(String rawPath) {
        List<BreadcrumbSegment> out = new ArrayList<>();
        String norm = FileManagerOps.normalizePath(rawPath);
        if (norm.isEmpty() || !norm.startsWith("/")) {
            norm = "/persist";
        }
        if ("/".equals(norm)) {
            out.add(new BreadcrumbSegment("/", "/"));
            return out;
        }
        String[] parts = norm.substring(1).split("/");
        StringBuilder acc = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String seg = parts[i];
            if (seg.isEmpty()) continue;
            acc.append('/').append(seg);
            String label = (i == 0) ? ("/" + seg) : seg;
            out.add(new BreadcrumbSegment(label, acc.toString()));
        }
        if (out.isEmpty()) {
            out.add(new BreadcrumbSegment("/persist", "/persist"));
        }
        return out;
    }

    static String formatFileBytes(long bytes) {
        if (bytes < 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    static String buildVolumeArchivePath(String volumeName) {
        String safe = (volumeName == null || volumeName.trim().isEmpty())
                ? "unnamed"
                : volumeName.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        return "/persist/backups/vol-" + safe + ".tar.gz";
    }

    static boolean isSafeInlineEditSize(long bytes) {
        return bytes >= 0 && bytes <= FileGuard.MAX_EDIT_BYTES;
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private int subTab = 0; // 0 = Finder /persist, 1 = Docker Named Volumes
    private String currentDir = "/persist";
    private List<DockerClient.VolumeInfo> cachedVolumes = Collections.emptyList();
    private VolumeRepository.Snapshot cachedVolumeSnapshot = null;

    private UiKit.SegmentedBar subSegBar;
    private TextView headerSubtitleTv;
    private LinearLayout locBar;
    private View dirPane;
    private View namedPane;
    private LinearLayout breadcrumbRow;
    private Button dirUpBtn, fileSearchBtn, fileMkdirBtn, fileNewFileBtn, fileUploadBtn, fileMountRunBtn, fileMultiBtn;
    private LinearLayout batchBar;
    private TextView batchCountTv;
    private boolean multiSelectMode = false;
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final Map<String, String> selectedNamesByPath = new LinkedHashMap<>();
    private List<DockerClient.FileEntry> lastRenderedEntries = Collections.emptyList();
    private String pendingDownloadPath = "";
    private LinearLayout dirList;
    private LinearLayout namedVolumesList;

    InfraHubUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
    }

    List<DockerClient.VolumeInfo> cachedVolumes() {
        return cachedVolumes;
    }

    String currentDir() {
        return currentDir;
    }

    List<DockerClient.FileEntry> lastRenderedEntries() {
        return lastRenderedEntries;
    }

    int activeSubTab() {
        return subTab;
    }

    void clearCachesOnStop() {
        cachedVolumes = Collections.emptyList();
        cachedVolumeSnapshot = null;
        renderVolumes();
        renderDir(Collections.emptyList());
    }

    void onClusterTargetChanged() {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        currentDir = ClusterContext.defaultBrowseDir(target);
        exitMultiSelect(false);
        if (headerSubtitleTv != null) {
            headerSubtitleTv.setText(remote
                    ? ("远端节点 " + target.name + " (" + target.host + ") · 远程文件浏览、64 KiB 编辑与 Docker 卷")
                    : "Finder 路径面包屑 · 64 KiB 安全内联编辑 · Docker 命名卷");
        }
        rebuildLocationStrip();
        cachedVolumes = Collections.emptyList();
        cachedVolumeSnapshot = null;
        if (ClusterExec.isTargetReady(target, GuestService.canSend())) {
            refreshCurrentSubTab();
        } else {
            renderDir(Collections.emptyList());
            renderVolumes();
        }
    }

    private void rebuildLocationStrip() {
        if (locBar == null) return;
        locBar.removeAllViews();
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        if (ClusterContext.isRemote(target)) {
            String homeDir = ClusterContext.defaultBrowseDir(target);
            String[][] locs = {
                    {"主目录", homeDir},
                    {"根目录 /", "/"},
                    {"/etc", "/etc"},
                    {"/opt", "/opt"},
                    {"/var/log", "/var/log"},
                    {"/tmp", "/tmp"}
            };
            for (String[] loc : locs) {
                Button lb = UiKit.button(activity, p, loc[0], UiKit.BtnStyle.SECONDARY, true);
                lb.setOnClickListener(v -> {
                    currentDir = loc[1];
                    refreshDir();
                });
                locBar.addView(lb, UiKit.gapEnd(activity, 6));
            }
            return;
        }
        for (FileManagerOps.StorageLocation loc : FileManagerOps.storageLocations()) {
            Button lb = UiKit.button(activity, p, loc.label, UiKit.BtnStyle.SECONDARY, true);
            lb.setOnClickListener(v -> {
                currentDir = loc.path;
                if (loc.autoCreate && GuestService.canSend()) {
                    String tok = GuestService.sessionToken;
                    bg.execute(() -> {
                        PtyClient.exec(tok, "mkdir -p " + DockerClient.shQuote(loc.path), 4000, null);
                        ui.post(this::refreshDir);
                    });
                } else {
                    refreshDir();
                }
            });
            locBar.addView(lb, UiKit.gapEnd(activity, 6));
        }
    }

    void refreshCurrentSubTab() {
        if (!ClusterExec.isTargetReady(host.activeClusterNode(), GuestService.canSend())) {
            renderDir(Collections.emptyList());
            renderVolumes();
            return;
        }
        if (subTab == 0) refreshDir();
        else refreshVolumes();
    }

    void refreshAll() {
        refreshVolumes();
        refreshDir();
    }

    void syncActionButtons() {
        boolean ready = ClusterExec.isTargetReady(host.activeClusterNode(), GuestService.canSend());
        UiKit.setBtnEnabled(fileSearchBtn, ready);
        UiKit.setBtnEnabled(fileMkdirBtn, ready);
        UiKit.setBtnEnabled(fileNewFileBtn, ready);
        UiKit.setBtnEnabled(fileUploadBtn, ready);
        UiKit.setBtnEnabled(fileMountRunBtn, ready);
        UiKit.setBtnEnabled(fileMultiBtn, ready);
    }

    View buildPage() {
        Arm64BuildWorkflow.BuildNode initTarget = host.activeClusterNode();
        currentDir = ClusterContext.defaultBrowseDir(initTarget);
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(p.BG);

        // Top macOS Finder-style header bar with Segmented Control + Refresh
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(p.CARD);
        header.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 10), UiKit.dp(activity, 16), UiKit.dp(activity, 10));

        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(activity, "存储与文件", 16, p.FG, true));
        headerSubtitleTv = UiKit.text(activity,
                ClusterContext.isRemote(initTarget)
                        ? ("远端节点 " + initTarget.name + " (" + initTarget.host + ") · 远程文件浏览、64 KiB 编辑与 Docker 卷")
                        : "Finder 路径面包屑 · 64 KiB 安全内联编辑 · Docker 命名卷",
                11, p.MUTED, false);
        titleCol.addView(headerSubtitleTv, UiKit.gapTop(activity, 2));
        topRow.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button refBtn = UiKit.button(activity, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        refBtn.setOnClickListener(v -> refreshCurrentSubTab());
        topRow.addView(refBtn);
        header.addView(topRow);

        subSegBar = UiKit.segmentedControl(activity, p,
                new String[]{"文件管理器 (/persist)", "Docker 命名卷"}, subTab, this::switchSubTab);
        header.addView(UiKit.scrollableRow(activity, subSegBar), UiKit.gapTop(activity, 8));
        page.addView(header);
        page.addView(UiKit.divider(activity, p, false));

        FrameLayout contentHost = new FrameLayout(activity);
        dirPane = buildDirPane();
        namedPane = buildNamedVolumesPane();
        namedPane.setVisibility(View.GONE);
        contentHost.addView(dirPane, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        contentHost.addView(namedPane, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        page.addView(contentHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private View buildDirPane() {
        LinearLayout pane = new LinearLayout(activity);
        pane.setOrientation(LinearLayout.VERTICAL);

        // Storage location quick jump strip
        HorizontalScrollView locScroll = new HorizontalScrollView(activity);
        locScroll.setHorizontalScrollBarEnabled(false);
        locScroll.setBackgroundColor(UiKit.headerBg(p));
        locBar = new LinearLayout(activity);
        locBar.setOrientation(LinearLayout.HORIZONTAL);
        locBar.setGravity(Gravity.CENTER_VERTICAL);
        locBar.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 6), UiKit.dp(activity, 14), UiKit.dp(activity, 6));
        rebuildLocationStrip();
        locScroll.addView(locBar);
        pane.addView(locScroll);
        pane.addView(UiKit.divider(activity, p, false));

        // Finder Breadcrumb Bar + Action Strip (two clean rows so portrait never crushes path)
        LinearLayout toolWrap = new LinearLayout(activity);
        toolWrap.setOrientation(LinearLayout.VERTICAL);
        toolWrap.setBackgroundColor(UiKit.headerBg(p));
        toolWrap.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 8), UiKit.dp(activity, 14), UiKit.dp(activity, 8));

        LinearLayout crumbOuter = new LinearLayout(activity);
        crumbOuter.setOrientation(LinearLayout.HORIZONTAL);
        crumbOuter.setGravity(Gravity.CENTER_VERTICAL);

        dirUpBtn = UiKit.button(activity, p, "↑ 上级", UiKit.BtnStyle.SECONDARY, true);
        dirUpBtn.setOnClickListener(v -> {
            Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
            if (ClusterContext.isRemote(target)) {
                if (!"/".equals(currentDir)) {
                    String parent = FileManagerOps.parentDir(currentDir);
                    currentDir = parent.isEmpty() ? "/" : parent;
                    refreshDir();
                }
            } else if (!"/persist".equals(currentDir) && !"/tmp".equals(currentDir)) {
                String parent = FileManagerOps.parentDir(currentDir);
                if (!parent.startsWith("/persist") && !parent.startsWith("/tmp")) parent = "/persist";
                currentDir = parent;
                refreshDir();
            }
        });
        crumbOuter.addView(dirUpBtn, UiKit.gapEnd(activity, 8));

        HorizontalScrollView crumbScroll = new HorizontalScrollView(activity);
        crumbScroll.setHorizontalScrollBarEnabled(false);
        breadcrumbRow = new LinearLayout(activity);
        breadcrumbRow.setOrientation(LinearLayout.HORIZONTAL);
        breadcrumbRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbScroll.addView(breadcrumbRow);
        crumbOuter.addView(crumbScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        toolWrap.addView(crumbOuter);

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        fileSearchBtn = UiKit.button(activity, p, "搜索", UiKit.BtnStyle.SECONDARY, true);
        fileSearchBtn.setOnClickListener(v -> openFileSearchDrawer());
        actions.addView(fileSearchBtn, UiKit.gapEnd(activity, 6));

        fileMkdirBtn = UiKit.button(activity, p, "+ 目录", UiKit.BtnStyle.SECONDARY, true);
        fileMkdirBtn.setOnClickListener(v -> openCreateDirDrawer(currentDir, this::refreshDir));
        actions.addView(fileMkdirBtn, UiKit.gapEnd(activity, 6));

        fileNewFileBtn = UiKit.button(activity, p, "+ 文件", UiKit.BtnStyle.SECONDARY, true);
        fileNewFileBtn.setOnClickListener(v -> openCreateFileDrawer(currentDir, this::refreshDir));
        actions.addView(fileNewFileBtn, UiKit.gapEnd(activity, 6));

        fileUploadBtn = UiKit.button(activity, p, "↑ 上传", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        fileUploadBtn.setOnClickListener(v -> {
            if (!ClusterExec.isTargetReady(host.activeClusterNode(), GuestService.canSend())) { host.toast("请先启动 Linux 虚拟机"); return; }
            host.onRequestUploadFile();
        });
        actions.addView(fileUploadBtn, UiKit.gapEnd(activity, 6));

        fileMultiBtn = UiKit.button(activity, p, "多选", UiKit.BtnStyle.SECONDARY, true);
        fileMultiBtn.setOnClickListener(v -> toggleMultiSelect());
        actions.addView(fileMultiBtn, UiKit.gapEnd(activity, 6));

        fileMountRunBtn = UiKit.button(activity, p, "▶ 挂载到容器…", UiKit.BtnStyle.PRIMARY, true);
        fileMountRunBtn.setOnClickListener(v -> {
            String mountSrc = "/persist".equals(FileManagerOps.normalizePath(currentDir))
                    ? "/persist/apps/my-app" : currentDir;
            if (!mountSrc.equals(currentDir)) {
                host.toast("已自动切换为独立业务目录 " + mountSrc + "（不默认暴露整个 /persist）");
            }
            host.onShowRunContainerDrawer("", mountSrc + ":/data:rw");
        });
        actions.addView(fileMountRunBtn);
        toolWrap.addView(UiKit.scrollableRow(activity, actions), UiKit.gapTop(activity, 8));

        pane.addView(toolWrap);

        batchBar = new LinearLayout(activity);
        batchBar.setOrientation(LinearLayout.HORIZONTAL);
        batchBar.setGravity(Gravity.CENTER_VERTICAL);
        batchBar.setBackgroundColor(UiKit.withAlpha(p.ACCENT, p.dark ? 34 : 20));
        batchBar.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 8), UiKit.dp(activity, 14), UiKit.dp(activity, 8));
        batchCountTv = UiKit.text(activity, "已选 0 项", 12, p.FG, true);
        batchBar.addView(batchCountTv, UiKit.gapEnd(activity, 10));
        LinearLayout batchBtns = new LinearLayout(activity);
        batchBtns.setOrientation(LinearLayout.HORIZONTAL);
        batchBtns.setGravity(Gravity.CENTER_VERTICAL);
        Button selAllBtn = UiKit.button(activity, p, "全选", UiKit.BtnStyle.SECONDARY, true);
        selAllBtn.setOnClickListener(v -> toggleSelectAllInCurrentDir());
        batchBtns.addView(selAllBtn, UiKit.gapEnd(activity, 6));
        Button batchTarBtn = UiKit.button(activity, p, "打包 .tar.gz", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        batchTarBtn.setOnClickListener(v -> promptBatchArchive());
        batchBtns.addView(batchTarBtn, UiKit.gapEnd(activity, 6));
        Button batchDelBtn = UiKit.button(activity, p, "批量删除", UiKit.BtnStyle.DANGER, true);
        batchDelBtn.setOnClickListener(v -> promptBatchDelete());
        batchBtns.addView(batchDelBtn, UiKit.gapEnd(activity, 6));
        Button batchCancelBtn = UiKit.button(activity, p, "取消", UiKit.BtnStyle.SECONDARY, true);
        batchCancelBtn.setOnClickListener(v -> exitMultiSelect(true));
        batchBtns.addView(batchCancelBtn);
        batchBar.addView(UiKit.scrollableRow(activity, batchBtns),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        batchBar.setVisibility(View.GONE);
        pane.addView(batchBar);

        pane.addView(UiKit.divider(activity, p, false));

        ScrollView scroll = new ScrollView(activity);
        dirList = new LinearLayout(activity);
        dirList.setOrientation(LinearLayout.VERTICAL);
        dirList.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 14));
        scroll.addView(dirList);
        pane.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        renderBreadcrumbs();
        return pane;
    }

    private View buildNamedVolumesPane() {
        LinearLayout pane = new LinearLayout(activity);
        pane.setOrientation(LinearLayout.VERTICAL);

        LinearLayout vbar = new LinearLayout(activity);
        vbar.setOrientation(LinearLayout.HORIZONTAL);
        vbar.setGravity(Gravity.CENTER_VERTICAL);
        vbar.setBackgroundColor(UiKit.headerBg(p));
        vbar.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 8), UiKit.dp(activity, 14), UiKit.dp(activity, 8));
        vbar.addView(UiKit.text(activity, "Docker 命名卷与容器引用状态（4 态实时核验）", 12, p.MUTED, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button createVolBtn = UiKit.button(activity, p, "+ 新建卷", UiKit.BtnStyle.PRIMARY, true);
        createVolBtn.setOnClickListener(v -> openCreateVolumeDrawer());
        vbar.addView(createVolBtn, UiKit.gapEnd(activity, 6));

        Button pruneVolBtn = UiKit.button(activity, p, "清理未使用", UiKit.BtnStyle.SECONDARY, true);
        pruneVolBtn.setOnClickListener(v -> promptPruneUnusedVolumes());
        vbar.addView(pruneVolBtn);
        pane.addView(vbar);
        pane.addView(UiKit.divider(activity, p, false));

        ScrollView volScroll = new ScrollView(activity);
        namedVolumesList = new LinearLayout(activity);
        namedVolumesList.setOrientation(LinearLayout.VERTICAL);
        namedVolumesList.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 14));
        volScroll.addView(namedVolumesList);
        pane.addView(volScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return pane;
    }

    private void switchSubTab(int sub) {
        subTab = sub;
        if (dirPane != null) dirPane.setVisibility(sub == 0 ? View.VISIBLE : View.GONE);
        if (namedPane != null) namedPane.setVisibility(sub == 1 ? View.VISIBLE : View.GONE);
        if (GuestService.canSend()) {
            if (sub == 0) refreshDir();
            else refreshVolumes();
        }
    }

    private void renderBreadcrumbs() {
        if (breadcrumbRow == null) return;
        breadcrumbRow.removeAllViews();
        List<BreadcrumbSegment> segs = buildBreadcrumbs(currentDir);
        for (int i = 0; i < segs.size(); i++) {
            final BreadcrumbSegment seg = segs.get(i);
            boolean isLast = (i == segs.size() - 1);
            TextView tv = UiKit.mono(activity, seg.label, 12, isLast ? p.FG : p.ACCENT);
            tv.setTypeface(Typeface.MONOSPACE, isLast ? Typeface.BOLD : Typeface.NORMAL);
            tv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 8), UiKit.dp(activity, 4));
            tv.setBackground(UiKit.roundBg(isLast ? p.CARD : UiKit.withAlpha(p.ACCENT, p.dark ? 28 : 18),
                    UiKit.dp(activity, 6), isLast ? p.EDGE : 0, UiKit.dp(activity, 1)));
            if (!isLast) {
                tv.setOnClickListener(v -> {
                    currentDir = seg.fullPath;
                    refreshDir();
                });
            }
            breadcrumbRow.addView(tv);
            if (!isLast) {
                TextView sep = UiKit.text(activity, "›", 13, p.MUTED, true);
                sep.setPadding(UiKit.dp(activity, 5), 0, UiKit.dp(activity, 5), 0);
                breadcrumbRow.addView(sep);
            }
        }
    }

    void refreshDir() {
        selectedPaths.clear();
        selectedNamesByPath.clear();
        syncBatchBar();
        renderBreadcrumbs();
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        if (dirUpBtn != null) {
            dirUpBtn.setEnabled(remote ? !"/".equals(currentDir) : (!"/persist".equals(currentDir) && !"/tmp".equals(currentDir)));
        }
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) {
            renderDir(Collections.emptyList());
            return;
        }
        String tok = GuestService.sessionToken;
        String path = currentDir;
        bg.execute(() -> {
            List<DockerClient.FileEntry> list = DockerClient.listDir(tok, target, path);
            ui.post(() -> {
                if (path.equals(currentDir)) renderDir(list);
            });
        });
    }

    private void renderDir(List<DockerClient.FileEntry> entries) {
        if (dirList == null) return;
        lastRenderedEntries = entries == null ? Collections.emptyList() : new ArrayList<>(entries);
        dirList.removeAllViews();
        if (!ClusterExec.isTargetReady(host.activeClusterNode(), GuestService.canSend())) {
            dirList.addView(UiKit.emptyState(activity, p, "Docker 引擎未启动",
                    "启动引擎后可直接浏览、搜索、压缩/解压与管理 /persist 下的应用与开发文件。",
                    "启动引擎", v -> host.onToggleEngine()));
            return;
        }
        if (entries.isEmpty()) {
            dirList.addView(UiKit.emptyState(activity, p, "空目录：" + currentDir,
                    "点击「+ 文件」创建文件，或切换上方存储分类快捷目录。", "+ 新建 index.html",
                    v -> openFileEditorDrawer(currentDir + "/index.html", this::refreshDir)));
            return;
        }
        boolean compact = UiKit.isCompact(activity);
        for (DockerClient.FileEntry e : entries) {
            String fullPath = ("/".equals(currentDir) ? "" : currentDir) + "/" + e.name;
            boolean protectedPath = ClusterContext.isRemote(host.activeClusterNode())
                    ? !LanClusterManager.isWritableRemotePath(fullPath)
                    : FileManagerOps.isProtectedPath(fullPath);
            boolean isSelected = multiSelectMode && selectedPaths.contains(fullPath);

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 10));
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10),
                    isSelected ? p.ACCENT : (protectedPath ? UiKit.withAlpha(p.WARN, 110) : p.EDGE),
                    UiKit.dp(activity, isSelected ? 2 : 1)));

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            CheckBox selCb = null;
            if (multiSelectMode) {
                selCb = new CheckBox(activity);
                selCb.setEnabled(!protectedPath);
                selCb.setChecked(isSelected);
                selCb.setOnClickListener(vv -> togglePathSelection(fullPath, e.name, protectedPath));
                top.addView(selCb, UiKit.gapEnd(activity, 6));
            }

            VectorIcon.Kind ik = protectedPath ? VectorIcon.Kind.SHIELD
                    : (e.isDir ? VectorIcon.Kind.FOLDER : VectorIcon.Kind.FILE);
            int iconColor = protectedPath ? p.WARN : (e.isDir ? p.ACCENT : p.MUTED);
            ImageView iv = VectorIcon.view(activity, ik, iconColor, 18);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiKit.dp(activity, 18), UiKit.dp(activity, 18));
            ilp.setMarginEnd(UiKit.dp(activity, 10));
            top.addView(iv, ilp);

            TextView nameTv = UiKit.mono(activity, e.name, 13, p.FG);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            top.addView(nameTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (protectedPath) {
                top.addView(UiKit.badge(activity, "受保护", p.WARN, UiKit.withAlpha(p.WARN, 34)), UiKit.gapEnd(activity, 6));
            } else if (!e.isDir) {
                top.addView(UiKit.badge(activity, formatFileBytes(e.size), p.MUTED, UiKit.withAlpha(p.MUTED, 28)),
                        UiKit.gapEnd(activity, (compact || multiSelectMode) ? 0 : 8));
            }

            if (multiSelectMode) {
                card.addView(top);
                card.setOnClickListener(v -> togglePathSelection(fullPath, e.name, protectedPath));
            } else {
                LinearLayout btnRow = new LinearLayout(activity);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setGravity(Gravity.CENTER_VERTICAL);

                Button openBtn = UiKit.button(activity, p, e.isDir ? "打开" : "编辑", UiKit.BtnStyle.SECONDARY, true);
                openBtn.setOnClickListener(v -> {
                    if (e.isDir) { currentDir = fullPath; refreshDir(); }
                    else openFileEditorDrawer(fullPath, this::refreshDir);
                });
                btnRow.addView(openBtn, UiKit.gapEnd(activity, 6));

                Button moreBtn = UiKit.button(activity, p, "⋮", UiKit.BtnStyle.SECONDARY, true);
                moreBtn.setContentDescription("更多操作 " + e.name);
                moreBtn.setMinWidth(UiKit.dp(activity, 36));
                moreBtn.setMinimumWidth(UiKit.dp(activity, 36));
                moreBtn.setOnClickListener(v -> showFileRowOverflowMenu(fullPath, e, protectedPath));
                btnRow.addView(moreBtn);

                if (compact) {
                    card.addView(top);
                    card.addView(UiKit.scrollableRow(activity, btnRow), UiKit.gapTop(activity, 8));
                } else {
                    top.addView(btnRow);
                    card.addView(top);
                }

                card.setOnClickListener(v -> {
                    if (e.isDir) { currentDir = fullPath; refreshDir(); }
                    else openFileInspectorDrawer(fullPath, e);
                });
            }

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = UiKit.dp(activity, 8);
            dirList.addView(card, rlp);
        }
        syncBatchBar();
    }

    private void toggleMultiSelect() {
        if (multiSelectMode) {
            exitMultiSelect(true);
        } else {
            multiSelectMode = true;
            selectedPaths.clear();
            selectedNamesByPath.clear();
            syncBatchBar();
            renderDir(lastRenderedEntries);
        }
    }

    private void exitMultiSelect(boolean rerender) {
        multiSelectMode = false;
        selectedPaths.clear();
        selectedNamesByPath.clear();
        syncBatchBar();
        if (rerender) renderDir(lastRenderedEntries);
    }

    private void togglePathSelection(String fullPath, String name, boolean protectedPath) {
        if (protectedPath) {
            host.toast("受保护路径不可加入批量操作");
            return;
        }
        if (selectedPaths.contains(fullPath)) {
            selectedPaths.remove(fullPath);
            selectedNamesByPath.remove(fullPath);
        } else {
            selectedPaths.add(fullPath);
            selectedNamesByPath.put(fullPath, name);
        }
        renderDir(lastRenderedEntries);
    }

    private void toggleSelectAllInCurrentDir() {
        boolean remote = ClusterContext.isRemote(host.activeClusterNode());
        List<String> eligiblePaths = new ArrayList<>();
        List<String> eligibleNames = new ArrayList<>();
        for (DockerClient.FileEntry e : lastRenderedEntries) {
            String fullPath = ("/".equals(currentDir) ? "" : currentDir) + "/" + e.name;
            boolean prot = remote ? !LanClusterManager.isWritableRemotePath(fullPath)
                    : FileManagerOps.isProtectedPath(fullPath);
            if (!prot) {
                eligiblePaths.add(fullPath);
                eligibleNames.add(e.name);
            }
        }
        if (eligiblePaths.isEmpty()) {
            host.toast("当前目录没有可批量操作的项目");
            return;
        }
        if (selectedPaths.size() >= eligiblePaths.size()) {
            selectedPaths.clear();
            selectedNamesByPath.clear();
        } else {
            selectedPaths.clear();
            selectedNamesByPath.clear();
            for (int i = 0; i < eligiblePaths.size(); i++) {
                selectedPaths.add(eligiblePaths.get(i));
                selectedNamesByPath.put(eligiblePaths.get(i), eligibleNames.get(i));
            }
        }
        renderDir(lastRenderedEntries);
    }

    private void syncBatchBar() {
        if (batchBar != null) {
            batchBar.setVisibility(multiSelectMode ? View.VISIBLE : View.GONE);
        }
        if (batchCountTv != null) {
            batchCountTv.setText("已选 " + selectedPaths.size() + " 项");
        }
        if (fileMultiBtn != null) {
            fileMultiBtn.setText(multiSelectMode ? "完成多选" : "多选");
        }
    }

    private void promptBatchArchive() {
        if (selectedNamesByPath.isEmpty()) {
            host.toast("请先勾选要打包的文件或目录");
            return;
        }
        final boolean remote = ClusterContext.isRemote(host.activeClusterNode());
        final String parentSnapshot = currentDir;
        final List<String> namesSnapshot = new ArrayList<>(selectedNamesByPath.values());
        EditText nameEt = UiKit.input(activity, p, "压缩包名（自动补 .tar.gz）", true);
        nameEt.setText("bundle-" + (System.currentTimeMillis() / 1000L) + ".tar.gz");
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("批量打包 " + namesSnapshot.size() + " 项")
                .setView(nameEt)
                .setPositiveButton("打包", (d, w) -> {
                    String archName = nameEt.getText().toString().trim();
                    String cmd;
                    try {
                        cmd = FileManagerOps.buildBatchArchiveCommand(parentSnapshot, namesSnapshot, archName, remote);
                    } catch (IllegalArgumentException ex) {
                        host.toast(ex.getMessage());
                        return;
                    }
                    String shownName = archName.toLowerCase(Locale.ROOT).endsWith(".tar.gz")
                            || archName.toLowerCase(Locale.ROOT).endsWith(".tgz")
                            ? archName : (archName + ".tar.gz");
                    exitMultiSelect(false);
                    runFileOp(cmd, "已打包为 " + shownName);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptBatchDelete() {
        if (selectedPaths.isEmpty()) {
            host.toast("请先勾选要删除的文件或目录");
            return;
        }
        final boolean remote = ClusterContext.isRemote(host.activeClusterNode());
        final List<String> pathsSnapshot = new ArrayList<>(selectedPaths);
        StringBuilder preview = new StringBuilder();
        int shown = 0;
        for (String sp : pathsSnapshot) {
            if (shown++ >= 5) {
                preview.append("\n… 以及另外 ").append(pathsSnapshot.size() - 5).append(" 项");
                break;
            }
            if (preview.length() > 0) preview.append('\n');
            preview.append("• ").append(sp);
        }
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("批量删除 " + pathsSnapshot.size() + " 项？")
                .setMessage("此操作将永久移除以下路径，不可恢复：\n" + preview)
                .setPositiveButton("删除", (d, w) -> {
                    String cmd;
                    try {
                        cmd = FileManagerOps.buildBatchDeleteCommand(pathsSnapshot, remote);
                    } catch (IllegalArgumentException ex) {
                        host.toast(ex.getMessage());
                        return;
                    }
                    exitMultiSelect(false);
                    runFileOp(cmd, "已批量删除 " + pathsSnapshot.size() + " 项");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFileRowOverflowMenu(String fullPath, DockerClient.FileEntry e, boolean protectedPath) {
        boolean canMount = e.isDir && !protectedPath;
        String[] items = canMount
                ? new String[]{"挂载到容器…", "详情与文件操作", "删除"}
                : new String[]{"详情与文件操作", "删除"};
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle((e.isDir ? "目录操作 · " : "文件操作 · ") + e.name)
                .setItems(items, (d, which) -> {
                    if (canMount) {
                        if (which == 0) host.onShowRunContainerDrawer("", fullPath + ":/data:rw");
                        else if (which == 1) openFileInspectorDrawer(fullPath, e);
                        else if (which == 2) confirmDeleteFile(fullPath);
                    } else {
                        if (which == 0) openFileInspectorDrawer(fullPath, e);
                        else if (which == 1) confirmDeleteFile(fullPath);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteFile(String fullPath) {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        if (remote ? !LanClusterManager.isWritableRemotePath(fullPath) : FileManagerOps.isProtectedPath(fullPath)) {
            host.toast("受保护的系统路径，禁止直接删除：" + fullPath);
            return;
        }
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("删除 " + fullPath + "？")
                .setMessage("此操作将永久移除目标文件或目录，不可恢复。")
                .setPositiveButton("删除", (d, w) -> {
                    String tok = GuestService.sessionToken;
                    bg.execute(() -> {
                        PtyClient.ExecResult r = DockerClient.deletePath(tok, target, fullPath);
                        ui.post(() -> {
                            host.toast(r.exitCode == 0 ? "已删除" : r.output);
                            refreshDir();
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** InspectorDrawer: File / Directory Properties + Actions (Rename / Copy / Move / Compress / Extract / Chmod / Download). */
    private void openFileInspectorDrawer(String fullPath, DockerClient.FileEntry e) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        boolean protectedPath = remote
                ? !LanClusterManager.isWritableRemotePath(fullPath)
                : FileManagerOps.isProtectedPath(fullPath);
        boolean isArch = !e.isDir && FileManagerOps.isArchiveFile(e.name);

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        // Overview card
        LinearLayout metaCard = new LinearLayout(activity);
        metaCard.setOrientation(LinearLayout.VERTICAL);
        metaCard.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        metaCard.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));
        final String baseMetaText = "类型：" + (e.isDir ? "目录" : "文件")
                + (e.isDir ? "" : " · 大小 " + formatFileBytes(e.size))
                + (protectedPath ? " · 受保护系统路径" : "");
        TextView metaTv = UiKit.text(activity, baseMetaText, 12, protectedPath ? p.WARN : p.FG, true);
        metaCard.addView(metaTv);
        TextView pathTv = UiKit.mono(activity, fullPath, 11, p.MUTED);
        pathTv.setTextIsSelectable(true);
        metaCard.addView(pathTv, UiKit.gapTop(activity, 4));
        body.addView(metaCard);

        // Live stat properties block
        body.addView(UiKit.text(activity, "属性、权限与属主 (stat)", 12, p.MUTED, true), UiKit.gapTop(activity, 12));
        TextView statTv = UiKit.mono(activity, "正在读取属性…", 11, p.terminalText);
        statTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        statTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        statTv.setTextIsSelectable(true);
        body.addView(statTv, UiKit.gapTop(activity, 6));

        // Inline Rename / Copy / Move / Archive section
        body.addView(UiKit.text(activity, "文件操作", 12, p.MUTED, true), UiKit.gapTop(activity, 14));

        EditText targetEt = UiKit.input(activity, p, "新名称（重命名）或目标绝对路径（复制/移动）", true);
        targetEt.setText(e.name);
        body.addView(targetEt, UiKit.gapTop(activity, 6));

        LinearLayout opRow1 = new LinearLayout(activity);
        opRow1.setOrientation(LinearLayout.HORIZONTAL);
        Button renameBtn = UiKit.button(activity, p, "重命名", UiKit.BtnStyle.SECONDARY, true);
        renameBtn.setOnClickListener(v -> {
            if (protectedPath) { host.toast("受保护路径禁止重命名"); return; }
            String nn = targetEt.getText().toString().trim();
            String err = FileManagerOps.validateName(nn);
            if (err != null) { host.toast(err); return; }
            drawer.close();
            runFileOp(FileManagerOps.buildRenameCommand(fullPath, nn), "已重命名为 " + nn);
        });
        opRow1.addView(renameBtn, UiKit.gapEnd(activity, 6));

        Button copyBtn = UiKit.button(activity, p, "复制到路径", UiKit.BtnStyle.SECONDARY, true);
        copyBtn.setOnClickListener(v -> {
            String dst = targetEt.getText().toString().trim();
            if (!dst.startsWith("/")) dst = currentDir + "/" + dst;
            if (FileManagerOps.isProtectedPath(dst)) { host.toast("目标路径属于受保护目录"); return; }
            drawer.close();
            runFileOp(FileManagerOps.buildCopyCommand(fullPath, dst), "已复制到 " + dst);
        });
        opRow1.addView(copyBtn, UiKit.gapEnd(activity, 6));

        Button moveBtn = UiKit.button(activity, p, "移动到路径", UiKit.BtnStyle.SECONDARY, true);
        moveBtn.setOnClickListener(v -> {
            if (protectedPath) { host.toast("受保护路径禁止移动"); return; }
            String dst = targetEt.getText().toString().trim();
            if (!dst.startsWith("/")) dst = currentDir + "/" + dst;
            if (FileManagerOps.isProtectedPath(dst)) { host.toast("目标路径属于受保护目录"); return; }
            drawer.close();
            runFileOp(FileManagerOps.buildMoveCommand(fullPath, dst), "已移动到 " + dst);
        });
        opRow1.addView(moveBtn);
        body.addView(UiKit.scrollableRow(activity, opRow1), UiKit.gapTop(activity, 8));

        LinearLayout opRow2 = new LinearLayout(activity);
        opRow2.setOrientation(LinearLayout.HORIZONTAL);
        Button tarBtn = UiKit.button(activity, p, "压缩为 .tar.gz", UiKit.BtnStyle.SECONDARY, true);
        tarBtn.setOnClickListener(v -> {
            drawer.close();
            runFileOp(FileManagerOps.buildCompressTarGzCommand(fullPath), "已压缩为 " + e.name + ".tar.gz");
        });
        opRow2.addView(tarBtn, UiKit.gapEnd(activity, 6));

        if (isArch) {
            Button extractBtn = UiKit.button(activity, p, "解压到当前目录", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            extractBtn.setOnClickListener(v -> {
                drawer.close();
                runFileOp(FileManagerOps.buildExtractCommand(fullPath, currentDir), "已解压到 " + currentDir);
            });
            opRow2.addView(extractBtn, UiKit.gapEnd(activity, 6));
        }
        if (e.isDir && !protectedPath) {
            Button mountBtn = UiKit.button(activity, p, "挂载到容器…", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            mountBtn.setOnClickListener(v -> {
                drawer.close();
                host.onShowRunContainerDrawer("", fullPath + ":/data:rw");
            });
            opRow2.addView(mountBtn);
        }
        body.addView(UiKit.scrollableRow(activity, opRow2), UiKit.gapTop(activity, 6));

        // v7.6.0 chmod permission editor
        body.addView(UiKit.text(activity, "修改权限 (chmod)", 12, p.MUTED, true), UiKit.gapTop(activity, 12));
        LinearLayout chmodRow = new LinearLayout(activity);
        chmodRow.setOrientation(LinearLayout.HORIZONTAL);
        chmodRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText chmodEt = UiKit.input(activity, p, "八进制如 644", true);
        chmodEt.setText(e.isDir ? "755" : "644");
        chmodRow.addView(chmodEt, new LinearLayout.LayoutParams(UiKit.dp(activity, 88), LinearLayout.LayoutParams.WRAP_CONTENT));
        for (String preset : new String[]{"644", "755", "600"}) {
            Button chip = UiKit.button(activity, p, preset, UiKit.BtnStyle.SECONDARY, true);
            chip.setOnClickListener(v -> chmodEt.setText(preset));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.setMarginStart(UiKit.dp(activity, 4));
            chmodRow.addView(chip, clp);
        }
        Button chmodApplyBtn = UiKit.button(activity, p, "应用 chmod", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        chmodApplyBtn.setOnClickListener(v -> {
            if (protectedPath) { host.toast("受保护路径禁止修改权限"); return; }
            String rawCmd;
            try {
                rawCmd = ServerOpsToolbox.rawChmodScript(target, fullPath, chmodEt.getText().toString());
            } catch (IllegalArgumentException ex) {
                host.toast(ex.getMessage());
                return;
            }
            if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { host.toast("请先启动 Linux 虚拟机"); return; }
            String tok = GuestService.sessionToken;
            bg.execute(() -> {
                PtyClient.ExecResult r = ClusterExec.exec(tok, target, rawCmd, remote ? 12000 : 8000, null);
                boolean ok = r.exitCode == 0 && r.output != null && r.output.contains("U39_CHMOD_OK");
                ui.post(() -> {
                    host.toast(ok ? ("已修改权限为 " + chmodEt.getText().toString().trim()) : ("chmod 失败：" + r.output));
                    if (ok) openFileInspectorDrawer(fullPath, e);
                });
            });
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.setMarginStart(UiKit.dp(activity, 6));
        chmodRow.addView(chmodApplyBtn, alp);
        body.addView(UiKit.scrollableRow(activity, chmodRow), UiKit.gapTop(activity, 6));

        // Sticky footer
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        if (!e.isDir) {
            Button dlBtn = UiKit.button(activity, p, "↓ 下载", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            dlBtn.setOnClickListener(v -> {
                if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { host.toast("请先启动 Linux 虚拟机"); return; }
                long maxBytes = remote ? NativeSshManager.MAX_SFTP_BYTES : ServerOpsToolbox.MAX_TRANSFER_BYTES;
                if (e.size > maxBytes) {
                    host.toast("文件超过安全下载上限（" + formatFileBytes(maxBytes) + "）");
                    return;
                }
                pendingDownloadPath = fullPath;
                host.onRequestDownloadFile(e.name);
            });
            footer.addView(dlBtn, UiKit.gapEnd(activity, 6));
            Button editBtn = UiKit.button(activity, p, "内联编辑", UiKit.BtnStyle.PRIMARY, true);
            editBtn.setOnClickListener(v -> openFileEditorDrawer(fullPath, this::refreshDir));
            footer.addView(editBtn, UiKit.gapEnd(activity, 6));
        } else {
            Button enterBtn = UiKit.button(activity, p, "进入目录", UiKit.BtnStyle.PRIMARY, true);
            enterBtn.setOnClickListener(v -> {
                drawer.close();
                currentDir = fullPath;
                refreshDir();
            });
            footer.addView(enterBtn, UiKit.gapEnd(activity, 8));
        }
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);

        final String targetId = "file:" + fullPath;
        final long sessionTok = drawer.open(targetId, e.name, fullPath, body, footer, true, null);

        if (ClusterExec.isTargetReady(target, GuestService.canSend())) {
            String tok = GuestService.sessionToken;
            bg.execute(() -> {
                PtyClient.ExecResult r = ClusterExec.exec(tok, target, FileManagerOps.buildPropertiesCommand(fullPath), remote ? 10000 : 6000, null);
                String out = (r.output == null || r.output.trim().isEmpty()) ? "(无属性输出)" : r.output.trim();
                String duSize = e.isDir ? FileManagerOps.parseDirUsageFromPropertiesOutput(out) : "";
                ui.post(() -> {
                    if (drawer.isSessionActive(sessionTok, targetId)) {
                        statTv.setText(out);
                        if (!duSize.isEmpty()) {
                            metaTv.setText(baseMetaText + " · 占用 " + duSize);
                        }
                    }
                });
            });
        } else {
            statTv.setText("Linux 虚拟机未运行，无法读取属性。");
        }
    }

    /** v8.0.0 Native SFTP Upload (remote, up to 16 MiB) / Chunked Upload (local UML, up to 4 MiB). */
    void handleUploadUri(Uri uri, String displayName) {
        final Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        final boolean remote = ClusterContext.isRemote(target);
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { host.toast("请先启动 Linux 虚拟机"); return; }
        final String tok = GuestService.sessionToken;
        final String dir = currentDir;
        String safeName = displayName == null ? "" : displayName.trim();
        if (safeName.isEmpty() || FileManagerOps.validateName(safeName) != null) {
            safeName = "upload-" + System.currentTimeMillis();
        }
        final String finalName = safeName;
        final String destPath = ("/".equals(dir) ? "" : dir) + "/" + finalName;
        final String tmpPath = destPath + ".u39up." + (System.currentTimeMillis() % 100000);
        final int maxBytes = remote ? NativeSshManager.MAX_SFTP_BYTES : ServerOpsToolbox.MAX_TRANSFER_BYTES;

        host.toast("正在上传 " + finalName + " → " + dir + " …");
        bg.execute(() -> {
            byte[] payload;
            try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
                if (in == null) { ui.post(() -> host.toast("无法读取所选文件")); return; }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (bos.size() + n > maxBytes) {
                        ui.post(() -> host.toast("文件超过 " + (maxBytes / (1024 * 1024)) + " MiB 安全传输上限"));
                        return;
                    }
                    bos.write(buf, 0, n);
                }
                payload = bos.toByteArray();
            } catch (Exception ex) {
                ui.post(() -> host.toast("读取本地文件失败：" + ex.getMessage()));
                return;
            }
            if (payload.length == 0) {
                ui.post(() -> host.toast("所选文件为空"));
                return;
            }
            if (remote) {
                try {
                    NativeSshManager.shared().sftpUpload(target, destPath, payload);
                    ui.post(() -> {
                        host.toast("✓ SFTP 已上传 " + finalName + " (" + formatFileBytes(payload.length) + ")");
                        refreshDir();
                    });
                } catch (Exception ex) {
                    ui.post(() -> host.toast("SFTP 上传失败：" + ex.getMessage()));
                }
                return;
            }
            try {
                String sha = FileGuard.sha256Hex(payload);
                PtyClient.ExecResult initR = PtyClient.exec(tok,
                        ServerOpsToolbox.buildTransferUploadInitCommand(target, tmpPath), 12000, null);
                if (initR.exitCode != 0 || initR.output == null || !initR.output.contains("U39_XFER_INIT_OK")) {
                    ui.post(() -> host.toast("初始化上传失败：" + initR.output));
                    return;
                }
                int offset = 0;
                while (offset < payload.length) {
                    int end = Math.min(payload.length, offset + ServerOpsToolbox.TRANSFER_CHUNK_BYTES);
                    byte[] chunk = Arrays.copyOfRange(payload, offset, end);
                    PtyClient.ExecResult cr = PtyClient.exec(tok,
                            ServerOpsToolbox.buildTransferUploadChunkCommand(target, tmpPath, chunk), 15000, null);
                    if (cr.exitCode != 0) {
                        ui.post(() -> host.toast("上传分片失败：" + cr.output));
                        return;
                    }
                    offset = end;
                }
                PtyClient.ExecResult finR = PtyClient.exec(tok,
                        ServerOpsToolbox.buildTransferUploadCommitCommand(target, tmpPath, destPath, sha), 15000, null);
                boolean ok = finR.exitCode == 0 && finR.output != null && finR.output.contains("U39_XFER_OK");
                ui.post(() -> {
                    host.toast(ok
                            ? ("✓ 已上传 " + finalName + " (" + formatFileBytes(payload.length) + "，SHA-256 校验通过)")
                            : ("上传校验失败：" + finR.output));
                    if (ok) refreshDir();
                });
            } catch (Exception ex) {
                ui.post(() -> host.toast("上传失败：" + ex.getMessage()));
            }
        });
    }

    /** v8.0.0 Native SFTP Download (remote, up to 16 MiB) / Streaming Base64 Download (local UML). */
    void handleDownloadUri(Uri uri) {
        final String path = pendingDownloadPath;
        if (path == null || path.isEmpty()) { host.toast("未指定待下载文件"); return; }
        final Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        final boolean remote = ClusterContext.isRemote(target);
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { host.toast("请先启动 Linux 虚拟机"); return; }
        final String tok = GuestService.sessionToken;
        host.toast("正在下载 " + FileManagerOps.baseName(path) + " …");
        bg.execute(() -> {
            if (remote) {
                try {
                    byte[] data = NativeSshManager.shared().sftpDownload(target, path, NativeSshManager.MAX_SFTP_BYTES);
                    try (OutputStream out = activity.getContentResolver().openOutputStream(uri)) {
                        if (out == null) { ui.post(() -> host.toast("无法写入目标文件")); return; }
                        out.write(data);
                        out.flush();
                    }
                    ui.post(() -> host.toast("✓ SFTP 已下载 " + FileManagerOps.baseName(path)
                            + " (" + formatFileBytes(data.length) + ")"));
                } catch (Exception ex) {
                    ui.post(() -> host.toast("SFTP 下载失败：" + ex.getMessage()));
                }
                return;
            }
            final ServerOpsToolbox.TransferDownloadMeta[] metaHolder = new ServerOpsToolbox.TransferDownloadMeta[1];
            final boolean[] inData = {false};
            final StringBuilder b64 = new StringBuilder();
            final String[] errLine = {null};
            String cmd;
            try {
                cmd = ServerOpsToolbox.buildTransferDownloadCommand(target, path);
            } catch (IllegalArgumentException ex) {
                ui.post(() -> host.toast(ex.getMessage()));
                return;
            }
            PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 60000, line -> {
                String t = line == null ? "" : line.trim();
                if (t.startsWith("U39_DL_ERR:")) {
                    errLine[0] = t.substring("U39_DL_ERR:".length()).trim();
                } else if (t.startsWith("U39_DL_META|")) {
                    metaHolder[0] = ServerOpsToolbox.parseTransferDownloadMeta(t);
                } else if ("U39_DL_BEGIN".equals(t)) {
                    inData[0] = true;
                } else if ("U39_DL_END".equals(t)) {
                    inData[0] = false;
                } else if (inData[0] && b64.length() < 6 * 1024 * 1024) {
                    b64.append(t);
                }
            });
            if (errLine[0] != null) {
                ui.post(() -> host.toast("下载被拒绝：" + errLine[0]));
                return;
            }
            ServerOpsToolbox.TransferDownloadMeta meta = metaHolder[0];
            if (r.exitCode != 0 || meta == null) {
                ui.post(() -> host.toast("下载失败：未收到完整文件元数据"));
                return;
            }
            byte[] decoded;
            try {
                decoded = Base64.getMimeDecoder().decode(b64.toString());
            } catch (IllegalArgumentException ex) {
                ui.post(() -> host.toast("下载内容 Base64 解码失败"));
                return;
            }
            String gotSha = FileGuard.sha256Hex(decoded);
            if (!gotSha.equalsIgnoreCase(meta.sha256)) {
                ui.post(() -> host.toast("下载 SHA-256 校验不一致，已丢弃"));
                return;
            }
            try (OutputStream out = activity.getContentResolver().openOutputStream(uri)) {
                if (out == null) { ui.post(() -> host.toast("无法写入目标文件")); return; }
                out.write(decoded);
                out.flush();
                ui.post(() -> host.toast("✓ 已下载 " + FileManagerOps.baseName(path)
                        + " (" + formatFileBytes(decoded.length) + "，SHA-256 校验通过)"));
            } catch (Exception ex) {
                ui.post(() -> host.toast("保存本地文件失败：" + ex.getMessage()));
            }
        });
    }

    /** InspectorDrawer: 64 KiB Safe Inline File Editor with sticky Save/Close footer. */
    void openFileEditorDrawer(String filePath, Runnable onSaved) {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { host.toast("请先启动 Linux 虚拟机"); return; }
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        LinearLayout loadingBox = new LinearLayout(activity);
        loadingBox.setOrientation(LinearLayout.VERTICAL);
        TextView statusTv = UiKit.text(activity, "正在校验 UTF-8 与文件大小（上限 64 KiB）…", 12, p.MUTED, false);
        loadingBox.addView(statusTv);

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);

        final String targetId = "edit:" + filePath;
        final long sessionTok = drawer.open(targetId, "编辑 · " + FileManagerOps.baseName(filePath),
                filePath, loadingBox, footer, true, null);

        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            FileGuard.FileReadResult r = DockerClient.readFileSafe(tok, target, filePath);
            ui.post(() -> {
                if (!drawer.isSessionActive(sessionTok, targetId)) return;
                loadingBox.removeAllViews();
                if (!r.errorMessage.isEmpty()) {
                    loadingBox.addView(UiKit.text(activity, r.errorMessage, 12,
                            r.isEditable() ? p.ACCENT : p.ERROR, true));
                } else {
                    loadingBox.addView(UiKit.text(activity,
                            "大小: " + r.actualSize + " 字节（UTF-8 校验通过，安全内联上限 64 KiB）",
                            11, p.SUCCESS, false));
                }
                EditText ed = new EditText(activity);
                ed.setTypeface(Typeface.MONOSPACE);
                ed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                ed.setTextColor(p.terminalText);
                ed.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                ed.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
                ed.setMinLines(14);
                ed.setGravity(Gravity.TOP | Gravity.START);
                ed.setText(r.content == null ? "" : r.content);
                if (!r.isEditable()) {
                    ed.setKeyListener(null);
                    ed.setTextIsSelectable(true);
                }
                loadingBox.addView(ed, UiKit.gapTop(activity, 8));

                LinearLayout newFooter = new LinearLayout(activity);
                newFooter.setOrientation(LinearLayout.HORIZONTAL);
                newFooter.setGravity(Gravity.END);
                if (r.isEditable()) {
                    long expSz = r.status == FileGuard.ReadStatus.NOT_FOUND ? -1 : r.actualSize;
                    long expMt = r.status == FileGuard.ReadStatus.NOT_FOUND ? -1 : r.mtimeSec;
                    Button saveBtn = UiKit.button(activity, p, "安全保存", UiKit.BtnStyle.PRIMARY, true);
                    saveBtn.setOnClickListener(v -> saveEditorContent(tok, filePath, ed.getText().toString(),
                            expSz, expMt, false, () -> {
                                drawer.close();
                                if (onSaved != null) onSaved.run();
                            }));
                    newFooter.addView(saveBtn, UiKit.gapEnd(activity, 8));
                }
                Button doneBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
                doneBtn.setOnClickListener(v -> drawer.close());
                newFooter.addView(doneBtn);
                drawer.setFooter(newFooter);
            });
        });
    }

    private void saveEditorContent(String tok, String filePath, String txt, long expSz, long expMt, boolean force, Runnable onSaved) {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        bg.execute(() -> {
            FileGuard.FileWriteResult wr = DockerClient.writeFileSafe(tok, target, filePath, txt, expSz, expMt, force);
            ui.post(() -> {
                if (wr.status == FileGuard.WriteStatus.OK) {
                    host.toast("已安全保存并校验摘要: " + filePath);
                    if (onSaved != null) onSaved.run();
                } else if (wr.status == FileGuard.WriteStatus.CONFLICT) {
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("检测到并发修改冲突")
                            .setMessage("目标文件在编辑期间已被其他进程修改（当前大小 " + wr.currentSize + " 字节）。确认要强制覆盖吗？")
                            .setPositiveButton("强制覆盖", (d, w) -> saveEditorContent(tok, filePath, txt, wr.currentSize, wr.currentMtimeSec, true, onSaved))
                            .setNegativeButton("取消保留原文件", null)
                            .show();
                } else {
                    host.onShowTextViewer("保存失败（原文件未修改）", wr.message);
                }
            });
        });
    }

    /** InspectorDrawer: Inline File Search. */
    private void openFileSearchDrawer() {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { host.toast("请先启动 Linux 虚拟机"); return; }
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        EditText kwEt = UiKit.input(activity, p, "输入文件名关键词（在 " + currentDir + " 下搜索）", true);
        body.addView(kwEt);

        LinearLayout resultsBox = new LinearLayout(activity);
        resultsBox.setOrientation(LinearLayout.VERTICAL);
        resultsBox.addView(UiKit.text(activity, "输入关键词后点击底部「搜索」即可列出匹配路径。", 12, p.MUTED, false));
        body.addView(resultsBox, UiKit.gapTop(activity, 12));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);

        final String targetId = "search:" + currentDir;
        final long[] tokRef = new long[1];

        Button goBtn = UiKit.button(activity, p, "搜索", UiKit.BtnStyle.PRIMARY, true);
        goBtn.setOnClickListener(v -> {
            String kw = kwEt.getText().toString().trim();
            if (kw.isEmpty()) { host.toast("请输入搜索关键词"); return; }
            resultsBox.removeAllViews();
            resultsBox.addView(UiKit.text(activity, "正在搜索「" + kw + "」…", 12, p.MUTED, false));
            String tok = GuestService.sessionToken;
            String rawSearch = FileManagerOps.buildSearchCommand(currentDir, kw);
            bg.execute(() -> {
                PtyClient.ExecResult r = ClusterExec.exec(tok, target, rawSearch, ClusterContext.isRemote(target) ? 15000 : 10000, null);
                List<String> matches = new ArrayList<>();
                if (r.output != null) {
                    for (String line : r.output.split("\n")) {
                        String t = line.trim();
                        if (!t.isEmpty()) matches.add(t);
                    }
                }
                ui.post(() -> {
                    if (!drawer.isSessionActive(tokRef[0], targetId)) return;
                    resultsBox.removeAllViews();
                    if (matches.isEmpty()) {
                        resultsBox.addView(UiKit.text(activity, "未在 " + currentDir + " 下找到匹配「" + kw + "」的文件。", 12, p.WARN, false));
                        return;
                    }
                    resultsBox.addView(UiKit.text(activity, "找到 " + matches.size() + " 项（点击直达所在目录）", 12, p.SUCCESS, true),
                            UiKit.gapBottom(activity, 8));
                    for (String hit : matches) {
                        TextView item = UiKit.mono(activity, hit, 12, p.FG);
                        item.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                        item.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                        item.setOnClickListener(vv -> {
                            String parent = FileManagerOps.parentDir(hit);
                            if (ClusterContext.isRemote(target)) {
                                currentDir = parent.isEmpty() ? "/" : parent;
                            } else {
                                currentDir = (parent.startsWith("/persist") || parent.startsWith("/tmp")) ? parent : "/persist";
                            }
                            drawer.close();
                            refreshDir();
                        });
                        resultsBox.addView(item, UiKit.gapBottom(activity, 6));
                    }
                });
            });
        });
        footer.addView(goBtn, UiKit.gapEnd(activity, 8));

        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);

        String searchSubtitle = ClusterContext.isRemote(target)
                ? (target.name + " · " + currentDir)
                : currentDir;
        tokRef[0] = drawer.open(targetId, "搜索文件", searchSubtitle, body, footer, true, null);
    }

    private void openCreateDirDrawer(String parent, Runnable onDone) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(UiKit.text(activity, "将在以下路径新建子目录：", 12, p.MUTED, false));
        body.addView(UiKit.mono(activity, parent, 12, p.FG), UiKit.gapTop(activity, 4));
        EditText et = UiKit.input(activity, p, "目录名（例如 www 或 app-data）", true);
        body.addView(et, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button createBtn = UiKit.button(activity, p, "创建目录", UiKit.BtnStyle.PRIMARY, true);
        createBtn.setOnClickListener(v -> {
            String n = et.getText().toString().trim();
            if (!n.matches("[A-Za-z0-9._-]{1,48}")) { host.toast("目录名仅允许字母数字和 ._-"); return; }
            String tok = GuestService.sessionToken;
            Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
            drawer.close();
            bg.execute(() -> {
                PtyClient.ExecResult r = DockerClient.mkdir(tok, target, parent + "/" + n);
                ui.post(() -> {
                    host.toast(r.exitCode == 0 ? "已创建目录 " + n : r.output);
                    if (onDone != null) onDone.run();
                });
            });
        });
        footer.addView(createBtn, UiKit.gapEnd(activity, 8));
        Button closeBtn = UiKit.button(activity, p, "取消", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);
        drawer.open("mkdir:" + parent, "新建目录", parent, body, footer, true, null);
    }

    private void openCreateFileDrawer(String parent, Runnable onDone) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(UiKit.text(activity, "新建文本文件并直接进入 64 KiB 安全编辑器：", 12, p.MUTED, false));
        body.addView(UiKit.mono(activity, parent, 12, p.FG), UiKit.gapTop(activity, 4));
        EditText et = UiKit.input(activity, p, "文件名（例如 index.html 或 nginx.conf）", true);
        body.addView(et, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button nextBtn = UiKit.button(activity, p, "下一步编辑", UiKit.BtnStyle.PRIMARY, true);
        nextBtn.setOnClickListener(v -> {
            String n = et.getText().toString().trim();
            if (!n.matches("[A-Za-z0-9._-]{1,64}")) { host.toast("文件名仅允许字母数字和 ._-"); return; }
            openFileEditorDrawer(parent + "/" + n, onDone);
        });
        footer.addView(nextBtn, UiKit.gapEnd(activity, 8));
        Button closeBtn = UiKit.button(activity, p, "取消", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);
        drawer.open("newfile:" + parent, "新建文件", parent, body, footer, true, null);
    }

    private void openCreateVolumeDrawer() {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(UiKit.text(activity, "创建 Docker 命名卷（docker volume create）：", 12, p.MUTED, false));
        EditText et = UiKit.input(activity, p, "例如 site_html 或 memos_data", true);
        body.addView(et, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button createBtn = UiKit.button(activity, p, "创建卷", UiKit.BtnStyle.PRIMARY, true);
        createBtn.setOnClickListener(v -> {
            String n = et.getText().toString().trim();
            if (!n.matches("[A-Za-z0-9._-]{1,48}")) { host.toast("卷名不合法（仅允许字母数字和 ._-）"); return; }
            drawer.close();
            host.onRunDockerQuick("docker volume create " + DockerClient.shQuote(n), "已创建卷 " + n);
        });
        footer.addView(createBtn, UiKit.gapEnd(activity, 8));
        Button closeBtn = UiKit.button(activity, p, "取消", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);
        drawer.open("vol:create", "新建 Docker 命名卷", "docker volume create", body, footer, true, null);
    }

    private void runFileOp(String cmd, String okMsg) {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) {
            host.toast(remote ? "请先连接远端节点" : "请先启动 Linux 虚拟机");
            return;
        }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = ClusterExec.exec(tok, target, cmd, remote ? 25000 : 15000, null);
            ui.post(() -> {
                host.toast(r.exitCode == 0 ? okMsg : ("操作失败：" + r.output));
                refreshDir();
            });
        });
    }

    // =========================================================================
    // DOCKER NAMED VOLUMES (4-STATE REPOSITORY + INSPECTOR DRAWER)
    // =========================================================================

    void refreshVolumes() {
        if (!GuestService.canSend()) {
            renderVolumes();
            return;
        }
        String tok = GuestService.sessionToken;
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        bg.execute(() -> {
            VolumeRepository.Snapshot snap;
            List<DockerClient.VolumeInfo> compatList = new ArrayList<>();
            if (ClusterContext.isRemote(target)) {
                List<DockerClient.VolumeInfo> vols = DockerClient.listVolumes(tok, target);
                List<VolumeRepository.VolumeRecord> recs = new ArrayList<>();
                for (DockerClient.VolumeInfo vi : vols) {
                    compatList.add(vi);
                    recs.add(new VolumeRepository.VolumeRecord(vi.name, vi.driver, vi.mountpoint,
                            "", "", VolumeRepository.UsageState.UNKNOWN, Collections.emptyList(), Collections.emptyList(),
                            "远端节点卷（可在「详情」查看或挂载）"));
                }
                snap = new VolumeRepository.Snapshot(recs, true, "", System.currentTimeMillis());
            } else {
                snap = VolumeRepository.inspectAll(tok);
                for (VolumeRepository.VolumeRecord r : snap.volumes) {
                    compatList.add(new DockerClient.VolumeInfo(r.name, r.driver, r.mountpoint));
                }
            }
            final VolumeRepository.Snapshot finalSnap = snap;
            ui.post(() -> {
                cachedVolumeSnapshot = finalSnap;
                cachedVolumes = compatList;
                host.onVolumesChanged();
                renderVolumes();
            });
        });
    }

    private void renderVolumes() {
        if (namedVolumesList == null) return;
        namedVolumesList.removeAllViews();
        if (!GuestService.canSend()) {
            namedVolumesList.addView(UiKit.emptyState(activity, p, "Docker 引擎未启动",
                    "启动引擎后可管理 Docker 命名卷并查看精确容器引用状态。", "启动引擎", v -> host.onToggleEngine()));
            return;
        }
        VolumeRepository.Snapshot snap = cachedVolumeSnapshot;
        if (snap == null) {
            namedVolumesList.addView(UiKit.pageStateBanner(activity, p, UiKit.PageState.LOADING,
                    "正在通过 docker inspect 核验命名卷与容器引用关系…", null, null));
            return;
        }
        if (!snap.complete) {
            namedVolumesList.addView(UiKit.pageStateBanner(activity, p, UiKit.PageState.PARTIAL,
                    "引用状态核验未完整完成（" + (snap.errorReason.isEmpty() ? "查询失败或超时" : snap.errorReason)
                            + "），以下卷均标记为「状态未知」，禁止按空闲卷处理。",
                    "重新检查", v -> refreshVolumes()), UiKit.gapBottom(activity, 8));
        }
        if (snap.volumes.isEmpty()) {
            namedVolumesList.addView(UiKit.emptyState(activity, p, "暂无 Docker 命名卷",
                    "可点击「+ 新建卷」创建持久化数据卷。", "+ 新建卷", v -> openCreateVolumeDrawer()));
            return;
        }
        boolean compact = UiKit.isCompact(activity);
        for (VolumeRepository.VolumeRecord v : snap.volumes) {
            int stColor;
            switch (v.usageState) {
                case RUNNING_REFERENCE: stColor = p.SUCCESS; break;
                case STOPPED_REFERENCE: stColor = p.WARN; break;
                case UNKNOWN: stColor = p.ERROR; break;
                default: stColor = p.MUTED; break;
            }

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10),
                    v.usageState == VolumeRepository.UsageState.UNUSED ? p.EDGE : UiKit.withAlpha(stColor, 110),
                    UiKit.dp(activity, 1)));

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout info = new LinearLayout(activity);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView nameTv = UiKit.mono(activity, v.name, 13, p.FG);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            info.addView(nameTv);

            LinearLayout badgeRow = new LinearLayout(activity);
            badgeRow.setOrientation(LinearLayout.HORIZONTAL);
            badgeRow.setGravity(Gravity.CENTER_VERTICAL);
            badgeRow.addView(UiKit.badge(activity, v.usageState.label, stColor, UiKit.withAlpha(stColor, 32)), UiKit.gapEnd(activity, 6));
            badgeRow.addView(UiKit.badge(activity, v.driver, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(activity, 6));
            if (!v.composeProject.isEmpty()) {
                badgeRow.addView(UiKit.badge(activity, "Compose: " + v.composeProject, p.MUTED, UiKit.withAlpha(p.MUTED, 28)));
            }
            info.addView(UiKit.scrollableRow(activity, badgeRow), UiKit.gapTop(activity, 5));
            info.addView(UiKit.text(activity, v.statusDetail, 11, stColor, false), UiKit.gapTop(activity, 4));
            top.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);

            Button detailBtn = UiKit.button(activity, p, "详情", UiKit.BtnStyle.SECONDARY, true);
            detailBtn.setOnClickListener(view -> openVolumeInspectorDrawer(v));
            actions.addView(detailBtn, UiKit.gapEnd(activity, 6));

            Button mountVolBtn = UiKit.button(activity, p, "挂载", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            mountVolBtn.setOnClickListener(view -> host.onShowRunContainerDrawer("", v.name + ":/data:rw"));
            actions.addView(mountVolBtn, UiKit.gapEnd(activity, 6));

            Button delBtn = UiKit.button(activity, p, "删除", UiKit.BtnStyle.DANGER, true);
            delBtn.setOnClickListener(view -> confirmDeleteVolumeWithLiveRecheck(v.name));
            actions.addView(delBtn);

            if (compact) {
                card.addView(top);
                card.addView(UiKit.scrollableRow(activity, actions), UiKit.gapTop(activity, 8));
            } else {
                top.addView(actions);
                card.addView(top);
            }
            card.setOnClickListener(view -> openVolumeInspectorDrawer(v));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = UiKit.dp(activity, 8);
            namedVolumesList.addView(card, rlp);
        }
    }

    /** InspectorDrawer: Volume Details + Live Size Measure + Archive & File Browser. */
    private void openVolumeInspectorDrawer(VolumeRepository.VolumeRecord v) {
        if (!GuestService.canSend()) return;
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        TextView sizeBadge = UiKit.badge(activity, "占用空间：测算中…", p.ACCENT, UiKit.withAlpha(p.ACCENT, 30));
        body.addView(sizeBadge, UiKit.gapBottom(activity, 10));

        StringBuilder sb = new StringBuilder();
        sb.append("完整名称：").append(v.name).append("\n");
        sb.append("使用状态：").append(v.usageState.label).append("\n");
        sb.append("状态说明：").append(v.statusDetail).append("\n");
        sb.append("驱动类型：").append(v.driver).append("\n");
        sb.append("创建时间：").append(v.createdAt.isEmpty() ? "不可用" : v.createdAt).append("\n");
        sb.append("所属 Compose：").append(v.composeProject.isEmpty() ? "无" : v.composeProject).append("\n");
        sb.append("挂载点：").append(v.mountpoint.isEmpty() ? "不可用" : v.mountpoint);
        if (!v.runningContainers.isEmpty()) {
            sb.append("\n运行中引用容器：").append(String.join(", ", v.runningContainers));
        }
        if (!v.stoppedContainers.isEmpty()) {
            sb.append("\n已停止引用容器：").append(String.join(", ", v.stoppedContainers));
        }
        TextView infoTv = UiKit.mono(activity, sb.toString(), 11, p.FG);
        infoTv.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));
        infoTv.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        infoTv.setTextIsSelectable(true);
        body.addView(infoTv);

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);

        Button browseBtn = UiKit.button(activity, p, "浏览文件", UiKit.BtnStyle.PRIMARY, true);
        browseBtn.setOnClickListener(view -> {
            if (v.mountpoint.isEmpty()) host.toast("无法获取卷挂载点");
            else showRemoteDirBrowser("卷 " + v.name, v.mountpoint);
        });
        footer.addView(browseBtn, UiKit.gapEnd(activity, 6));

        Button archiveBtn = UiKit.button(activity, p, "备份归档", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        archiveBtn.setOnClickListener(view -> {
            if (v.mountpoint.isEmpty()) { host.toast("无法获取卷挂载点"); return; }
            String outTar = buildVolumeArchivePath(v.name);
            drawer.close();
            host.onRunDockerQuick("mkdir -p /persist/backups && tar -czf " + DockerClient.shQuote(outTar)
                    + " -C " + DockerClient.shQuote(v.mountpoint) + " .",
                    "已归档命名卷至 " + outTar);
        });
        footer.addView(archiveBtn, UiKit.gapEnd(activity, 6));

        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(view -> drawer.close());
        footer.addView(closeBtn);

        final String targetId = "vol:" + v.name;
        final long sessionTok = drawer.open(targetId, "命名卷详情", v.name, body, footer, true, null);

        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            String sizeStr = VolumeRepository.measureSize(tok, v.mountpoint);
            ui.post(() -> {
                if (drawer.isSessionActive(sessionTok, targetId)) {
                    sizeBadge.setText("实际占用：" + sizeStr);
                }
            });
        });
    }

    /** InspectorDrawer: Remote Directory Browser for Volume Mountpoints & Container Bind Mounts. */
    void showRemoteDirBrowser(String title, String dirPath) {
        if (!GuestService.canSend()) return;
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        TextView loadingTv = UiKit.text(activity, "正在读取目录 " + dirPath + " …", 12, p.MUTED, false);
        body.addView(loadingTv);

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button newFileBtn = UiKit.button(activity, p, "+ 新建文件", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        newFileBtn.setOnClickListener(v -> openCreateFileDrawer(dirPath, () -> showRemoteDirBrowser(title, dirPath)));
        footer.addView(newFileBtn, UiKit.gapEnd(activity, 6));
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);

        final String targetId = "rdir:" + dirPath;
        final long sessionTok = drawer.open(targetId, title, dirPath, body, footer, true, null);

        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.FileEntry> list = DockerClient.listDir(tok, dirPath);
            ui.post(() -> {
                if (!drawer.isSessionActive(sessionTok, targetId)) return;
                body.removeAllViews();
                if (list.isEmpty()) {
                    body.addView(UiKit.text(activity, "当前目录为空，可点击下方「+ 新建文件」创建文件。", 12, p.MUTED, false));
                    return;
                }
                for (DockerClient.FileEntry fe : list) {
                    String next = dirPath + "/" + fe.name;
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                    row.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));

                    ImageView iv = VectorIcon.view(activity,
                            fe.isDir ? VectorIcon.Kind.FOLDER : VectorIcon.Kind.FILE,
                            fe.isDir ? p.ACCENT : p.MUTED, 16);
                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiKit.dp(activity, 16), UiKit.dp(activity, 16));
                    ilp.setMarginEnd(UiKit.dp(activity, 8));
                    row.addView(iv, ilp);

                    TextView nm = UiKit.mono(activity, fe.name, 12, p.FG);
                    nm.setSingleLine(true);
                    nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    row.addView(nm, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                    if (!fe.isDir) {
                        row.addView(UiKit.text(activity, formatFileBytes(fe.size), 11, p.MUTED, false));
                    }
                    row.setOnClickListener(v -> {
                        if (fe.isDir) showRemoteDirBrowser(title, next);
                        else openFileEditorDrawer(next, () -> showRemoteDirBrowser(title, dirPath));
                    });
                    body.addView(row, UiKit.gapBottom(activity, 6));
                }
            });
        });
    }

    private void confirmDeleteVolumeWithLiveRecheck(String volumeName) {
        if (!GuestService.canSend()) return;
        host.toast("正在实时复核命名卷引用状态…");
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            VolumeRepository.VolumeRecord live = VolumeRepository.inspectSingle(tok, volumeName);
            ui.post(() -> {
                if (live == null) {
                    host.toast("命名卷已不存在，已刷新列表");
                    refreshVolumes();
                    return;
                }
                String title;
                String msg;
                String posLabel;
                if (live.usageState == VolumeRepository.UsageState.RUNNING_REFERENCE) {
                    title = "阻止删除：卷正在被运行中容器使用";
                    msg = "命名卷：" + live.name + "\n\n运行中容器：" + String.join(", ", live.runningContainers)
                            + "\n\n请先停止并移除关联容器后再删除。强行执行 docker volume rm 将被引擎拒绝。";
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle(title).setMessage(msg).setPositiveButton("知道了", null).show();
                    return;
                } else if (live.usageState == VolumeRepository.UsageState.STOPPED_REFERENCE) {
                    title = "高风险警告：卷仍被已停止容器引用";
                    msg = "命名卷：" + live.name + "\n\n已停止引用容器：" + String.join(", ", live.stoppedContainers)
                            + "\n\n该卷并非空闲卷！请先确认不再需要相关容器数据并移除容器，再删除此卷。";
                    posLabel = "仍尝试删除";
                } else if (live.usageState == VolumeRepository.UsageState.UNKNOWN) {
                    title = "高风险警告：实时引用状态未知";
                    msg = "命名卷：" + live.name + "\n\n复核失败原因：" + live.statusDetail
                            + "\n\n未能确认该卷是否正在被容器引用，严禁按空闲卷处理！建议先取消并重新检查。";
                    posLabel = "风险自担，尝试删除";
                } else {
                    title = "确认删除空闲命名卷";
                    msg = "命名卷：" + live.name + "\n挂载点：" + live.mountpoint
                            + "\n\n已通过实时 docker inspect 复核当前无任何容器引用。删除后卷内数据不可恢复。";
                    posLabel = "确认删除";
                }
                new AlertDialog.Builder(activity, p.dialogTheme)
                        .setTitle(title)
                        .setMessage(msg)
                        .setPositiveButton(posLabel, (d, w) -> host.onRunDockerQuick(
                                "docker volume rm " + DockerClient.shQuote(live.name), "已删除卷 " + live.name))
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void promptPruneUnusedVolumes() {
        if (!GuestService.canSend()) return;
        host.toast("正在预览可清理的未使用命名卷…");
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            VolumeRepository.Snapshot snap = VolumeRepository.inspectAll(tok);
            ui.post(() -> {
                cachedVolumeSnapshot = snap;
                renderVolumes();
                if (!snap.complete) {
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("已阻止批量清理")
                            .setMessage("容器引用关系复核未完成（" + snap.errorReason + "），无法安全区分空闲卷与在用卷，已中止清理。")
                            .setPositiveButton("知道了", null).show();
                    return;
                }
                List<VolumeRepository.VolumeRecord> candidates = snap.pruneCandidates();
                if (candidates.isEmpty()) {
                    host.toast("当前没有可清理的完全空闲命名卷（已停止容器引用的卷已自动保留）");
                    return;
                }
                StringBuilder sb = new StringBuilder();
                sb.append("以下 ").append(candidates.size()).append(" 个命名卷经全量 inspect 核验为「空闲」，将被永久删除：\n\n");
                StringBuilder rmCmd = new StringBuilder("docker volume rm");
                for (VolumeRepository.VolumeRecord c : candidates) {
                    sb.append("• ").append(c.name).append("\n");
                    rmCmd.append(" ").append(DockerClient.shQuote(c.name));
                }
                sb.append("\n风险提示：删除后卷内数据不可恢复；正在运行或已停止容器引用的卷均不会被清理。");
                final String finalCmd = rmCmd.toString();
                new AlertDialog.Builder(activity, p.dialogTheme)
                        .setTitle("清理未使用命名卷预览（" + candidates.size() + " 项）")
                        .setMessage(sb.toString())
                        .setPositiveButton("确认清理", (d, w) -> host.onRunDockerQuick(finalCmd, "已清理 " + candidates.size() + " 个空闲命名卷"))
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }
}
