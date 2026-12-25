package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 1.3 Modular UI Controller for GitHub Open-Source Project Image Discovery & ARM64 Check.
 */
final class GitHubUi {
    interface Callbacks {
        boolean isOnlineEnabled();
        Proxy resolveHttpProxy();
        int activeInstanceMemMb();
        long activeInstanceFreeDiskBytes();
        void onPullImage(String imageRef);
        void onConfigureSingleContainer(String imageRef, String prefillMount, String prefillPort);
        void onOpenDeployWizard(AppDeployWizard.WizardInput input);
        void onImportCompose(String suggestedName, String rawComposeYaml);
        void onBuildArm64FromSource(String owner, String repo, String dockerfilePath);
        void onOpenNetworkSettings();
    }

    private final Activity act;
    private final ThemePalette p;
    private final GitHubCatalog.HistoryStore history;
    private final PortForwardStore portStore;
    private final ExecutorService bg;
    private final Handler ui;
    private final Callbacks cb;

    private EditText inputEt;
    private LinearLayout searchResultsBox;
    private LinearLayout favRecentsBox;
    private LinearLayout categoryBar;
    private TextView curatedHeaderTv;
    private LinearLayout curatedBox;
    private String selectedCategory = "全部";

    GitHubUi(Activity act, ThemePalette p, GitHubCatalog.HistoryStore history,
             PortForwardStore portStore, ExecutorService bg, Handler ui, Callbacks cb) {
        this.act = act;
        this.p = p;
        this.history = history;
        this.portStore = portStore;
        this.bg = bg;
        this.ui = ui;
        this.cb = cb;
    }

