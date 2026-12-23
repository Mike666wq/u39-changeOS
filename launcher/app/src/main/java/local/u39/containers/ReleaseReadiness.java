package local.u39.containers;

import java.util.*;

/**
 * 3.0 Tablet-Standalone Self-Audit & Release Readiness Evaluator.
 * Runs entirely on-device without requiring a connected PC.
 */
final class ReleaseReadiness {

    static final class CheckItem {
        final String name;
        final boolean passed;
        final String statusLabel;
        final String detail;

        CheckItem(String name, boolean passed, String statusLabel, String detail) {
            this.name = name;
            this.passed = passed;
            this.statusLabel = statusLabel;
            this.detail = detail;
        }
    }

    static final class Report {
        final List<CheckItem> items;
        final int passedCount;
        final int totalCount;

        Report(List<CheckItem> items) {
            this.items = Collections.unmodifiableList(items);
            int ok = 0;
            for (CheckItem it : items) if (it.passed) ok++;
            this.passedCount = ok;
            this.totalCount = items.size();
        }
    }

    static Report evaluate(InstanceContext ctx, boolean cleanUnmount, int lanExposedPorts,
                           boolean encryptionOk, StabilityTracker.Summary stability, int historySamples) {
        List<CheckItem> out = new ArrayList<>();

        boolean isoOk = ctx != null && ctx.instanceId != null && !ctx.instanceId.isEmpty() && ctx.diskPath != null;
        out.add(new CheckItem("多实例上下文隔离", isoOk, isoOk ? "通过" : "异常",
                isoOk ? ("当前实例 " + ctx.displayName + " (" + ctx.instanceId + ") 绑定独立数据盘 " + ctx.diskPath.getName())
                      : "未解析到有效实例上下文"));

        out.add(new CheckItem("数据盘洁净卸载", cleanUnmount, cleanUnmount ? "洁净" : "需检查",
                cleanUnmount ? "上次运行记录包含 U39:CLEAN 洁净卸盘信号"
                             : "未检测到洁净卸盘信号，建议执行只读 e2fsck -f -n"));

        boolean netSafe = (lanExposedPorts == 0);
        out.add(new CheckItem("默认回环端口安全", netSafe, netSafe ? "仅本机" : ("已开放 " + lanExposedPorts + " 条"),
                netSafe ? "所有服务端口仅监听 127.0.0.1，局域网默认关闭"
                        : "存在 0.0.0.0 局域网暴露端口，请确认应用访问鉴权"));

        out.add(new CheckItem("AES-256-GCM 加密备份引擎", encryptionOk, encryptionOk ? "就绪" : "不可用",
                encryptionOk ? "PBKDF2-HMAC-SHA256 + AES-256-GCM 加解密与篡改校验自检通过"
                             : "当前环境 JCA AES-GCM 自检失败"));

        int specCount = DistroSpec.supportedProfiles().size();
        out.add(new CheckItem("多发行版 ARM64 兼容规范", specCount >= 3, specCount + " 套规范",
                "已内置 Alpine / Debian / Ubuntu ARM64 SquashFS 兼容评估规范"));

        String tier = (stability != null && stability.enduranceTier != null) ? stability.enduranceTier : "尚未记录运行态";
        boolean longRunDone = stability != null && stability.maxContinuousUptimeSec >= 7200L;
        out.add(new CheckItem("长期无人值守耐力", longRunDone, longRunDone ? "已达长跑门槛" : "待长跑验证",
                "当前阶段：" + tier + "（样本 " + historySamples + "/" + StabilityTracker.MAX_POINTS
                        + "；≥2h / ≥8h 过夜需真实长跑实测）"));

        return new Report(out);
    }

