package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * v6.6 Regression Tests:
 * 1. BackupUiController extracted default archive naming & scope formatting.
 * 2. GitHub Actions CI workflow coverage check (.github/workflows/ci.yml).
 */
public final class V66RegressionTest {
    public static void main(String[] args) throws Exception {
        testBackupUiControllerNaming();
        testCiWorkflowCoverage();
        System.out.println("V66RegressionTest: ALL 2 SUITES PASS");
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

    private static void testCiWorkflowCoverage() throws Exception {
        File ci = new File("../.github/workflows/ci.yml");
        if (!ci.isFile()) ci = new File(".github/workflows/ci.yml");
        assertTrue(ci.isFile(), "ci.yml exists");
        String yml = new String(Files.readAllBytes(ci.toPath()), StandardCharsets.UTF_8);
        String[] required = {
                "LauncherTest", "V602RegressionTest", "V61RegressionTest", "V62RegressionTest",
                "V63RegressionTest", "V631RegressionTest", "V64RegressionTest", "V65RegressionTest",
                "V66RegressionTest", "apksigner.jar", "U39-Containers-empty.apk"
        };
        for (String req : required) {
            assertTrue(yml.contains(req), "ci.yml contains " + req);
        }
        System.out.println("PASS v6.6.2 GitHub Actions CI workflow covers all 9 test suites & empty APK verification");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    private static void assertEq(String exp, String got, String msg) {
        if (!exp.equals(got)) throw new AssertionError("ASSERTION FAILED (" + msg + "): expected=[" + exp + "] got=[" + got + "]");
    }
}
