package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 2.5.3 Graphical Multi-Step Deployment Wizard & 2.5.4 Installed App Lifecycle Manager.
 * - Renders 9-dimension AppCompatibility.Report, lets user confirm image/tag, env vars,
 *   3-tier port mapping (Android -> UML -> Container), isolated /persist/apps/<id> mount,
 *   and live Compose YAML preview, with Draft Save + Deploy + Health Check + Open Web.
 * - Manages installed apps per active InstanceContext: Start / Stop / Restart / Update
 *   (with DB risk confirmation) / Config & Rollback / Logs / Terminal / Open Web / Uninstall
 *   (keep-data vs full).
 */
final class AppDeployWizard {
    interface Callbacks {
        boolean isLinuxRunning();
        int activeInstanceMemMb();
        long activeInstanceFreeDiskBytes();
        boolean isOnlineEnabled();
        InstalledAppStore appStore();
        PortForwardStore portStore();
        void onDeployComposeApp(InstalledAppStore.AppRecord record, String composeYaml, boolean startNow);
        void onAppAction(InstalledAppStore.AppRecord record, String action, String extraYaml);
        void onOpenAppTerminal(InstalledAppStore.AppRecord record);
        void onOpenAppLogs(InstalledAppStore.AppRecord record);
    }

    static final class WizardInput {
        final String appId;
        final String displayName;
        final String sourceRepo;
        final String imageRef;
        final String imageDigest;
        final int defaultContainerPort;
        final String defaultVolume;
        final String defaultEnvBlock;
        final String rawComposeYaml;
        final boolean multiService;
        final AppCompatibility.Report compatReport;

        WizardInput(String appId, String displayName, String sourceRepo, String imageRef,
                    String imageDigest, int defaultContainerPort, String defaultVolume,
                    String defaultEnvBlock, String rawComposeYaml, boolean multiService,
                    AppCompatibility.Report compatReport) {
            this.appId = InstalledAppStore.sanitizeAppId(appId);
            this.displayName = displayName == null || displayName.isEmpty() ? this.appId : displayName;
            this.sourceRepo = sourceRepo == null ? "" : sourceRepo;
            this.imageRef = imageRef == null ? "" : imageRef;
            this.imageDigest = imageDigest == null ? "" : imageDigest;
            this.defaultContainerPort = defaultContainerPort > 0 ? defaultContainerPort : 80;
            this.defaultVolume = defaultVolume == null ? "" : defaultVolume;
            this.defaultEnvBlock = defaultEnvBlock == null ? "" : defaultEnvBlock;
            this.rawComposeYaml = rawComposeYaml == null ? "" : rawComposeYaml;
            this.multiService = multiService;
            this.compatReport = compatReport;
        }
    }

    private final Activity act;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Callbacks cb;

    private LinearLayout installedListBox;
    private TextView installedSummaryTv;

    AppDeployWizard(Activity act, ThemePalette p, ExecutorService bg, Handler ui, Callbacks cb) {
        this.act = act;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.cb = cb;
    }

    /** Generates a clean single-container Compose YAML for the wizard (unit-testable). */
    static String generateComposeYaml(String appId, String imageRef, int guestPort,
                                      int containerPort, String dataMount, String envBlock) {
        return generateComposeYaml(appId, imageRef, guestPort, containerPort, dataMount, envBlock, null, null);
    }

