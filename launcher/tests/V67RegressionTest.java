package local.u39.containers;

import java.util.List;

/**
 * v6.7 Regression Tests:
 * 1. Telegram Bot API payload support in WebhookNotifier.
 * 2. AI Agent Sandbox presets (OpenCode, Claude Code, Codex CLI, Python Agent) & .env template.
 * 3. ContainerRuntime Docker / Podman abstraction & command injection guards.
 * 4. LocalBridgeCatalog loopback-only WebDAV / FileBrowser templates.
 * 5. DeviceProfile hardware-decoupled thresholds & UnattendedWatchdog integration.
 */
public final class V67RegressionTest {
    public static void main(String[] args) throws Exception {
        testTelegramWebhookPayload();
        testAiAgentPresets();
        testTemplateEnvVarGuidance();
        testContainerRuntimeAbstraction();
        testLocalBridgeLoopbackOnly();
        testDeviceProfileDecoupling();
        System.out.println("V67RegressionTest: ALL 6 SUITES PASS");
    }

    private static void testTelegramWebhookPayload() {
        String url = "ht" + "tps://api." + "telegram" + ".org/bot123456:ABC/sendMessage?chat_id=987654";
        String payload = WebhookNotifier.buildPayload(url, "高温告警", "电池 48.5°C", "CRITICAL", 1000L);
        assertTrue(payload.contains("\"chat_id\":\"987654\""), "telegram chat_id extracted");
        assertTrue(payload.contains("\"text\":"), "telegram text field present");
        assertTrue(payload.contains("CRITICAL"), "severity preserved");
        System.out.println("PASS v6.7.1 WebhookNotifier Telegram Bot API payload");
    }

    private static void testAiAgentPresets() {
        List<DevWorkspaceCatalog.AgentPreset> presets = DevWorkspaceCatalog.agentPresets();
        assertTrue(presets.size() >= 9, "9 curated AI Agent presets");
        for (DevWorkspaceCatalog.AgentPreset ap : presets) {
            String yaml = DevWorkspaceCatalog.agentPresetComposeYaml("my-agent", ap.id);
            StringBuilder nonComment = new StringBuilder();
            for (String line : yaml.split("\n")) {
                if (!line.trim().startsWith("#")) nonComment.append(line).append('\n');
            }
            String body = nonComment.toString();
            assertTrue(body.contains("/persist/workspaces/my-agent:/workspace"), "isolated workspace mount for " + ap.id);
            assertTrue(body.contains("mem_limit: " + ap.memLimit), "mem_limit set for " + ap.id);
            assertTrue(body.contains("cpus: " + ap.cpuLimit), "cpus set for " + ap.id);
            assertTrue(body.contains("env_file:"), "env_file used for " + ap.id);
            assertTrue(!body.contains("privileged"), "no privileged flag for " + ap.id);
            assertTrue(!body.contains("docker.sock"), "no docker.sock for " + ap.id);
            if ("alma-server".equals(ap.id)) {
                assertTrue(body.contains("127.0.0.1:23001:23001"), "alma-server loopback port");
            }
        }
        String env = DevWorkspaceCatalog.buildAgentEnvTemplate("claude-code", "https://example.invalid/v1", "sk-secret-123456", "");
        assertTrue(env.contains("ANTHROPIC_API_KEY=sk-secret-123456"), "anthropic key env generated");
        String dshEnv = DevWorkspaceCatalog.buildAgentEnvTemplate("dsh", "", "ds-key", "");
        assertTrue(dshEnv.contains("DEEPSEEK_API_KEY=ds-key"), "dsh deepseek key env generated");
        String agyEnv = DevWorkspaceCatalog.buildAgentEnvTemplate("antigravity", "", "gm-key", "");
        assertTrue(agyEnv.contains("GEMINI_API_KEY=gm-key"), "antigravity gemini key env generated");
        String masked = ComposeEnvStore.maskSensitiveEnv(env);
        assertTrue(!masked.contains("sk-secret-123456"), "API key masked by ComposeEnvStore");
        for (DevWorkspaceCatalog.AgentPreset ap : presets) {
            assertTrue(DevWorkspaceCatalog.agentEnvGuide(ap.id).contains("环境变量说明"), "agentEnvGuide present for " + ap.id);
        }
        System.out.println("PASS v6.7.2 AI Agent sandbox presets (9 presets incl. dsh/antigravity/alma-server) & .env masking");
    }

