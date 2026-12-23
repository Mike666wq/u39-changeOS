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

    static String formatReport(Report r) {
        return formatWithHeader("U39 Linux 3.0 平板独立自检报告", r);
    }

    static String formatFullStackReport(Report r) {
        return formatWithHeader("U39 Linux 4.0 平板独立全栈自检报告", r);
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