    View buildPane() {
        ScrollView scroll = new ScrollView(act);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 14), UiKit.dp(act, 16), UiKit.dp(act, 18));

        root.addView(UiKit.text(act, "GitHub 开源项目发现与 ARM64 兼容性验证（Android 宿主层）", 15, p.FG, true));
        root.addView(UiKit.text(act, "由 Android 端直接只读查询（无需启动 Linux 虚拟机 / UML，也不受 UML 联网开关限制）；真正拉取镜像与容器出站流量统一走 UML 网络与代理。", 11, p.MUTED, false), UiKit.gapTop(act, 3));

        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        inputEt = UiKit.input(act, p, "GitHub 链接 / owner/repo / 镜像地址 / Compose 链接 / 关键词", true);
        bar.addView(inputEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button parseBtn = UiKit.button(act, p, "解析与检测", UiKit.BtnStyle.PRIMARY, true);
        parseBtn.setOnClickListener(v -> handleSmartInput());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.setMarginStart(UiKit.dp(act, 8));
        bar.addView(parseBtn, blp);

        Button searchBtn = UiKit.button(act, p, "搜 GitHub", UiKit.BtnStyle.SECONDARY, true);
        searchBtn.setOnClickListener(v -> runGitHubSearch(inputEt.getText().toString().trim()));
        bar.addView(searchBtn, blp);
        root.addView(bar, UiKit.gapTop(act, 10));

        searchResultsBox = new LinearLayout(act);
        searchResultsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(searchResultsBox, UiKit.gapTop(act, 8));

        favRecentsBox = new LinearLayout(act);
        favRecentsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(favRecentsBox, UiKit.gapTop(act, 8));

        curatedHeaderTv = UiKit.text(act, "精选 ARM64 GitHub 开源项目", 14, p.FG, true);
        root.addView(curatedHeaderTv, UiKit.gapTop(act, 12));
        HorizontalScrollView catScroll = new HorizontalScrollView(act);
        catScroll.setHorizontalScrollBarEnabled(false);
        categoryBar = new LinearLayout(act);
        categoryBar.setOrientation(LinearLayout.HORIZONTAL);
        categoryBar.setGravity(Gravity.CENTER_VERTICAL);
        catScroll.addView(categoryBar);
        root.addView(catScroll, UiKit.gapTop(act, 6));

        curatedBox = new LinearLayout(act);
        curatedBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(curatedBox, UiKit.gapTop(act, 6));

        scroll.addView(root);
        renderHistoryAndCurated();
        return scroll;
    }

    private void handleSmartInput() {
        String raw = inputEt.getText().toString().trim();
        if (raw.isEmpty()) {
            Toast.makeText(act, "请输入 GitHub 链接、owner/repo、镜像地址或关键词", Toast.LENGTH_SHORT).show();
            return;
        }
        GitHubCatalog.ParsedInput pi = GitHubCatalog.parseInput(raw);
        if (pi.kind == GitHubCatalog.InputKind.GITHUB_REPO) {
            openRepoDiscovery(pi.owner, pi.repo);
        } else if (pi.kind == GitHubCatalog.InputKind.DIRECT_IMAGE) {
            openDirectImageInspect(pi.imageRef);
        } else if (pi.kind == GitHubCatalog.InputKind.COMPOSE_URL) {
            openComposeUrlDiscovery(pi.query);
        } else {
            runGitHubSearch(pi.query);
        }
    }

    private void runGitHubSearch(String query) {
        if (query.isEmpty()) { Toast.makeText(act, "请输入搜索关键词", Toast.LENGTH_SHORT).show(); return; }
        searchResultsBox.removeAllViews();
        searchResultsBox.addView(UiKit.text(act, "正在由 Android 端搜索 GitHub: " + query + " …", 12, p.MUTED, false));
        Proxy proxy = cb.resolveHttpProxy();
        bg.execute(() -> {
            try {
                List<GitHubCatalog.RepoSummary> items = GitHubCatalog.searchGitHubRepos(query, proxy, true);
                ui.post(() -> {
                    searchResultsBox.removeAllViews();
                    if (items.isEmpty()) {
                        searchResultsBox.addView(UiKit.text(act, "未找到匹配的 GitHub 项目", 12, p.MUTED, false));
                        return;
                    }
                    searchResultsBox.addView(UiKit.text(act, "GitHub 搜索结果（" + items.size() + "）", 12, p.INFO, true));
                    for (GitHubCatalog.RepoSummary r : items) {
                        searchResultsBox.addView(buildRepoRow(r, false), UiKit.gapTop(act, 6));
                    }
                });
            } catch (IOException e) {
                ui.post(() -> {
                    searchResultsBox.removeAllViews();
                    searchResultsBox.addView(UiKit.text(act, "搜索失败：" + e.getMessage(), 12, p.ERROR, false));
                });
            }
        });
    }

    void renderHistoryAndCurated() {
        if (favRecentsBox == null || curatedBox == null) return;
        favRecentsBox.removeAllViews();
        List<String> favs = history.listFavorites();
        List<String> recs = history.listRecents();
        if (!favs.isEmpty() || !recs.isEmpty()) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (!favs.isEmpty()) {
                row.addView(UiKit.text(act, "收藏：", 12, p.ACCENT, true), UiKit.gapEnd(act, 4));
                for (int i = 0; i < Math.min(4, favs.size()); i++) {
                    String fn = favs.get(i);
                    Button b = UiKit.button(act, p, "★ " + fn, UiKit.BtnStyle.ACCENT_OUTLINE, true);
                    b.setOnClickListener(v -> openFullName(fn));
                    row.addView(b, UiKit.gapEnd(act, 6));
                }
            }
            if (!recs.isEmpty()) {
                row.addView(UiKit.text(act, "最近：", 12, p.MUTED, true), UiKit.gapEnd(act, 4));
                for (int i = 0; i < Math.min(3, recs.size()); i++) {
                    String fn = recs.get(i);
                    Button b = UiKit.button(act, p, fn, UiKit.BtnStyle.SECONDARY, true);
                    b.setOnClickListener(v -> openFullName(fn));
                    row.addView(b, UiKit.gapEnd(act, 6));
                }
            }
            HorizontalScrollView hsv = new HorizontalScrollView(act);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.addView(row);
            favRecentsBox.addView(hsv);
        }

        if (categoryBar != null) {
            categoryBar.removeAllViews();
            for (String cat : GitHubCatalog.curatedCategories()) {
                boolean active = cat.equals(selectedCategory);
                Button cbBtn = UiKit.button(act, p, cat, active ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
                cbBtn.setOnClickListener(v -> {
                    selectedCategory = cat;
                    renderHistoryAndCurated();
                });
                categoryBar.addView(cbBtn, UiKit.gapEnd(act, 6));
            }
        }
        List<GitHubCatalog.RepoSummary> filtered = GitHubCatalog.filterCurated(selectedCategory, "");
        if (curatedHeaderTv != null) {
            curatedHeaderTv.setText("精选 ARM64 GitHub 开源项目（" + selectedCategory + " · " + filtered.size() + "/" + GitHubCatalog.CURATED.size() + "）");
        }
        curatedBox.removeAllViews();
        Set<String> favSet = new HashSet<>(favs);
        for (GitHubCatalog.RepoSummary r : filtered) {
            curatedBox.addView(buildRepoRow(r, favSet.contains(r.fullName)), UiKit.gapTop(act, 6));
        }
    }

    private void openFullName(String fullName) {
        String[] parts = fullName.split("/");
        if (parts.length == 2) openRepoDiscovery(parts[0], parts[1]);
    }

    private View buildRepoRow(GitHubCatalog.RepoSummary r, boolean isFav) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.roundBg(
                isFav ? UiKit.withAlpha(p.ACCENT, p.dark ? 16 : 8) : p.CARD,
                UiKit.dp(act, 10),
                isFav ? UiKit.withAlpha(p.ACCENT, 85) : p.EDGE,
                UiKit.dp(act, 1)));
        row.setPadding(UiKit.dp(act, 14), UiKit.dp(act, 11), UiKit.dp(act, 14), UiKit.dp(act, 11));

        LinearLayout info = new LinearLayout(act);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.text(act, r.fullName, 14, p.FG, true), UiKit.gapEnd(act, 8));
        top.addView(UiKit.badge(act, r.category, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(act, 6));
        if (!r.defaultImage.isEmpty()) {
            top.addView(UiKit.badge(act, r.defaultImage, p.ACCENT, UiKit.withAlpha(p.ACCENT, 26)));
        }
        info.addView(top);
        info.addView(UiKit.text(act, r.description, 12, p.MUTED, false), UiKit.gapTop(act, 4));
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.setMarginEnd(UiKit.dp(act, 10));
        row.addView(info, infoLp);

        Button favBtn = UiKit.button(act, p, isFav ? "★" : "☆", UiKit.BtnStyle.SECONDARY, true);
        favBtn.setOnClickListener(v -> {
            history.toggleFavorite(r.fullName);
            renderHistoryAndCurated();
        });
        row.addView(favBtn, UiKit.gapEnd(act, 6));

        if (!r.defaultImage.isEmpty()) {
            Button wizBtn = UiKit.button(act, p, "部署向导", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            wizBtn.setOnClickListener(v -> {
                history.recordRecent(r.fullName);
                renderHistoryAndCurated();
                AlertDialog loading = new AlertDialog.Builder(act, p.dialogTheme)
                        .setTitle("正在核验 OCI 架构清单")
                        .setMessage("镜像：" + r.defaultImage + "\n正在查询真实 Manifest / linux/arm64 兼容性…")
                        .setCancelable(true)
                        .show();
                Proxy proxy = cb.resolveHttpProxy();
                boolean online = cb.isOnlineEnabled();
                bg.execute(() -> {
                    OciRegistryClient.InspectResult ociRes = OciRegistryClient.inspect(r.defaultImage, proxy, online);
                    AppCompatibility.Report rep = AppCompatibility.analyzeDirectImage(
                            r.defaultImage, ociRes, cb.activeInstanceMemMb(),
                            cb.activeInstanceFreeDiskBytes(), online);
                    ui.post(() -> {
                        if (loading.isShowing()) loading.dismiss();
                        cb.onOpenDeployWizard(new AppDeployWizard.WizardInput(
                                r.fullName, r.fullName, r.fullName, r.defaultImage,
                                ociRes != null ? ociRes.digest : "",
                                r.defaultContainerPort, r.defaultVolume, "", "", false, rep));
                    });
                });
            });
            row.addView(wizBtn, UiKit.gapEnd(act, 6));
        }

        Button inspectBtn = UiKit.button(act, p, "解析与检测", UiKit.BtnStyle.PRIMARY, true);
        inspectBtn.setOnClickListener(v -> openFullName(r.fullName));
        row.addView(inspectBtn);
        return row;
    }

    private void openDirectImageInspect(String imageRef) {
        AlertDialog loading = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("正在检测 OCI 架构清单")
                .setMessage("镜像：" + imageRef + "\n正在查询 Registry v2 Manifest 与 ARM64 兼容性…")
                .setCancelable(true)
                .show();
        Proxy proxy = cb.resolveHttpProxy();
        bg.execute(() -> {
            OciRegistryClient.InspectResult ir = OciRegistryClient.inspect(imageRef, proxy, true);
            ui.post(() -> {
                loading.dismiss();
                showSingleImageDialog(imageRef, "直接输入镜像地址", ir, "", "");
            });
        });
    }

    private void openComposeUrlDiscovery(String composeUrl) {
        AlertDialog loading = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("正在解析远程 Compose 链接")
                .setMessage("地址：" + composeUrl + "\n正在提取服务镜像并核验 ARM64 兼容性…")
                .setCancelable(true)
                .show();
        Proxy proxy = cb.resolveHttpProxy();
        bg.execute(() -> {
            GitHubCatalog.DiscoveryResult dr = GitHubCatalog.discoverComposeUrl(composeUrl, proxy, true);
            Map<String, OciRegistryClient.InspectResult> archMap = new LinkedHashMap<>();
            if (dr.error == GitHubCatalog.DiscoveryError.NONE) {
                for (int i = 0; i < Math.min(6, dr.candidates.size()); i++) {
                    GitHubCatalog.ImageCandidate c = dr.candidates.get(i);
                    archMap.put(c.imageRef, OciRegistryClient.inspect(c.imageRef, proxy, true));
                }
            }
            ui.post(() -> {
                loading.dismiss();
                showDiscoveryResultDialog(dr, archMap);
            });
        });
    }

    private void showSingleImageDialog(String imageRef, String evidence, OciRegistryClient.InspectResult ir,
                                       String prefillMount, String prefillPort) {
        AppCompatibility.Report rep = AppCompatibility.analyzeDirectImage(
                imageRef, ir, cb.activeInstanceMemMb(), cb.activeInstanceFreeDiskBytes(), cb.isOnlineEnabled());
        StringBuilder msg = new StringBuilder();
        msg.append("镜像地址：").append(imageRef).append("\n");
        msg.append("来源证据：").append(evidence).append("\n");
        msg.append("架构检测：").append(ir.badgeText()).append("\n");
        if (!ir.detail.isEmpty()) msg.append("详情：").append(ir.detail).append("\n");
        if (!ir.digest.isEmpty()) msg.append("摘要：").append(ir.digest).append("\n");
        msg.append("\n兼容性汇总：").append(rep.summaryLine()).append("\n");
        if (ir.status == OciRegistryClient.ArchStatus.AMD64_ONLY) {
            msg.append("\n⚠ 该镜像仅提供 amd64 架构，无法在 U39 ARM64 虚拟机中运行，已禁止直接部署。");
        }
        AlertDialog.Builder b = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("镜像兼容性检测结果")
                .setMessage(msg.toString())
                .setNegativeButton("关闭", null);
        if (ir.status == OciRegistryClient.ArchStatus.ARM64_SUPPORTED) {
            b.setPositiveButton("进入部署向导", (d, w) -> cb.onOpenDeployWizard(
                    new AppDeployWizard.WizardInput(imageRef, imageRef, "direct:" + imageRef,
                            imageRef, ir.digest, 80,
                            prefillMount, "", "", false, rep)));
        } else if (ir.status == OciRegistryClient.ArchStatus.AMD64_ONLY) {
            b.setPositiveButton("从源码构建 ARM64…", (d, w) -> {
                String owner = "";
                String repo = imageRef;
                String stripped = imageRef.replaceFirst("@sha256:[a-fA-F0-9]+$", "").replaceFirst(":[^/:]+$", "");
                if (stripped.toLowerCase(Locale.ROOT).startsWith("ghcr.io/")) {
                    String[] parts = stripped.substring("ghcr.io/".length()).split("/");
                    if (parts.length >= 2) {
                        owner = parts[0];
                        repo = parts[1];
                    }
                }
                cb.onBuildArm64FromSource(owner, repo, "Dockerfile");
            });
        } else if (ir.status == OciRegistryClient.ArchStatus.UNKNOWN || ir.status == OciRegistryClient.ArchStatus.RATE_LIMITED) {
            b.setNeutralButton("重试检测", (d, w) -> openDirectImageInspect(imageRef));
        }
        b.show();
    }

    private void openRepoDiscovery(String owner, String repo) {
        history.recordRecent(owner + "/" + repo);
        renderHistoryAndCurated();
        AlertDialog loading = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("正在解析 GitHub 项目")
                .setMessage("仓库：" + owner + "/" + repo + "\n正在依次发现 README / Compose / Releases / Dockerfile / Containerfile 并核验 OCI ARM64 架构…")
                .setCancelable(true)
                .show();
        Proxy proxy = cb.resolveHttpProxy();
        bg.execute(() -> {
            GitHubCatalog.DiscoveryResult dr = GitHubCatalog.discoverRepo(owner, repo, proxy, true);
            Map<String, OciRegistryClient.InspectResult> archMap = new LinkedHashMap<>();
            if (dr.error == GitHubCatalog.DiscoveryError.NONE) {
                for (int i = 0; i < Math.min(6, dr.candidates.size()); i++) {
                    GitHubCatalog.ImageCandidate c = dr.candidates.get(i);
                    archMap.put(c.imageRef, OciRegistryClient.inspect(c.imageRef, proxy, true));
                }
            }
            ui.post(() -> {
                loading.dismiss();
                showDiscoveryResultDialog(dr, archMap);
            });
        });
    }

    private void showDiscoveryResultDialog(GitHubCatalog.DiscoveryResult dr,
                                           Map<String, OciRegistryClient.InspectResult> archMap) {
        ScrollView sv = new ScrollView(act);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(act, 18), UiKit.dp(act, 12), UiKit.dp(act, 18), UiKit.dp(act, 12));

        body.addView(UiKit.mono(act, "github.com/" + dr.fullName() + (dr.stars > 0 ? "  ★ " + dr.stars : ""), 13, p.ACCENT));
        if (!dr.description.isEmpty()) {
            body.addView(UiKit.text(act, dr.description, 12, p.MUTED, false), UiKit.gapTop(act, 4));
        }

        if (dr.error != GitHubCatalog.DiscoveryError.NONE) {
            body.addView(UiKit.text(act, "解析中止：" + dr.errorMessage, 13, p.ERROR, true), UiKit.gapTop(act, 10));
            sv.addView(body);
            AlertDialog.Builder b = new AlertDialog.Builder(act, p.dialogTheme)
                    .setTitle("GitHub 项目解析结果")
                    .setView(sv)
                    .setNegativeButton("关闭", null);
            if (dr.error == GitHubCatalog.DiscoveryError.OFFLINE) {
                b.setPositiveButton("打开网络设置", (d, w) -> cb.onOpenNetworkSettings());
            } else {
                b.setPositiveButton("重试", (d, w) -> openRepoDiscovery(dr.owner, dr.repo));
            }
            b.show();
            return;
        }

        LinearLayout pipeCard = new LinearLayout(act);
        pipeCard.setOrientation(LinearLayout.VERTICAL);
        pipeCard.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(act, 7), p.EDGE, UiKit.dp(act, 1)));
        pipeCard.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
        pipeCard.addView(UiKit.text(act, "仓库产物发现流水线（v3.5）", 12, p.FG, true));
        pipeCard.addView(UiKit.mono(act, dr.artifactPipelineSummary(), 10, p.ACCENT), UiKit.gapTop(act, 3));
        if (dr.latestRelease != null) {
            pipeCard.addView(UiKit.text(act, "最新 Release：" + dr.latestRelease.summaryLine(), 11, p.INFO, false), UiKit.gapTop(act, 3));
            if (!dr.latestRelease.arm64Assets.isEmpty()) {
                StringBuilder ab = new StringBuilder();
                for (int i = 0; i < Math.min(4, dr.latestRelease.arm64Assets.size()); i++) {
                    GitHubCatalog.ReleaseAsset a = dr.latestRelease.arm64Assets.get(i);
                    if (i > 0) ab.append("\n");
                    ab.append("• [").append(a.kind.name()).append("] ").append(a.name)
                            .append(" (").append(GitHubCatalog.formatBytes(a.sizeBytes)).append(")");
                }
                pipeCard.addView(UiKit.mono(act, ab.toString(), 10, p.MUTED), UiKit.gapTop(act, 2));
            }
        }
        if (dr.rateLimitRemaining >= 0 && dr.rateLimitRemaining <= 15) {
            pipeCard.addView(UiKit.text(act, "⚠ GitHub 匿名 API 剩余配额：" + dr.rateLimitRemaining + " 次（建议配置代理或稍后查询）", 10, p.WARN, false), UiKit.gapTop(act, 3));
        }
        body.addView(pipeCard, UiKit.gapTop(act, 8));

        if (dr.noPrebuiltImage()) {
            String note = (dr.hasDockerfile || dr.hasContainerfile)
                    ? "该仓库仅发现 Dockerfile / Containerfile 源码构建文件，未在官方 README、Compose 或 Release 说明中找到预构建镜像地址。\n安全策略：禁止自动执行仓库脚本、构建未知源码或按仓库名盲拼 GHCR 地址。"
                    : "未在仓库官方 Compose、README 或 Release 中找到预构建镜像引用。请前往项目主页确认官方安装方式，或手动输入镜像地址。";
            body.addView(UiKit.text(act, note, 12, p.WARN, false), UiKit.gapTop(act, 10));
            sv.addView(body);
            AlertDialog.Builder nb = new AlertDialog.Builder(act, p.dialogTheme)
                    .setTitle("未发现预构建镜像")
                    .setView(sv)
                    .setNegativeButton("关闭", null);
            if (dr.hasDockerfile || dr.hasContainerfile) {
                final String dfPath = dr.hasDockerfile ? "Dockerfile" : "Containerfile";
                nb.setPositiveButton("用编译环境构建 ARM64…", (d, w) -> cb.onBuildArm64FromSource(dr.owner, dr.repo, dfPath));
            }
            nb.show();
            return;
        }

        if (!dr.sensitiveWarnings.isEmpty()) {
            body.addView(UiKit.text(act, "⚠ 敏感配置提醒（部署前请人工确认）：\n• " + String.join("\n• ", dr.sensitiveWarnings),
                    12, p.ERROR, true), UiKit.gapTop(act, 8));
        }
        if (!dr.missingHints.isEmpty()) {
            body.addView(UiKit.text(act, "ℹ 外部依赖与占位符提示：\n• " + String.join("\n• ", dr.missingHints),
                    11, p.WARN, false), UiKit.gapTop(act, 6));
        }

        GitHubCatalog.ImageCandidate firstCand = dr.candidates.isEmpty() ? null : dr.candidates.get(0);
        OciRegistryClient.InspectResult firstOci = firstCand == null ? null : archMap.get(firstCand.imageRef);
        AppCompatibility.Report compat = AppCompatibility.analyze(
                dr, firstOci, cb.activeInstanceMemMb(), cb.activeInstanceFreeDiskBytes(), cb.isOnlineEnabled());
        LinearLayout compatSummary = new LinearLayout(act);
        compatSummary.setOrientation(LinearLayout.VERTICAL);
        compatSummary.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(act, 7), p.EDGE, UiKit.dp(act, 1)));
        compatSummary.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
        compatSummary.addView(UiKit.text(act, "项目兼容性报告（9 项检测）：" + compat.summaryLine(), 12, compat.deployBlocked ? p.ERROR : p.INFO, true));
        StringBuilder ciLines = new StringBuilder();
        for (AppCompatibility.CheckItem ci : compat.items) {
            ciLines.append("• ").append(ci.label).append("：[").append(ci.statusText).append("] ").append(ci.detail).append("\n");
        }
        compatSummary.addView(UiKit.text(act, ciLines.toString().trim(), 10, p.MUTED, false), UiKit.gapTop(act, 4));
        body.addView(compatSummary, UiKit.gapTop(act, 8));

        body.addView(UiKit.text(act, "发现 " + dr.candidates.size() + " 个候选镜像" + (dr.multiService ? "（多服务 Compose 项目）" : ""), 13, p.FG, true), UiKit.gapTop(act, 10));
        for (GitHubCatalog.ImageCandidate c : dr.candidates) {
            OciRegistryClient.InspectResult ir = archMap.get(c.imageRef);
            LinearLayout card = new LinearLayout(act);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(act, 7), p.EDGE, UiKit.dp(act, 1)));
            card.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));

            card.addView(UiKit.mono(act, c.imageRef, 12, p.FG));
            String trust = c.verifiedOfficial ? "官方来源" : "待核实来源";
            String archBadge = ir == null ? "未检测架构" : ir.badgeText();
            int archColor = (ir != null && ir.isArm64Ready()) ? p.ACCENT
                    : (ir != null && ir.status == OciRegistryClient.ArchStatus.AMD64_ONLY ? p.ERROR : p.WARN);
            card.addView(UiKit.text(act, trust + " · " + c.sourceEvidence + " · " + archBadge, 11, archColor, true), UiKit.gapTop(act, 2));
            if (ir != null && !ir.digest.isEmpty()) {
                card.addView(UiKit.mono(act, "Digest: " + ir.digest, 10, p.MUTED), UiKit.gapTop(act, 2));
            }
            if (!c.ports.isEmpty() || !c.volumes.isEmpty()) {
                card.addView(UiKit.text(act, "端口: " + (c.ports.isEmpty() ? "未声明" : String.join(", ", c.ports))
                        + "  |  卷: " + (c.volumes.isEmpty() ? "未声明" : String.join(", ", c.volumes)), 10, p.MUTED, false), UiKit.gapTop(act, 2));
            }

            if (ir == null || ir.status != OciRegistryClient.ArchStatus.AMD64_ONLY) {
                LinearLayout actRow = new LinearLayout(act);
                actRow.setOrientation(LinearLayout.HORIZONTAL);
                Button pullBtn = UiKit.button(act, p, "拉取镜像", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                pullBtn.setOnClickListener(v -> cb.onPullImage(c.imageRef));
                actRow.addView(pullBtn, UiKit.gapEnd(act, 6));

                Button wizBtn = UiKit.button(act, p, "进入部署向导", UiKit.BtnStyle.PRIMARY, true);
                wizBtn.setOnClickListener(v -> {
                    int cPort = 80;
                    try { cPort = Integer.parseInt(extractContainerPort(c.ports)); } catch (Exception ignored) {}
                    String mount = c.volumes.isEmpty() ? "" : c.volumes.get(0);
                    String envBlock = c.envVars.isEmpty() ? "" : String.join("\n", c.envVars);
                    String digest = ir != null ? ir.digest : "";
                    cb.onOpenDeployWizard(new AppDeployWizard.WizardInput(
                            dr.repo.isEmpty() ? c.imageRef : dr.repo, dr.fullName(), dr.fullName(),
                            c.imageRef, digest, cPort, mount, envBlock, dr.rawComposeYaml, dr.multiService, compat));
                });
                actRow.addView(wizBtn);
                card.addView(actRow, UiKit.gapTop(act, 6));
            } else {
                card.addView(UiKit.text(act, "仅支持 amd64，不兼容 U39 ARM64，已阻止一键部署", 11, p.ERROR, false), UiKit.gapTop(act, 4));
                Button buildArmBtn = UiKit.button(act, p, "从源码构建 ARM64 镜像…", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                final String dfPath = (dr.hasContainerfile && !dr.hasDockerfile) ? "Containerfile" : "Dockerfile";
                buildArmBtn.setOnClickListener(v -> cb.onBuildArm64FromSource(dr.owner, dr.repo, dfPath));
                card.addView(buildArmBtn, UiKit.gapTop(act, 6));
            }
            body.addView(card, UiKit.gapTop(act, 6));
        }

        sv.addView(body);
        AlertDialog.Builder dlg = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("GitHub 项目：" + dr.fullName())
                .setView(sv)
                .setNegativeButton("关闭", null);
        if (!dr.rawComposeYaml.isEmpty()) {
            dlg.setNeutralButton("导入到编排编辑器", (d, w) -> cb.onImportCompose(dr.repo, dr.rawComposeYaml));
        }
        if (firstCand != null && (firstOci == null || firstOci.status != OciRegistryClient.ArchStatus.AMD64_ONLY)) {
            dlg.setPositiveButton("图形化部署向导", (d, w) -> {
                int cPort = 80;
                try { cPort = Integer.parseInt(extractContainerPort(firstCand.ports)); } catch (Exception ignored) {}
                String mount = firstCand.volumes.isEmpty() ? "" : firstCand.volumes.get(0);
                String envBlock = firstCand.envVars.isEmpty() ? "" : String.join("\n", firstCand.envVars);
                String digest = firstOci != null ? firstOci.digest : "";
                cb.onOpenDeployWizard(new AppDeployWizard.WizardInput(
                        dr.repo.isEmpty() ? firstCand.imageRef : dr.repo, dr.fullName(), dr.fullName(),
                        firstCand.imageRef, digest, cPort, mount, envBlock, dr.rawComposeYaml, dr.multiService, compat));
            });
        }
        dlg.show();
    }

    private static String extractContainerPort(List<String> ports) {
        if (ports == null || ports.isEmpty()) return "80";
        String first = ports.get(0);
        int idx = first.lastIndexOf(':');
        String p = idx >= 0 ? first.substring(idx + 1) : first;
        p = p.replaceAll("/.*$", "").trim();
        return p.matches("[0-9]{1,5}") ? p : "80";
    }
}