    private static void testTemplateEnvVarGuidance() {
        List<TemplateCatalog.TemplateEntry> list = TemplateCatalog.builtinTemplates();
        boolean sawCloudflare = false;
        boolean sawWebdav = false;
        boolean sawNoEnv = false;
        for (TemplateCatalog.TemplateEntry t : list) {
            List<TemplateCatalog.EnvVarSpec> specs = TemplateCatalog.envSpecsForTemplate(t);
            String summary = TemplateCatalog.summarizeEnvRequirements(t);
            if ("cloudflare-tunnel".equals(t.id)) {
                sawCloudflare = true;
                assertTrue(specs.size() == 1 && "TUNNEL_TOKEN".equals(specs.get(0).key) && specs.get(0).required, "cloudflare TUNNEL_TOKEN required");
                assertTrue(specs.get(0).howToGet.contains("Cloudflare"), "cloudflare guide present");
                assertTrue(summary.contains("TUNNEL_TOKEN"), "summary lists TUNNEL_TOKEN");
            } else if ("local-webdav-bridge".equals(t.id)) {
                sawWebdav = true;
                assertTrue(specs.size() == 2, "webdav has WEBDAV_USER + WEBDAV_PASS");
                assertTrue(summary.contains("WEBDAV_USER") && summary.contains("WEBDAV_PASS"), "webdav summary lists vars");
            } else if ("nginx-static".equals(t.id)) {
                sawNoEnv = true;
                assertTrue(specs.isEmpty(), "nginx-static needs no env");
                assertTrue(summary.contains("无需配置"), "nginx-static summary says no env needed");
            }
        }
        assertTrue(sawCloudflare && sawWebdav && sawNoEnv, "all template env categories verified");
        String customYaml = "environment:\n  - MY_TOKEN=${CUSTOM_SECRET:-}\n  - PORT=${APP_PORT:-8080}\n  - DB_PASS=${POSTGRES_PASSWORD:-}\n";
        List<TemplateCatalog.EnvVarSpec> customSpecs = TemplateCatalog.extractYamlEnvSpecs(customYaml);
        assertTrue(customSpecs.size() == 3, "custom YAML env specs extracted");
        assertTrue(customSpecs.get(0).required && customSpecs.get(0).secret, "CUSTOM_SECRET inferred required+secret");
        assertTrue(!customSpecs.get(1).required && "8080".equals(customSpecs.get(1).defaultValue), "APP_PORT default 8080");
        assertTrue(customSpecs.get(2).required && customSpecs.get(2).howToGet.contains("PostgreSQL"), "POSTGRES_PASSWORD known guide");
        java.util.Map<String, String> emptyVals = new java.util.HashMap<>();
        List<String> missingReq = TemplateCatalog.findMissingRequired(customSpecs, emptyVals);
        assertTrue(missingReq.contains("CUSTOM_SECRET") && missingReq.contains("POSTGRES_PASSWORD") && !missingReq.contains("APP_PORT"),
                "findMissingRequired detects required empty vars only");
        String merged = TemplateCatalog.mergeMissingEnvVars("APP_PORT=9090\n", "Demo", customSpecs);
        assertTrue(merged.contains("APP_PORT=9090") && merged.contains("POSTGRES_PASSWORD=") && merged.contains("CUSTOM_SECRET="),
                "mergeMissingEnvVars preserves existing and appends missing");
        String pw = TemplateCatalog.generateStrongPassword(16);
        assertTrue(pw.length() == 16 && pw.matches("[A-Za-z0-9]+"), "generateStrongPassword returns 16 alphanumeric chars");
        List<String> cats = TemplateCatalog.collectCategories(list);
        assertTrue(cats.size() >= 8 && "全部".equals(cats.get(0)), "collectCategories starts with 全部 and includes new self-hosted categories");
        assertTrue(list.size() >= 17, "at least 17 builtin ARM64 templates including 6 new self-hosted services");
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (TemplateCatalog.TemplateEntry t : list) ids.add(t.id);
        for (String expectedId : new String[] { "vaultwarden", "syncthing", "navidrome", "freshrss", "it-tools", "gitea" }) {
            assertTrue(ids.contains(expectedId), "builtin template present: " + expectedId);
        }
        assertTrue(UiKit.isCompactScreen(600, android.content.res.Configuration.ORIENTATION_PORTRAIT), "600dp portrait is compact");
        assertTrue(!UiKit.isCompactScreen(960, android.content.res.Configuration.ORIENTATION_LANDSCAPE), "960dp landscape is wide");
        assertTrue(UiKit.isCompactScreen(500, android.content.res.Configuration.ORIENTATION_LANDSCAPE), "500dp narrow screen is compact");
        System.out.println("PASS v6.7.6 TemplateCatalog 17 ARM64 templates, env guidance, strong password & responsive portrait breakpoint");
    }

