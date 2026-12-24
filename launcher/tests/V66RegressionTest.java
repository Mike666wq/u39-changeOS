package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * v6.6 Regression Tests:
 * 1. BackupUiController extracted default archive naming & .env sensitive export warning.
 * 2. GitHub Actions CI workflow coverage & dynamic version sync check (.github/workflows/ci.yml).
 */
public final class V66RegressionTest {
    public static void main(String[] args) throws Exception {
        testBackupUiControllerNaming();
        testEnvSensitiveExportPrompt();
        testCiWorkflowCoverage();
        System.out.println("V66RegressionTest: ALL 3 SUITES PASS");
    }

    private static void testBackupUiControllerNaming() {
        assertEq("u39-default-instance.zip",
                BackupUiController.defaultArchiveFileName("default", BackupManager.BackupScope.INSTANCE, false),
                "plain instance zip");
        assertEq("u39-inst_a1b2c3d4-projects_only.u39enc",
                BackupUiController.defaultArchiveFileName("inst_a1b2c3d4", BackupManager.BackupScope.PROJECTS_ONLY, true),
                "encrypted projects_only");
        assertEq("u39-default-global.u39enc",
                BackupUiController.defaultArchiveFileName(null, BackupManager.BackupScope.GLOBAL, true),
                "null instanceId falls back to default");
        System.out.println("PASS v6.6.1 BackupUiController extracted archive naming & encryption extension");
    }

    private static void testEnvSensitiveExportPrompt() throws Exception {
        File tmp = Files.createTempDirectory("u39_v66_env_").toFile();
        try {
            ComposeEnvStore defaultStore = new ComposeEnvStore(tmp);
            assertTrue(!defaultStore.hasAnyEnvFile(), "no env initially");
            assertTrue(!ComposeEnvStore.hasAnyEnvFileInHome(tmp), "no env in home initially");

            File instDir = new File(tmp, "instances/inst_11223344");
            ComposeEnvStore instStore = new ComposeEnvStore(instDir);
            instStore.save("homelab", "TUNNEL_TOKEN=secret_val\n");
            assertTrue(instStore.hasAnyEnvFile(), "instance env detected");
            assertTrue(!defaultStore.hasAnyEnvFile(), "default instance unaffected");
            assertTrue(ComposeEnvStore.hasAnyEnvFileInHome(tmp), "global home detects nested instance env");

            String plainMsg = BackupUiController.buildExportEncryptionPromptMessage(false);
            String warnMsg = BackupUiController.buildExportEncryptionPromptMessage(true);
            assertTrue(!plainMsg.contains(".env"), "plain prompt has no env warning");
            assertTrue(warnMsg.contains("包含 .env 敏感配置，建议设置口令导出 .u39enc 加密包"), "warn prompt contains exact hint");
        } finally {
            deleteRecursive(tmp);
        }
        System.out.println("PASS v6.6.2 ComposeEnvStore .env detection & plain-zip export warning prompt");
    }

    private static void testCiWorkflowCoverage() throws Exception {
        File ci = new File("../.github/workflows/ci.yml");
        if (!ci.isFile()) ci = new File(".github/workflows/ci.yml");
        assertTrue(ci.isFile(), "ci.yml exists");
        String yml = new String(Files.readAllBytes(ci.toPath()), StandardCharsets.UTF_8);
        String[] required = {
                "LauncherTest", "V602RegressionTest", "V61RegressionTest", "V62RegressionTest",
                "V63RegressionTest", "V631RegressionTest", "V64RegressionTest", "V65RegressionTest",
                "V66RegressionTest", "apksigner.jar", "U39-Containers-empty.apk",
                "build-local.sh", "VERSION_CODE", "VERSION_NAME"
        };
        for (String req : required) {
            assertTrue(yml.contains(req), "ci.yml contains " + req);
        }
        assertTrue(!yml.contains("--version-code 68"), "ci.yml must not hardcode version-code 68");
        assertTrue(!yml.contains("--version-name 6.6"), "ci.yml must not hardcode version-name 6.6");
        System.out.println("PASS v6.6.3 GitHub Actions CI workflow covers all 9 test suites & dynamic version sync");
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