    /** v6.5 Generates single-container Compose YAML with optional mem_limit and cpus hard limits. */
    static String generateComposeYaml(String appId, String imageRef, int guestPort,
                                      int containerPort, String dataMount, String envBlock,
                                      String memoryLimit, String cpuLimit) {
        String svc = InstalledAppStore.sanitizeAppId(appId);
        StringBuilder sb = new StringBuilder();
        sb.append("services:\n");
        sb.append("  ").append(svc).append(":\n");
        sb.append("    image: ").append(imageRef.trim()).append("\n");
        sb.append("    restart: unless-stopped\n");
        String mem = DockerClient.sanitizeMemoryLimit(memoryLimit);
        if (!mem.isEmpty()) sb.append("    mem_limit: ").append(mem).append("\n");
        String cpu = DockerClient.sanitizeCpuLimit(cpuLimit);
        if (!cpu.isEmpty()) sb.append("    cpus: ").append(cpu).append("\n");
        if (guestPort > 0 && containerPort > 0) {
            sb.append("    ports:\n");
            sb.append("      - \"").append(guestPort).append(":").append(containerPort).append("\"\n");
        }
        if (dataMount != null && !dataMount.trim().isEmpty()) {
            sb.append("    volumes:\n");
            for (String line : dataMount.replace("\r\n", "\n").split("\n")) {
                String t = line.trim();
                if (!t.isEmpty()) sb.append("      - ").append(t).append("\n");
            }
        }
        if (envBlock != null && !envBlock.trim().isEmpty()) {
            List<String> valid = new ArrayList<>();
            for (String line : envBlock.replace("\r\n", "\n").split("\n")) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#") && t.contains("=")) valid.add(t);
            }
            if (!valid.isEmpty()) {
                sb.append("    environment:\n");
                for (String kv : valid) {
                    sb.append("      - ").append(kv).append("\n");
                }
            }
        }
        return sb.toString();
    }

    /** v6.2 Rewrites the first published host:container port in a multi-service Compose YAML safely. */
    static String rewritePrimaryComposePort(String rawYaml, int guestPort, int containerPort) {
        if (rawYaml == null || rawYaml.isEmpty() || guestPort <= 0 || containerPort <= 0) {
            return rawYaml == null ? "" : rawYaml;
        }
        String[] lines = rawYaml.replace("\r\n", "\n").split("\n", -1);
        boolean inPorts = false;
        boolean replaced = false;
        StringBuilder out = new StringBuilder(rawYaml.length() + 32);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.equals("ports:")) {
                inPorts = true;
            } else if (inPorts && !trimmed.isEmpty() && !trimmed.startsWith("-") && !trimmed.startsWith("#")) {
                inPorts = false;
            }
            if (inPorts && !replaced && trimmed.startsWith("-")) {
                int dashIdx = line.indexOf('-');
                String indent = line.substring(0, dashIdx);
                line = indent + "- \"" + guestPort + ":" + containerPort + "\"";
                replaced = true;
            }
            out.append(line);
            if (i + 1 < lines.length) out.append('\n');
        }
        return out.toString();
    }

    /** v5.9 Detects port conflicts against existing PortForwardStore mappings (pure Java, unit-testable). */
    static String detectPortConflict(List<PortForwardStore.Mapping> mappings, int hostPort, int guestPort, String currentAppId) {
        if (hostPort == PortForwardStore.RESERVED_HOST_PTY || guestPort == PortForwardStore.RESERVED_GUEST_PTY) {
            return "端口 39489/18089 为 PTY 控制通道保留，请更换其他端口";
        }
        if (mappings == null) return null;
        String cur = currentAppId == null ? "" : currentAppId.trim();
        for (PortForwardStore.Mapping m : mappings) {
            if (m == null || !m.enabled) continue;
            if (!cur.isEmpty() && cur.equals(m.projectId)) continue;
            if (hostPort > 0 && m.hostPort == hostPort) {
                return "Android 端口 :" + hostPort + " 已被「" + m.label + "」占用，建议更换";
            }
            if (guestPort > 0 && m.guestPort == guestPort) {
                return "UML 客体端口 :" + guestPort + " 已被「" + m.label + "」占用，建议更换";
            }
        }
        return null;
    }

    /** Builds a clean isolated default volume mount under /persist/apps/<appId> (never exposes whole /persist). */
    static String defaultIsolatedMount(String appId, String imageRef, String suggestedVolume) {
        String id = InstalledAppStore.sanitizeAppId(appId);
        if (suggestedVolume != null && suggestedVolume.contains(":")) {
            int c = suggestedVolume.indexOf(':');
            String hostPart = suggestedVolume.substring(0, c).trim();
            String contPart = suggestedVolume.substring(c + 1).trim();
            if (!contPart.isEmpty()) {
                if ("/persist".equals(hostPart) || "/persist/".equals(hostPart)) {
                    return "/persist/apps/" + id + ":" + contPart;
                }
                return hostPart + ":" + contPart;
            }
        }
        String target = VolumeMountHelper.suggestMountTarget(imageRef);
        return "/persist/apps/" + id + ":" + target;
    }

    void showWizard(WizardInput in) {
        InstalledAppStore store = cb.appStore();
        InstalledAppStore.Draft draft = store.loadDraft(in.appId);
        int[] suggestedPair = cb.portStore().suggestNextPair();

        int initHostPort = draft != null && draft.hostPort > 0 ? draft.hostPort : suggestedPair[0];
        int initGuestPort = draft != null && draft.guestPort > 0 ? draft.guestPort : suggestedPair[1];
        int initContPort = draft != null && draft.containerPort > 0 ? draft.containerPort : in.defaultContainerPort;
        String initImage = draft != null && !draft.imageRef.isEmpty() ? draft.imageRef : in.imageRef;
        String initMount = draft != null && !draft.dataMount.isEmpty()
                ? draft.dataMount : defaultIsolatedMount(in.appId, initImage, in.defaultVolume);
        String initEnv = draft != null && !draft.envBlock.isEmpty()
                ? draft.envBlock : (in.defaultEnvBlock.isEmpty() ? "TZ=Asia/Shanghai" : in.defaultEnvBlock);

        ScrollView scroll = new ScrollView(act);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 12), UiKit.dp(act, 16), UiKit.dp(act, 14));

        box.addView(UiKit.text(act, "统一部署流程：①来源识别 → ②ARM64/9维兼容 → ③端口冲突预检 → ④持久化 → ⑤环境变量 → ⑥Compose预览 → ⑦隔离部署 → ⑧健康验证", 11, p.MUTED, false));

        // Step 1: Compatibility report card
        if (in.compatReport != null) {
            box.addView(buildCompatCard(in.compatReport), UiKit.gapTop(act, 6));
        }
        if (draft != null) {
            box.addView(UiKit.text(act, "已自动恢复上次未完成的部署草稿", 11, p.INFO, true), UiKit.gapTop(act, 6));
        }

        // Step 2: App name & image tag
        box.addView(UiKit.text(act, "1. 应用标识与镜像版本", 13, p.FG, true), UiKit.gapTop(act, 10));
        EditText nameEt = UiKit.input(act, p, "应用名称（如 memos）", true);
        nameEt.setText(draft != null && !draft.displayName.isEmpty() ? draft.displayName : in.displayName);
        box.addView(nameEt, UiKit.gapTop(act, 4));

        EditText imgEt = UiKit.input(act, p, "镜像地址与版本标签（如 ghcr.io/usememos/memos:stable）", true);
        imgEt.setText(initImage);
        box.addView(imgEt, UiKit.gapTop(act, 6));

        // Step 3: 3-tier port mapping
        box.addView(UiKit.text(act, "2. 三级端口映射（Android 访问 → UML 客体 → 容器）", 13, p.FG, true), UiKit.gapTop(act, 10));
        LinearLayout portRow = new LinearLayout(act);
        portRow.setOrientation(LinearLayout.HORIZONTAL);
        portRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText hostPortEt = UiKit.input(act, p, "Android", true);
        hostPortEt.setText(String.valueOf(initHostPort));
        EditText guestPortEt = UiKit.input(act, p, "UML", true);
        guestPortEt.setText(String.valueOf(initGuestPort));
        EditText contPortEt = UiKit.input(act, p, "容器", true);
        contPortEt.setText(String.valueOf(initContPort));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        portRow.addView(hostPortEt, plp);
        portRow.addView(UiKit.text(act, " → ", 12, p.MUTED, true));
        portRow.addView(guestPortEt, plp);
        portRow.addView(UiKit.text(act, " → ", 12, p.MUTED, true));
        portRow.addView(contPortEt, plp);
        box.addView(portRow, UiKit.gapTop(act, 4));
        TextView portConflictTv = UiKit.text(act, "默认仅绑定 Android 本机回环 127.0.0.1，不暴露局域网。", 11, p.MUTED, false);
        box.addView(portConflictTv, UiKit.gapTop(act, 2));
        Runnable refreshPortWarn = () -> {
            int hp = parsePort(hostPortEt.getText().toString(), 0);
            int gp = parsePort(guestPortEt.getText().toString(), 0);
            String warn = detectPortConflict(cb.portStore().list(), hp, gp, in.appId);
            if (warn != null) {
                portConflictTv.setText("⚠️ " + warn);
                portConflictTv.setTextColor(p.WARN);
            } else {
                portConflictTv.setText("端口校验通过 · 默认仅绑定本机回环 127.0.0.1，不暴露局域网。");
                portConflictTv.setTextColor(p.MUTED);
            }
        };
        refreshPortWarn.run();
        TextWatcher portWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { refreshPortWarn.run(); }
        };
        hostPortEt.addTextChangedListener(portWatcher);
        guestPortEt.addTextChangedListener(portWatcher);

        // Step 4: Persistence directory
        box.addView(UiKit.text(act, "3. 持久化目录（隔离于 /persist/apps/）", 13, p.FG, true), UiKit.gapTop(act, 10));
        EditText mountEt = UiKit.input(act, p, "/persist/apps/<应用名>:/data（每行一条）", false);
        mountEt.setMinLines(2);
        mountEt.setText(initMount);
        box.addView(mountEt, UiKit.gapTop(act, 4));

        // Step 5: Environment variables
        box.addView(UiKit.text(act, "4. 环境变量（KEY=VALUE，每行一条）", 13, p.FG, true), UiKit.gapTop(act, 10));
        EditText envEt = UiKit.input(act, p, "TZ=Asia/Shanghai", false);
        envEt.setMinLines(2);
        envEt.setText(initEnv);
        box.addView(envEt, UiKit.gapTop(act, 4));

        // Step 5.5 (v6.5): Resource hard limits
        box.addView(UiKit.text(act, "5. 容器资源硬限额（保护 4GB 平板内存，留空不限）", 13, p.FG, true), UiKit.gapTop(act, 10));
        LinearLayout resRow = new LinearLayout(act);
        resRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText memLimitEt = UiKit.input(act, p, "内存如 256m / 512m", true);
        EditText cpuLimitEt = UiKit.input(act, p, "CPU 如 0.5 / 1.0", true);
        resRow.addView(memLimitEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        resRow.addView(UiKit.text(act, "  ", 12, p.MUTED, false));
        resRow.addView(cpuLimitEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(resRow, UiKit.gapTop(act, 4));

        // Step 6: Live Compose Preview
        box.addView(UiKit.text(act, "6. 最终 Compose 预览（可二次微调）", 13, p.FG, true), UiKit.gapTop(act, 10));
        EditText yamlEt = UiKit.input(act, p, "compose.yml", false);
        yamlEt.setMinLines(7);
        yamlEt.setTypeface(android.graphics.Typeface.MONOSPACE);
        yamlEt.setTextSize(11);
        final boolean[] userEditedYaml = {false};
        Runnable rebuildYaml = () -> {
            if (userEditedYaml[0]) return;
            int gp = parsePort(guestPortEt.getText().toString(), initGuestPort);
            int cp = parsePort(contPortEt.getText().toString(), initContPort);
            if (in.multiService && !in.rawComposeYaml.isEmpty()) {
                yamlEt.setText(rewritePrimaryComposePort(in.rawComposeYaml, gp, cp));
                return;
            }
            yamlEt.setText(generateComposeYaml(
                    in.appId, imgEt.getText().toString(), gp, cp,
                    mountEt.getText().toString(), envEt.getText().toString(),
                    memLimitEt.getText().toString(), cpuLimitEt.getText().toString()));
        };
        if (draft != null && !draft.composeYaml.isEmpty()) {
            yamlEt.setText(draft.composeYaml);
        } else {
            rebuildYaml.run();
        }
        TextWatcher syncWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { rebuildYaml.run(); }
        };
        imgEt.addTextChangedListener(syncWatcher);
        guestPortEt.addTextChangedListener(syncWatcher);
        contPortEt.addTextChangedListener(syncWatcher);
        mountEt.addTextChangedListener(syncWatcher);
        envEt.addTextChangedListener(syncWatcher);
        memLimitEt.addTextChangedListener(syncWatcher);
        cpuLimitEt.addTextChangedListener(syncWatcher);
        yamlEt.setOnFocusChangeListener((v, hasFocus) -> { if (hasFocus) userEditedYaml[0] = true; });
        box.addView(yamlEt, UiKit.gapTop(act, 4));

        scroll.addView(box);

        AlertDialog.Builder dlg = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("图形化部署向导 · " + in.displayName)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setNeutralButton("保留草稿", (d, w) -> {
                    int hp = parsePort(hostPortEt.getText().toString(), initHostPort);
                    int gp = parsePort(guestPortEt.getText().toString(), initGuestPort);
                    int cp = parsePort(contPortEt.getText().toString(), initContPort);
                    try {
                        store.saveDraft(new InstalledAppStore.Draft(
                                in.appId, nameEt.getText().toString().trim(), imgEt.getText().toString().trim(),
                                hp, gp, cp, mountEt.getText().toString().trim(),
                                envEt.getText().toString().trim(), yamlEt.getText().toString(),
                                System.currentTimeMillis()));
                        Toast.makeText(act, "已保留部署草稿：" + in.appId, Toast.LENGTH_SHORT).show();
                    } catch (IOException ex) {
                        Toast.makeText(act, "保存草稿失败：" + ex.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });

        boolean blocked = in.compatReport != null && in.compatReport.deployBlocked;
        String deployLabel = blocked ? "强制导入编排（不建议直接运行）" : "确认部署";
        dlg.setPositiveButton(deployLabel, (d, w) -> {
            int hp = parsePort(hostPortEt.getText().toString(), initHostPort);
            int gp = parsePort(guestPortEt.getText().toString(), initGuestPort);
            int cp = parsePort(contPortEt.getText().toString(), initContPort);
            String finalImg = imgEt.getText().toString().trim();
            String finalName = nameEt.getText().toString().trim();
            String finalYaml = yamlEt.getText().toString();
            String firstMount = mountEt.getText().toString().trim();
            int colon = firstMount.indexOf(':');
            String dataDir = colon > 0 ? firstMount.substring(0, colon).trim() : ("/persist/apps/" + in.appId);
            boolean hasDb = in.compatReport != null && in.compatReport.hasDatabase;

            if (!DeployTransaction.isYamlStructurallyValid(finalYaml)) {
                Toast.makeText(act, "Compose YAML 校验失败：请检查 services / image 定义与缩进", Toast.LENGTH_LONG).show();
                return;
            }
            String portErr = detectPortConflict(cb.portStore().list(), hp, gp, in.appId);
            if (portErr != null) {
                Toast.makeText(act, "端口预检冲突：" + portErr, Toast.LENGTH_LONG).show();
                return;
            }
            try {
                store.saveDraft(new InstalledAppStore.Draft(
                        in.appId, finalName, finalImg, hp, gp, cp, firstMount,
                        envEt.getText().toString().trim(), finalYaml, System.currentTimeMillis()));
                InstalledAppStore.AppRecord existing = store.find(in.appId);
                int nextVer = existing != null ? existing.configVersion + 1 : 1;
                long nowMs = System.currentTimeMillis();
                InstalledAppStore.AppRecord candidate = new InstalledAppStore.AppRecord(
                        in.appId, finalName, in.sourceRepo, finalImg, in.imageDigest,
                        in.multiService ? "COMPOSE" : "SINGLE", in.appId,
                        hp, gp, cp, dataDir, nextVer, hasDb,
                        existing != null ? existing.installedAtMs : nowMs, nowMs);
                cb.onDeployComposeApp(candidate, finalYaml, !blocked && cb.isLinuxRunning());
            } catch (IOException ex) {
                Toast.makeText(act, "保存部署草稿失败：" + ex.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        dlg.show();
    }

    View buildCompatCard(AppCompatibility.Report r) {
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(act, 10), p.EDGE, UiKit.dp(act, 1)));
        card.setPadding(UiKit.dp(act, 12), UiKit.dp(act, 10), UiKit.dp(act, 12), UiKit.dp(act, 10));

        AppCompatibility.CompatTier tier = r.tier();
        int tierColor = tier == AppCompatibility.CompatTier.FULL_COMPATIBLE ? p.ACCENT
                : (tier == AppCompatibility.CompatTier.INCOMPATIBLE ? p.ERROR
                : (tier == AppCompatibility.CompatTier.CONDITIONAL ? p.WARN : p.INFO));
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(act, "兼容性分析报告（9 项检测）", 13, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiKit.badge(act, tier.label, tierColor, UiKit.withAlpha(tierColor, 28)));
        card.addView(head);
        int sumColor = r.deployBlocked ? p.ERROR : (!r.warnings.isEmpty() ? p.WARN : p.ACCENT);
        card.addView(UiKit.text(act, r.summaryLine(), 11, sumColor, true), UiKit.gapTop(act, 2));
        card.addView(UiKit.text(act, "运行时兼容：" + r.podmanCompatibilityNote(), 11, p.MUTED, false), UiKit.gapTop(act, 2));

        for (AppCompatibility.CheckItem ci : r.items) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int c = ci.level == AppCompatibility.Level.OK ? p.ACCENT
                    : (ci.level == AppCompatibility.Level.BLOCK ? p.ERROR
                    : (ci.level == AppCompatibility.Level.WARN ? p.WARN : p.MUTED));
            row.addView(UiKit.text(act, ci.label, 11, p.FG, true), UiKit.gapEnd(act, 6));
            row.addView(UiKit.badge(act, ci.statusText, c, UiKit.withAlpha(c, 28)), UiKit.gapEnd(act, 6));
            row.addView(UiKit.text(act, ci.detail, 11, p.MUTED, false),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(row, UiKit.gapTop(act, 4));
        }

        if (!r.detectedDatabases.isEmpty() || !r.detectedCaches.isEmpty()) {
            StringBuilder dep = new StringBuilder("识别到组件依赖：");
            if (!r.detectedDatabases.isEmpty()) dep.append("数据库=").append(r.detectedDatabases).append(" ");
            if (!r.detectedCaches.isEmpty()) dep.append("缓存=").append(r.detectedCaches);
            card.addView(UiKit.text(act, dep.toString(), 11, p.INFO, false), UiKit.gapTop(act, 6));
        }
        return card;
    }

    /** Builds the 2.5.4 Installed Apps Management Pane. */
    View buildInstalledAppsPane() {
        ScrollView scroll = new ScrollView(act);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 14), UiKit.dp(act, 16), UiKit.dp(act, 18));

        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout hdrText = new LinearLayout(act);
        hdrText.setOrientation(LinearLayout.VERTICAL);
        hdrText.addView(UiKit.text(act, "已安装应用管理（当前实例隔离）", 15, p.FG, true));
        installedSummaryTv = UiKit.text(act, "记录每个应用的镜像摘要、配置版本与持久化数据目录，支持启停、更新确认、版本回退与保留数据卸载。", 11, p.MUTED, false);
        hdrText.addView(installedSummaryTv, UiKit.gapTop(act, 2));
        hdr.addView(hdrText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button refreshBtn = UiKit.button(act, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        refreshBtn.setOnClickListener(v -> refreshInstalledApps());
        hdr.addView(refreshBtn);
        root.addView(hdr);

        installedListBox = new LinearLayout(act);
        installedListBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(installedListBox, UiKit.gapTop(act, 10));

        scroll.addView(root);
        refreshInstalledApps();
        return scroll;
    }

    void refreshInstalledApps() {
        if (installedListBox == null) return;
        installedListBox.removeAllViews();
        List<InstalledAppStore.AppRecord> apps = cb.appStore().list();
        if (installedSummaryTv != null) {
            installedSummaryTv.setText("当前实例共管理 " + apps.size() + " 个应用 · 记录镜像摘要与配置版本，更新数据库应用前强制二次确认。");
        }
        if (apps.isEmpty()) {
            installedListBox.addView(UiKit.emptyState(act, p, "暂无已安装应用",
                    "请前往「GitHub 开源项目」选择一个项目，点击「图形化部署向导」完成部署后即可在此统一启停、更新、回退与卸载。",
                    null, null));
            return;
        }
        for (InstalledAppStore.AppRecord rec : apps) {
            installedListBox.addView(buildInstalledAppCard(rec), UiKit.gapTop(act, 8));
        }
    }

    private View buildInstalledAppCard(InstalledAppStore.AppRecord r) {
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(act, 10), p.EDGE, UiKit.dp(act, 1)));
        card.setPadding(UiKit.dp(act, 12), UiKit.dp(act, 10), UiKit.dp(act, 12), UiKit.dp(act, 10));

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.text(act, r.displayName, 14, p.FG, true), UiKit.gapEnd(act, 8));
        top.addView(UiKit.badge(act, "v" + r.configVersion, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(act, 6));
        top.addView(UiKit.badge(act, r.deployMode, p.ACCENT, UiKit.withAlpha(p.ACCENT, 26)), UiKit.gapEnd(act, 6));
        if (r.hasDatabase) {
            top.addView(UiKit.badge(act, "含数据库", p.WARN, UiKit.withAlpha(p.WARN, 30)));
        }
        card.addView(top);

        card.addView(UiKit.mono(act, "镜像：" + r.imageRef + "  (" + r.shortDigest() + ")", 11, p.ACCENT), UiKit.gapTop(act, 4));
        String portInfo = r.hostPort > 0
                ? ("端口映射：Android :" + r.hostPort + " → UML :" + r.guestPort + " → 容器 :" + r.containerPort)
                : "端口映射：无 Web 端口";
        card.addView(UiKit.text(act, portInfo + " · 数据目录：" + r.dataDir, 11, p.MUTED, false), UiKit.gapTop(act, 2));

        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        boolean vmReady = GuestService.canSend();
        boolean canRollback = cb.appStore().listRevisions(r.appId).size() >= 2;
        addActBtn(actions, "启动", UiKit.BtnStyle.PRIMARY, vmReady, () -> cb.onAppAction(r, "start", null));
        addActBtn(actions, "停止", UiKit.BtnStyle.SECONDARY, vmReady, () -> cb.onAppAction(r, "stop", null));
        addActBtn(actions, "重启", UiKit.BtnStyle.SECONDARY, vmReady, () -> cb.onAppAction(r, "restart", null));
        addActBtn(actions, "检查更新", UiKit.BtnStyle.SECONDARY, !r.imageRef.isEmpty(), () -> checkAppUpdate(r));
        addActBtn(actions, "更新", UiKit.BtnStyle.ACCENT_OUTLINE, vmReady, () -> confirmUpdateApp(r));
        addActBtn(actions, "版本回退", UiKit.BtnStyle.SECONDARY, vmReady && canRollback, () -> confirmRollbackApp(r));
        addActBtn(actions, "日志", UiKit.BtnStyle.SECONDARY, vmReady, () -> cb.onOpenAppLogs(r));
        addActBtn(actions, "终端", UiKit.BtnStyle.SECONDARY, vmReady, () -> cb.onOpenAppTerminal(r));
        if (r.hostPort > 0) {
            addActBtn(actions, "打开 Web", UiKit.BtnStyle.ACCENT_OUTLINE, vmReady, () -> {
                try {
                    act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(r.webUrl())));
                } catch (Exception e) {
                    Toast.makeText(act, "无法打开浏览器：" + r.webUrl(), Toast.LENGTH_SHORT).show();
                }
            });
            boolean lanOpen = false;
            for (PortForwardStore.Mapping m : cb.portStore().list()) {
                if (m.hostPort == r.hostPort && m.lanExposed && m.enabled) { lanOpen = true; break; }
            }
            String lanIp = lanOpen ? NetworkDiagnostics.detectLanIpv4() : "";
            if (lanOpen && !lanIp.isEmpty()) {
                final String lanUrl = NetworkDiagnostics.buildLanUrl(lanIp, r.hostPort, "/");
                addActBtn(actions, "扫码", UiKit.BtnStyle.SECONDARY, true,
                        () -> NetworkCenterUi.showQrDialog(act, p, r.displayName + " · 局域网访问", lanUrl));
            }
        }
        addActBtn(actions, "卸载…", UiKit.BtnStyle.DANGER, true, () -> confirmUninstallApp(r));

        HorizontalScrollView hsv = new HorizontalScrollView(act);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.addView(actions);
        card.addView(hsv, UiKit.gapTop(act, 8));
        return card;
    }

    private void addActBtn(LinearLayout row, String label, UiKit.BtnStyle style, boolean enabled, Runnable onClick) {
        Button b = UiKit.button(act, p, label, style, true);
        UiKit.setBtnEnabled(b, enabled);
        b.setOnClickListener(v -> onClick.run());
        row.addView(b, UiKit.gapEnd(act, 6));
    }

    private void checkAppUpdate(InstalledAppStore.AppRecord r) {
        AlertDialog prog = new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("正在检查镜像更新")
                .setMessage("查询远端 OCI 清单：" + r.imageRef)
                .setCancelable(false)
                .show();
        bg.execute(() -> {
            OciRegistryClient.InspectResult remote = OciRegistryClient.inspect(r.imageRef, java.net.Proxy.NO_PROXY, true);
            InstalledAppStore.UpdateCheckResult res = InstalledAppStore.compareDigestForUpdate(r, remote);
            ui.post(() -> {
                if (prog.isShowing()) prog.dismiss();
                AlertDialog.Builder b = new AlertDialog.Builder(act, p.dialogTheme)
                        .setTitle("更新检查结果 · " + r.displayName)
                        .setMessage(res.summary + "\n本地摘要：" + r.shortDigest()
                                + (res.remoteDigest.isEmpty() ? "" : "\n远端摘要：" + res.remoteDigest))
                        .setNegativeButton("关闭", null);
                if ((res.state == InstalledAppStore.UpdateCheckState.UPDATE_AVAILABLE
                        || res.state == InstalledAppStore.UpdateCheckState.DIGEST_UNRECORDED) && GuestService.canSend()) {
                    b.setPositiveButton("前往更新…", (d, w) -> confirmUpdateApp(r));
                }
                b.show();
            });
        });
    }

    private void confirmUpdateApp(InstalledAppStore.AppRecord r) {
        StringBuilder msg = new StringBuilder();
        msg.append("应用：").append(r.displayName).append("（当前配置 v").append(r.configVersion).append("）\n");
        msg.append("当前镜像：").append(r.imageRef).append("\n");
        msg.append("当前摘要：").append(r.shortDigest()).append("\n\n");
        msg.append("更新将执行 docker compose pull 并重新创建容器（数据目录 ").append(r.dataDir).append(" 保留）。");
        if (r.hasDatabase) {
            msg.append("\n\n⚠️ 风险警告：检测到该应用包含数据库服务，禁止直接覆盖或降级数据结构！请确认已先在「设置」中完成实例或项目备份。");
        }
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle(r.hasDatabase ? "更新含数据库应用（高风险确认）" : "更新应用镜像")
                .setMessage(msg.toString())
                .setNegativeButton("取消", null)
                .setPositiveButton("确认拉取并更新", (d, w) -> cb.onAppAction(r, "update", null))
                .show();
    }

    private void confirmRollbackApp(InstalledAppStore.AppRecord r) {
        List<Integer> vers = cb.appStore().listRevisions(r.appId);
        if (vers.size() < 2) {
            Toast.makeText(act, "当前仅有初始版本 v" + r.configVersion + "，无可回退的历史配置", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("配置版本回退 · " + r.displayName)
                .setMessage("当前版本：v" + r.configVersion + "，已保存历史版本：" + vers + "\n确认回退到上一配置版本并重新应用吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认回退", (d, w) -> {
                    try {
                        String oldYaml = cb.appStore().rollbackPrevious(r.appId);
                        refreshInstalledApps();
                        cb.onAppAction(r, "rollback", oldYaml);
                    } catch (IOException ex) {
                        Toast.makeText(act, "回退失败：" + ex.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    private void confirmUninstallApp(InstalledAppStore.AppRecord r) {
        String[] opts = {
                "保留数据卸载（移除容器，保留 " + r.dataDir + "）",
                "彻底卸载（移除容器并尝试清理卷，不可恢复）"
        };
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("卸载应用 · " + r.displayName)
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        cb.onAppAction(r, "uninstall_keep_data", null);
                    } else {
                        new AlertDialog.Builder(act, p.dialogTheme)
                                .setTitle("二次确认彻底卸载")
                                .setMessage("将停止并移除容器及相关卷（数据目录 " + r.dataDir + " 可能被删除），确认继续？")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("确认彻底卸载", (d2, w2) -> cb.onAppAction(r, "uninstall_purge", null))
                                .show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static int parsePort(String s, int def) {
        try {
            int v = Integer.parseInt(s.trim());
            return (v > 0 && v <= 65535) ? v : def;
        } catch (Exception e) {
            return def;
        }
    }
}