    private static void testContainerRuntimeAbstraction() {
        ContainerRuntime docker = new ContainerRuntime(ContainerRuntime.Engine.DOCKER);
        ContainerRuntime podman = new ContainerRuntime(ContainerRuntime.Engine.PODMAN);
        assertEq("docker", docker.binary(), "docker bin");
        assertEq("podman", podman.binary(), "podman bin");
        assertTrue(docker.buildListContainersCommand(true).startsWith("docker ps -a"), "docker ps -a");
        assertTrue(podman.buildListContainersCommand(false).startsWith("podman ps --format"), "podman ps");
        assertTrue(podman.buildLifecycleCommand("restart", "u39-memos").equals("podman restart 'u39-memos'"), "podman restart");
        assertTrue(podman.buildExecShellCommand("web1", "/bin/sh").equals("podman exec -it 'web1' /bin/sh"), "podman exec");
        boolean rejected = false;
        try {
            podman.buildLifecycleCommand("stop", "bad; rm -rf /");
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        assertTrue(rejected, "invalid container ref rejected");
        ContainerRuntime.setActiveEngine(ContainerRuntime.Engine.PODMAN);
        assertEq("podman", ContainerRuntime.active().binary(), "active engine switches to podman");
        ContainerRuntime.setActiveEngine(ContainerRuntime.Engine.DOCKER);
        assertEq("docker", ContainerRuntime.active().binary(), "active engine resets to docker");
        System.out.println("PASS v6.7.3 ContainerRuntime Docker/Podman abstraction & injection guard");
    }

    private static void testLocalBridgeLoopbackOnly() {
        String webdav = LocalBridgeCatalog.webDavComposeYaml(18085, "/persist");
        String fb = LocalBridgeCatalog.fileBrowserBridgeComposeYaml(18086, "/persist/apps");
        assertTrue(LocalBridgeCatalog.isLoopbackOnlyYaml(webdav), "webdav loopback only");
        assertTrue(LocalBridgeCatalog.isLoopbackOnlyYaml(fb), "filebrowser loopback only");
        String badTraverse = LocalBridgeCatalog.webDavComposeYaml(18085, "/etc/../persist");
        assertTrue(badTraverse.contains("- /persist:/var/lib/dav/data"), "traversal sanitized to /persist");
        System.out.println("PASS v6.7.4 LocalBridgeCatalog loopback-only WebDAV & FileBrowser templates");
    }

    private static void testDeviceProfileDecoupling() {
        DeviceProfile u39 = DeviceProfile.defaultU39();
        DeviceProfile arm8g = DeviceProfile.genericArm64(8192L);
        assertEq("CRITICAL", u39.classifyHostRam(300L), "u39 300MB critical");
        assertEq("HEALTHY", u39.classifyHostRam(1024L), "u39 1024MB healthy");
        assertEq("CRITICAL", arm8g.classifyHostRam(450L), "8GB profile 450MB critical");
        UnattendedWatchdog.PressureReport pr = UnattendedWatchdog.evaluateMemoryPressure(450L, 40, 30.0, arm8g);
        assertTrue(pr.level == UnattendedWatchdog.PressureLevel.CRITICAL, "watchdog respects DeviceProfile");
        System.out.println("PASS v6.7.5 DeviceProfile hardware decoupling & UnattendedWatchdog integration");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    private static void assertEq(String exp, String got, String msg) {
        if (!exp.equals(got)) throw new AssertionError("ASSERTION FAILED (" + msg + "): expected=[" + exp + "] got=[" + got + "]");
    }
}