    /** 4.0 10-Dimension Full-Stack Tablet-Standalone Self-Audit (v3.0 core + v3.2-v3.6 subsystems). */
    static Report evaluateFullStack(InstanceContext ctx, boolean cleanUnmount, int lanExposedPorts,
                                    boolean encryptionOk, StabilityTracker.Summary stability, int historySamples) {
        Report base = evaluate(ctx, cleanUnmount, lanExposedPorts, encryptionOk, stability, historySamples);
        List<CheckItem> out = new ArrayList<>(base.items);

        boolean rootParserOk = RootManager.parseIdentityOutput(0, false, false, "uid=0(root) gid=0(root)").isFullRoot()
                && !RootManager.parseIdentityOutput(0, false, false, "uid=1000(system) euid=0(root)").isFullRoot();
        out.add(new CheckItem("Root 严格身份解析 (v3.2)", rootParserOk, rootParserOk ? "通过" : "异常",
                rootParserOk ? "精确区分 uid/euid/gid/egid，已阻断子串与部分特权误判"
                             : "RootManager 身份解析自检失败"));

        boolean termOk = TerminalSessionManager.Kind.values().length >= 7
                && !TerminalSessionManager.redactLogChunk("AUTH secret-token-123").contains("secret-token-123");
        out.add(new CheckItem("7 类终端与日志脱敏 (v3.3)", termOk, termOk ? "通过" : "异常",
                termOk ? "已支持 7 类终端隔离、有界 64 KiB 脱敏日志与扩展快捷键"
                       : "终端类型或脱敏日志自检失败"));

        boolean ghOk = GitHubCatalog.classifyReleaseAsset("app-linux-arm64.tar.gz") == GitHubCatalog.AssetKind.ARM64_BINARY
                && GitHubCatalog.classifyReleaseAsset("app-linux-amd64.tar.gz") == GitHubCatalog.AssetKind.OTHER
                && GitHubCatalog.CURATED.size() >= 12;
        out.add(new CheckItem("GitHub 五段发现与 ARM64 筛选 (v3.5)", ghOk, ghOk ? "通过" : "异常",
                ghOk ? ("Releases ARM64 资产分类正常，内置 " + GitHubCatalog.CURATED.size() + " 款离线精选 ARM64 应用")
                     : "GitHub 产物发现或资产分类自检失败"));

        RecoveryManager.Ext4Superblock sb = (ctx != null && ctx.diskPath != null)
                ? RecoveryManager.inspectExt4Superblock(ctx.diskPath) : null;
        boolean sbOk = sb != null && (!sb.fileExists || (sb.validMagic && !sb.hasFsErrors() && !sb.sizeMismatch));
        String sbLabel = (sb == null || !sb.fileExists) ? "待初始化" : (sbOk ? "Ext4 正常" : "需检查");
        String sbDetail = (sb == null) ? "未定位数据盘路径" : sb.summaryLine();
        out.add(new CheckItem("Ext4 超级块只读自检 (v3.6)", sbOk, sbLabel, sbDetail));

        return new Report(out);
    }

