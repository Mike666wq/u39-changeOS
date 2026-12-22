package local.u39.containers;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 2.2 Structured, strictly redacted diagnostics report builder.
 * Collects version, health, instance, port, recovery, and thermal/power summaries
 * while scrubbing session tokens, proxy credentials, bearer tokens, and private keys.
 */
final class DiagnosticsReport {
    private static final Pattern PAT_U39_TOK = Pattern.compile("u39_tok=[0-9a-fA-F]{16,128}");
    private static final Pattern PAT_PROXY_CRED = Pattern.compile("(https?|socks5?)://[^\\s/@]+:[^\\s/@]+@");
    private static final Pattern PAT_BEARER = Pattern.compile("(?i)(Authorization\\s*:\\s*Bearer\\s+|Bearer\\s+)[A-Za-z0-9._\\-]{8,}");
    private static final Pattern PAT_KV_SECRET = Pattern.compile("(?i)(token|password|passwd|secret|api_key|apikey)\\s*([=:])\\s*[^\\s,;\"']+");
    private static final Pattern PAT_PRIV_KEY = Pattern.compile("(?s)-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----.*?-----END [A-Z0-9 ]*PRIVATE KEY-----");

    static String redact(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw;
        s = PAT_PRIV_KEY.matcher(s).replaceAll("[REDACTED_PRIVATE_KEY]");
        s = PAT_U39_TOK.matcher(s).replaceAll("u39_tok=[REDACTED]");
        s = PAT_PROXY_CRED.matcher(s).replaceAll("$1://[REDACTED]@");
        s = PAT_BEARER.matcher(s).replaceAll("$1[REDACTED]");
        s = PAT_KV_SECRET.matcher(s).replaceAll("$1$2[REDACTED]");
        return s;
    }

    static String readSelinuxMode() {
        try {
            Process p = new ProcessBuilder("getenforce").redirectErrorStream(true).start();
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                String line = br.readLine();
                p.waitFor();
                if (line != null && !line.trim().isEmpty()) return line.trim();
            }
        } catch (Exception ignored) {
        }
        return "Enforcing/Restricted";
    }

    static String build(
            String appVersionName,
            long appVersionCode,
            String deviceSummary,
            String selinuxMode,
            boolean onlineMode,
            boolean autoCompose,
            int defCpus,
            int defMemMb,
            File homeDir,
            HealthState healthState,
            PortForwardStore portStore,
            String extraLogSnippet
    ) {
        StringBuilder sb = new StringBuilder();
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        sb.append("=== U39 Linux 脱敏诊断报告 ===\n");
        sb.append("生成时间: ").append(now).append('\n');
        sb.append("应用版本: v").append(appVersionName).append(" (versionCode ").append(appVersionCode).append(")\n");
        sb.append("设备环境: ").append(deviceSummary == null ? "unknown" : deviceSummary).append('\n');
        sb.append("SELinux: ").append(selinuxMode == null ? "unknown" : selinuxMode).append('\n');
        sb.append("网络开关: ").append(onlineMode ? "联网模式" : "离线模式")
                .append(" · 自动 Compose: ").append(autoCompose ? "开启" : "关闭").append('\n');

        // Active & total instances
        try {
            InstanceStore iStore = new InstanceStore(homeDir);
            List<InstanceStore.InstanceSpec> list = iStore.listInstances(defCpus, defMemMb);
            InstanceStore.InstanceSpec act = iStore.activeInstance(defCpus, defMemMb);
            int c = act.isDefault() ? defCpus : act.cpus;
            int m = act.isDefault() ? defMemMb : act.memMb;
            sb.append("Linux 实例: 共 ").append(list.size()).append(" 个 · 当前活跃: ")
                    .append(act.name).append(" (").append(act.id).append(", ")
                    .append(c).append(" 核 / ").append(m).append(" MiB, :").append(act.webPort).append(")\n");
        } catch (Exception e) {
            sb.append("Linux 实例: 读取失败 (").append(e.getMessage()).append(")\n");
        }

        // Port forwards
        if (portStore != null) {
            List<PortForwardStore.Mapping> rules = portStore.list();
            sb.append("端口转发: ").append(rules.size()).append(" 条规则");
            for (PortForwardStore.Mapping r : rules) {
                sb.append(" [").append(r.bindAddress()).append(':').append(r.hostPort)
                        .append("->").append(r.guestPort).append(']');
            }
            sb.append('\n');
        }

        // 6-dimension health
        if (healthState != null) {
            sb.append("\n[六维健康状态]\n");
            for (HealthState.Dim d : HealthState.Dim.values()) {
                HealthState.DimStatus e = healthState.get(d);
                if (e == null) continue;
                sb.append("  ").append(d.name()).append(": ").append(e.level.name())
                        .append(" (").append(e.label).append(')');
                if (e.detail != null && !e.detail.isEmpty()) {
                    sb.append(" — ").append(e.detail);
                }
                sb.append('\n');
            }
        }

        // Recovery state (strictly bound to active instance)
        try {
            InstanceContext ctx = InstanceContext.resolveActive(homeDir, defCpus, defMemMb);
            RecoveryManager rm = new RecoveryManager(homeDir, ctx.instanceDir);
            RecoveryManager.State rs = rm.loadState();
            sb.append("\n[恢复与磁盘记录]\n");
            sb.append("  实例数据盘: ").append(ctx.instanceId).append("/data.img (")
                    .append(ctx.diskPath.isFile() ? GuestFiles.formatDiskSize(ctx.diskPath.length()) : "尚未初始化").append(")\n");
            sb.append("  上次退出原因: ").append(rs.lastReason)
                    .append(" · 洁净卸载: ").append(rs.cleanUnmount ? "是" : "否")
                    .append(" · 最近事件: ").append(rs.lastEvent).append('\n');
        } catch (Exception e) {
            sb.append("\n[恢复与磁盘记录] 读取失败: ").append(e.getMessage()).append('\n');
        }

        // Thermal & power baseline
        try {
            ThermalPowerBench bench = new ThermalPowerBench(homeDir);
            List<ThermalPowerBench.Sample> samples = bench.load();
            sb.append("\n[温度与功耗基线]\n  ").append(ThermalPowerBench.formatDeltaSummary(samples)).append('\n');
        } catch (Exception ignored) {
        }

        if (extraLogSnippet != null && !extraLogSnippet.trim().isEmpty()) {
            sb.append("\n[最近事件摘要（已脱敏）]\n").append(extraLogSnippet.trim()).append('\n');
        }

        return redact(sb.toString());
    }
}
