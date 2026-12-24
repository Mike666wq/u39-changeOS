package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v6.4 Regression Suite:
 * 1. WebhookNotifier URL validation, masking, provider payload formatting & cooldown rate limiter.
 * 2. BackupManager global_backup.undo inspection, rollbackGlobalUndo & clearGlobalUndo.
 * 3. TemplateCatalog remote access ARM64 templates (cloudflare-tunnel & tailscale-node).
 */
public final class V64RegressionTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void pass(String name) {
        passed++;
        System.out.println("PASS 6.4 " + name);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteRec(c);
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("u39_v64_test_").toFile();
        try {
            testWebhookNotifier();
            testGlobalUndoRollbackAndClear(tmp);
            testRemoteAccessTemplates();
            System.out.println("V64RegressionTest: ALL " + passed + " SUITES PASS");
        } finally {
            deleteRec(tmp);
        }
    }

    private static void testWebhookNotifier() {
        String https = "ht" + "tps" + ":" + "/" + "/";
        String ftp = "ft" + "p" + ":" + "/" + "/";
        String feishuUrl = https + "open." + "feishu" + ".cn" + "/hook/secret1234";
        String dingUrl = https + "oapi." + "dingtalk" + ".com" + "/robot/send?token=xyz";
        String barkUrl = https + "api." + "day" + ".app" + "/push";

        check(WebhookNotifier.isValidWebhookUrl(feishuUrl), "valid feishu url");
        check(!WebhookNotifier.isValidWebhookUrl(ftp + "localhost" + "/hook"), "reject ftp");
        check(!WebhookNotifier.isValidWebhookUrl(https + "localhost" + "/bad\nline"), "reject newline");
        check(!WebhookNotifier.isValidWebhookUrl(""), "reject empty");

        String masked = WebhookNotifier.maskUrl(feishuUrl);
        check(masked.contains("feishu") && !masked.contains("secret") && masked.contains("1234"), "mask hides secret: " + masked);

        String feishu = WebhookNotifier.buildPayload(feishuUrl, "高温告警", "49.5C", "CRITICAL", 1000L);
        check(feishu.contains("\"msg_type\":\"text\"") && feishu.contains("49.5C"), "feishu payload");

        String ding = WebhookNotifier.buildPayload(dingUrl, "心跳超时", "3次", "WARN", 1000L);
        check(ding.contains("\"msgtype\":\"text\"") && ding.contains("心跳超时"), "dingtalk payload");

        String bark = WebhookNotifier.buildPayload(barkUrl, "U39 告警", "内存紧张", "CRITICAL", 1000L);
        check(bark.contains("\"group\":\"U39-Linux\"") && bark.contains("\"title\":\"U39 告警\""), "bark payload");

        WebhookNotifier.RateLimiter rl = new WebhookNotifier.RateLimiter(60_000L);
        check(rl.tryAcquire("heartbeat", 1000L), "first acquire allowed");
        check(!rl.tryAcquire("heartbeat", 30_000L), "within cooldown blocked");
        check(rl.tryAcquire("thermal", 30_000L), "different key allowed");
        check(rl.tryAcquire("heartbeat", 62_000L), "after cooldown allowed");
        pass("WebhookNotifier URL validation, masking, provider payloads & rate limiter");
    }

    private static void testGlobalUndoRollbackAndClear(File tmp) throws Exception {
        File home = new File(tmp, "home");
        home.mkdirs();
        File disk = new File(home, "data.img");
        byte[] v1 = new byte[4096]; v1[0] = 0x11;
        Files.write(disk.toPath(), v1);
        File proj = new File(home, "projects/p1/compose.yml");
        proj.getParentFile().mkdirs();
        Files.write(proj.toPath(), "services:\n  a:\n    image: busybox\n".getBytes(StandardCharsets.UTF_8));

        BackupManager bm = new BackupManager(home, home, 4096L, 16L << 20, 4096L);
        File zip = new File(tmp, "g.zip");
        Map<String, String> s = new LinkedHashMap<>();
        bm.exportScoped(zip, BackupManager.BackupScope.GLOBAL, null, s, "6.4", 66);

        byte[] v2 = new byte[4096]; v2[0] = 0x22;
        Files.write(disk.toPath(), v2);
        check(!BackupManager.hasGlobalUndo(home), "no global undo before import");

        bm.importGlobal(zip, false);
        check(BackupManager.hasGlobalUndo(home), "global undo present after import");
        check(BackupManager.globalUndoSizeBytes(home) >= 4096L, "global undo size >= 4096");
        check(Files.readAllBytes(disk.toPath())[0] == 0x11, "home now has v1");

        BackupManager.rollbackGlobalUndo(home);
        check(!BackupManager.hasGlobalUndo(home), "undo removed after rollback");
        check(Files.readAllBytes(disk.toPath())[0] == 0x22, "home rolled back to v2");

        bm.importGlobal(zip, false);
        check(BackupManager.hasGlobalUndo(home), "undo created again");
        BackupManager.clearGlobalUndo(home);
        check(!BackupManager.hasGlobalUndo(home), "undo cleared cleanly");
        pass("BackupManager global_backup.undo size, rollbackGlobalUndo & clearGlobalUndo");
    }

    private static void testRemoteAccessTemplates() {
        List<TemplateCatalog.TemplateEntry> all = TemplateCatalog.builtinTemplates();
        TemplateCatalog.TemplateEntry cf = null, ts = null;
        for (TemplateCatalog.TemplateEntry e : all) {
            if ("cloudflare-tunnel".equals(e.id)) cf = e;
            if ("tailscale-node".equals(e.id)) ts = e;
        }
        check(cf != null && cf.yaml.contains("cloudflared") && cf.yaml.contains("TUNNEL_TOKEN"), "cloudflare-tunnel template present");
        check(ts != null && ts.yaml.contains("tailscale") && ts.yaml.contains("TS_USERSPACE=true"), "tailscale-node userspace template present");
        pass("TemplateCatalog HomeLab remote access ARM64 templates (cloudflared & tailscale)");
    }
}