    /** v4.3 14-Dimension Full-Stack Tablet-Standalone Self-Audit (v4.0 + v4.2/v4.3 Root/Handshake/Memory). */
    static Report evaluateV43(InstanceContext ctx, boolean cleanUnmount, int lanExposedPorts,
                              boolean encryptionOk, StabilityTracker.Summary stability, int historySamples,
                              RootManager.RootSnapshot rootSnap, EnvironmentHub.HostMemorySnapshot hostMem) {
        Report base = evaluateFullStack(ctx, cleanUnmount, lanExposedPorts, encryptionOk, stability, historySamples);
        List<CheckItem> out = new ArrayList<>(base.items);

        // 11. Android 11 package visibility & Root manager state
        boolean mgrOk = rootSnap != null && (rootSnap.primaryBackend == RootManager.Backend.NONE
                || rootSnap.lifecycleState != RootManager.AuthLifecycleState.MANAGER_MISSING);
        String mgrLabel = rootSnap == null ? "未探测"
                : (rootSnap.primaryBackend == RootManager.Backend.NONE ? "纯非 Root"
                : (rootSnap.managerState != null ? rootSnap.managerState.label : rootSnap.lifecycleState.label));
        String mgrDetail = rootSnap == null ? "尚未执行只读 Root 探测"
                : (rootSnap.primaryBackend == RootManager.Backend.NONE
                ? "未检测到 su 后端，默认安全免 Root 模式"
                : ("后端=" + rootSnap.primaryBackend.label + " · 管理器=" + rootSnap.primaryBackend.managerPackage
                + " · 生命周期=" + rootSnap.lifecycleState.label));
        out.add(new CheckItem("Android 11 包可见性与授权管理器 (v4.3)", mgrOk, mgrLabel, mgrDetail));

        // 12. Root daemon & split timeout policy
        boolean timeoutOk = RootManager.INTERACTIVE_AUTH_TIMEOUT_MS >= 30_000L
                && RootManager.COMMAND_TIMEOUT_MS <= 15_000L;
        boolean daemonOk = rootSnap == null || rootSnap.primaryBackend == RootManager.Backend.NONE
                || !rootSnap.lifecycleState.isDaemonDown();
        boolean d12Ok = timeoutOk && daemonOk;
        String d12Label = !daemonOk ? "守护进程停止" : (timeoutOk ? "策略正常" : "超时异常");
        String d12Detail = "交互授权 " + (RootManager.INTERACTIVE_AUTH_TIMEOUT_MS / 1000) + "s · 普通命令 "
                + (RootManager.COMMAND_TIMEOUT_MS / 1000) + "s"
                + (rootSnap != null && !rootSnap.daemonState.isEmpty() ? (" · sudaemon=" + rootSnap.daemonState) : "");
        out.add(new CheckItem("Root 守护进程与超时分层 (v4.3)", d12Ok, d12Label, d12Detail));

        // 13. Terminal in-session real identity handshake verifier self-test
        String nonce = "selfcheck";
        boolean hsOk = LocalShellSession.verifyHandshakeBlock(
                        "U39_HS_BEGIN_selfcheck\nU39_ID_LINE=uid=0(root) gid=0(root)\nU39_RU=0\nU39_EU=0\nU39_HS_END_selfcheck\n",
                        nonce, 0, false, false).isFullRoot()
                && !LocalShellSession.verifyHandshakeBlock(
                        "U39_HS_BEGIN_selfcheck\nU39_ID_LINE=uid=1000(system) euid=0(root)\nU39_HS_END_selfcheck\n",
                        nonce, 0, false, false).isFullRoot()
                && !LocalShellSession.verifyHandshakeBlock("fake prompt #", nonce, 0, false, false).isFullRoot();
        out.add(new CheckItem("终端真身份握手校验 (v4.3)", hsOk, hsOk ? "通过" : "异常",
                hsOk ? "已阻断伪造标记、缺失标记与部分特权假连接" : "LocalShellSession 握手校验自检失败"));

        // 14. 4 GB host memory headroom for UML + Debian coexistence
        boolean memOk = hostMem == null || hostMem.level == EnvironmentHub.MemLevel.OK
                || hostMem.level == EnvironmentHub.MemLevel.UNKNOWN;
        String memLabel = hostMem == null ? "未读取" : hostMem.level.label;
        String memDetail = hostMem == null ? "未读取 /proc/meminfo" : hostMem.formatSummary()
                + "（阈值：<1024 MiB 偏紧，<512 MiB 告急）";
        out.add(new CheckItem("4 GB 宿主内存共存水位 (v4.3)", memOk, memLabel, memDetail));

        return new Report(out);
    }

    static String formatReport(Report r) {
        return formatWithHeader("U39 Linux 3.0 平板独立自检报告", r);
    }

    static String formatFullStackReport(Report r) {
        return formatWithHeader("U39 Linux 4.0 平板独立全栈自检报告", r);
    }

    static String formatV43Report(Report r) {
        return formatWithHeader("U39 Linux 4.3 平板独立全栈自检报告", r);
    }

    private static String formatWithHeader(String header, Report r) {
        StringBuilder sb = new StringBuilder();
        sb.append(header).append("（通过 ")
          .append(r.passedCount).append("/").append(r.totalCount).append(" 项）\n\n");
        for (CheckItem it : r.items) {
            sb.append(it.passed ? "[OK] " : "[注意] ")
              .append(it.name).append(" · ").append(it.statusLabel)
              .append("\n    ").append(it.detail).append("\n");
        }
        return sb.toString().trim();
    }
}
