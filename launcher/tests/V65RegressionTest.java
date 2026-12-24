package local.u39.containers;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/**
 * v6.5 Regression Tests:
 * 1. Container resource hard limits (--memory / --cpus & Compose mem_limit / cpus).
 * 2. ComposeEnvStore isolated .env persistence, validation & sensitive-key masking.
 * 3. TemplateCatalog code-server ARM64 IDE template verification.
 */
public final class V65RegressionTest {
    public static void main(String[] args) throws Exception {
        testResourceHardLimits();
        testComposeEnvStore();
        testCodeServerTemplate();
        System.out.println("V65RegressionTest: ALL 3 SUITES PASS");
    }

    private static void testResourceHardLimits() {
        assertEq("256m", DockerClient.sanitizeMemoryLimit("256m"), "256m valid");
        assertEq("512m", DockerClient.sanitizeMemoryLimit("512"), "digits default to m");
        assertEq("1024m", DockerClient.sanitizeMemoryLimit("1g"), "1g -> 1024m");
        assertEq("", DockerClient.sanitizeMemoryLimit("8m"), "too small rejected");
        assertEq("", DockerClient.sanitizeMemoryLimit("256m; rm -rf /"), "injection rejected");

        assertEq("0.5", DockerClient.sanitizeCpuLimit("0.5"), "0.5 cpu valid");
        assertEq("2.0", DockerClient.sanitizeCpuLimit("2.0"), "2.0 cpu valid");
        assertEq("", DockerClient.sanitizeCpuLimit("0.01"), "too small cpu rejected");
        assertEq("", DockerClient.sanitizeCpuLimit("1.0 && id"), "cpu injection rejected");

        String cmd = DockerClient.buildRunCommand("nginx:alpine", "web1", "18080:80",
                "/persist/www:/usr/share/nginx/html", "TZ=Asia/Shanghai", "", "unless-stopped",
                "256m", "0.5");
        assertTrue(cmd.contains("--memory '256m'"), "docker run contains --memory");
        assertTrue(cmd.contains("--cpus '0.5'"), "docker run contains --cpus");

        String yaml = AppDeployWizard.generateComposeYaml("memos", "ghcr.io/usememos/memos:stable",
                18080, 5230, "/persist/apps/memos:/var/opt/memos", "TZ=Asia/Shanghai", "384m", "1.5");
        assertTrue(yaml.contains("mem_limit: 384m\n"), "compose contains mem_limit");
        assertTrue(yaml.contains("cpus: 1.5\n"), "compose contains cpus");

        System.out.println("PASS v6.5.1 Container --memory / --cpus & Compose mem_limit / cpus limits");
    }

    private static void testComposeEnvStore() throws Exception {
        File tmp = Files.createTempDirectory("u39_v65_env_").toFile();
        try {
            ComposeEnvStore store = new ComposeEnvStore(tmp);
            assertTrue(!store.exists("proj_a"), "initially absent");

            String content = "# HomeLab secrets\nTZ=Asia/Shanghai\nTUNNEL_TOKEN=eyJhbGciOiJIUzI1NiJ9\nTS_AUTHKEY=tskey-auth-123456\n";
            List<String> errs = ComposeEnvStore.validateEnvContent(content);
            assertTrue(errs.isEmpty(), "valid env has no errors");

            List<String> badErrs = ComposeEnvStore.validateEnvContent("INVALID_LINE_NO_EQUALS\n123BAD=val");
            assertTrue(badErrs.size() == 2, "invalid env lines caught");

            store.save("proj_a", content);
            assertTrue(store.exists("proj_a"), "exists after save");
            assertTrue(store.read("proj_a").contains("TUNNEL_TOKEN=eyJhbGciOiJIUzI1NiJ9"), "read matches saved");

            String masked = ComposeEnvStore.maskSensitiveEnv(content);
            assertTrue(masked.contains("TZ=Asia/Shanghai"), "non-sensitive preserved");
            assertTrue(!masked.contains("eyJhbGciOiJIUzI1NiJ9"), "TUNNEL_TOKEN masked");
            assertTrue(masked.contains("TUNNEL_TOKEN=eyJ***"), "TUNNEL_TOKEN prefix kept");
            assertTrue(!masked.contains("tskey-auth-123456"), "TS_AUTHKEY masked");

            assertTrue(store.delete("proj_a"), "delete ok");
            assertTrue(!store.exists("proj_a"), "absent after delete");
        } finally {
            deleteRecursive(tmp);
        }
        System.out.println("PASS v6.5.2 ComposeEnvStore isolated .env persistence, validation & masking");
    }

    private static void testCodeServerTemplate() {
        List<TemplateCatalog.TemplateEntry> list = TemplateCatalog.builtinTemplates();
        TemplateCatalog.TemplateEntry cs = null;
        for (TemplateCatalog.TemplateEntry e : list) {
            if ("code-server-ide".equals(e.id)) cs = e;
        }
        assertTrue(cs != null, "code-server-ide template exists");
        assertEq("linux/arm64", cs.arch, "arm64 arch");
        assertTrue(cs.yaml.contains("/persist/workspace:/config/workspace"), "mounts /persist/workspace");
        assertTrue(cs.yaml.contains("mem_limit: 512m"), "presets mem_limit");
        assertTrue(cs.yaml.contains("CODE_SERVER_PASSWORD"), "supports .env password");
        System.out.println("PASS v6.5.3 TemplateCatalog code-server ARM64 IDE template");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    private static void assertEq(String exp, String got, String msg) {
        if (!exp.equals(got)) throw new AssertionError("ASSERTION FAILED (" + msg + "): expected=[" + exp + "] got=[" + got + "]");
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteRecursive(c);
        f.delete();
    }
}
