package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * v11.8.1 Regression Tests — 8-item Polish & Audit Upgrade:
 * 1) NotesWebUi top-center restore pill, non-reloading settings save, file chooser + CookieManager.flush, lazy WebView
 * 2) LabHubUi silent-refresh UI rebuild guard matrix, TextWatcher draft sync, doomed env credential/cache cleanup
 * 3) TerminalTabsUi daemon cleanup thread (u39-tty-cleanup), ThermalPowerBench SELinux denial cache
 * 4) Hygiene: .gitignore (.gemini-task/), README.md (v11.8.1), build-local.sh (120 / 11.8.1), ci.yml
 *
 * Pure Java 8 — zero android.* or org.json.* imports.
 */
public final class V1181PolishAndAuditRegressionTest {

    public static void main(String[] args) throws Exception {
        testLabSilentUiRebuildMatrix();
        testNotesWebUiPolishAndSecurity();
        testLabHubUiPolish();
        testLifecycleAndSelinuxCaching();
        testDocsVersionAndCiHygiene();
        System.out.println("ALL V1181 POLISH & AUDIT REGRESSION TESTS PASSED");
    }

    private static void testLabSilentUiRebuildMatrix() {
        for (int tab = 0; tab <= 3; tab++) {
            for (int wb = 0; wb <= 1; wb++) {
                boolean wallboard = (wb == 1);
                for (int fe = 0; fe <= 1; fe++) {
                    boolean focusedEdit = (fe == 1);
                    boolean expected;
                    if (wallboard) {
                        expected = false;
                    } else if (focusedEdit || tab == 2 || tab == 3) {
                        expected = true;
                    } else {
                        expected = false;
                    }
                    boolean actual = LabHubUi.shouldSkipSilentUiRebuild(tab, wallboard, focusedEdit);
                    assertEq(expected, actual,
                            "shouldSkipSilentUiRebuild(tab=" + tab + ", wb=" + wallboard + ", focus=" + focusedEdit + ")");
                }
            }
        }
    }

    private static void testNotesWebUiPolishAndSecurity() throws Exception {
        File javaDir = locateJavaSourceDir();
        String notesSrc = readFile(new File(javaDir, "NotesWebUi.java"));
        String mainSrc = readFile(new File(javaDir, "MainActivity.java"));

        // Fix 1: top-center floating restore pill
        assertTrue(notesSrc.contains("Gravity.TOP | Gravity.CENTER_HORIZONTAL"),
                "NotesWebUi floatingPill must use Gravity.TOP | Gravity.CENTER_HORIZONTAL");

        // Fix 2: non-reloading settings save when effective base URL is unchanged
        assertTrue(notesSrc.contains("oldBase.equals(newBase)"),
                "NotesWebUi settings save must compare oldBase.equals(newBase)");

        // Fix 3: file chooser & CookieManager.flush
        assertTrue(notesSrc.contains("onShowFileChooser"), "NotesWebUi must implement onShowFileChooser");
        assertTrue(notesSrc.contains("onFileChooserResult"), "NotesWebUi must expose onFileChooserResult");
        assertTrue(notesSrc.contains("cancelPendingFileChooser"), "NotesWebUi must cancel pending file chooser safely");
        assertTrue(notesSrc.contains("CookieManager.getInstance().flush()"),
                "NotesWebUi must flush cookies via CookieManager.getInstance().flush()");
        assertTrue(mainSrc.contains("REQ_NOTES_FILE_CHOOSER"),
                "MainActivity must define REQ_NOTES_FILE_CHOOSER");
        assertTrue(mainSrc.contains("onLaunchNotesFileChooser"),
                "MainActivity must implement onLaunchNotesFileChooser");

        // Fix 4: lazy WebView & zero JavascriptInterface
        assertTrue(notesSrc.contains("ensureWebView()"), "NotesWebUi must lazily initialize WebView via ensureWebView()");
        assertTrue(!notesSrc.contains("JavascriptInterface"),
                "NotesWebUi must never contain JavascriptInterface");
    }

    private static void testLabHubUiPolish() throws Exception {
        File javaDir = locateJavaSourceDir();
        String labSrc = readFile(new File(javaDir, "LabHubUi.java"));

        // Fix 5: silent refresh guard & TextWatcher draft sync
        assertTrue(labSrc.contains("shouldSkipSilentUiRebuild("),
                "LabHubUi must call shouldSkipSilentUiRebuild");
        assertTrue(labSrc.contains("TextWatcher"),
                "LabHubUi must attach TextWatcher to batch command input");
        assertTrue(labSrc.contains("batchCommandDraft"),
                "LabHubUi must sync batchCommandDraft");

        // Fix 6: doomed env cleanup of passwords & runtime caches
        assertTrue(labSrc.contains("doomed"), "LabHubUi must collect doomed hosts before deleting env");
        assertTrue(labSrc.contains("clearPassword("), "LabHubUi must clear doomed host passwords");
        assertTrue(labSrc.contains("hostRuntimes.remove("), "LabHubUi must evict hostRuntimes");
        assertTrue(labSrc.contains("kubectlCache.remove("), "LabHubUi must evict kubectlCache");
        assertTrue(labSrc.contains("hypervisorCache.remove("), "LabHubUi must evict hypervisorCache");
        assertTrue(labSrc.contains("k8sSnapshots.remove("), "LabHubUi must evict k8sSnapshots");
    }

    private static void testLifecycleAndSelinuxCaching() throws Exception {
        File javaDir = locateJavaSourceDir();
        String termSrc = readFile(new File(javaDir, "TerminalTabsUi.java"));
        String benchSrc = readFile(new File(javaDir, "ThermalPowerBench.java"));
        String overviewSrc = readFile(new File(javaDir, "OverviewUi.java"));
        String monitorSrc = readFile(new File(javaDir, "MonitorUi.java"));

        // Fix 7a: daemon cleanup thread
        assertTrue(termSrc.contains("u39-tty-cleanup"),
                "TerminalTabsUi.closeAllSessions must use u39-tty-cleanup daemon thread");
        assertTrue(termSrc.contains("setDaemon(true)"),
                "TerminalTabsUi cleanup thread must be daemon");

        // Fix 7b: SELinux denial caching in ThermalPowerBench and reuse in OverviewUi & MonitorUi
        assertTrue(benchSrc.contains("procLoadavgBlocked") && benchSrc.contains("sysThermalBlocked"),
                "ThermalPowerBench must cache SELinux denial flags procLoadavgBlocked & sysThermalBlocked");
        assertTrue(benchSrc.contains("readProcLoadavg()") && benchSrc.contains("listThermalZones()"),
                "ThermalPowerBench must expose readProcLoadavg() and listThermalZones()");
        assertTrue(overviewSrc.contains("ThermalPowerBench.readProcLoadavg()")
                        && overviewSrc.contains("ThermalPowerBench.listThermalZones()"),
                "OverviewUi must reuse ThermalPowerBench SELinux cache helpers");
        assertTrue(monitorSrc.contains("ThermalPowerBench.readProcLoadavg()")
                        && monitorSrc.contains("ThermalPowerBench.listThermalZones()"),
                "MonitorUi must reuse ThermalPowerBench SELinux cache helpers");
    }

    private static void testDocsVersionAndCiHygiene() throws Exception {
        File repoRoot = locateRepoRoot();
        String gitignore = readFile(new File(repoRoot, ".gitignore"));
        String readme = readFile(new File(repoRoot, "README.md"));
        String arch = readFile(new File(repoRoot, "docs/ARCHITECTURE.md"));
        String buildSh = readFile(new File(repoRoot, "launcher/build-local.sh"));
        String ciYml = readFile(new File(repoRoot, ".github/workflows/ci.yml"));

        assertTrue(gitignore.contains(".gemini-task/"), ".gitignore must ignore .gemini-task/");
        assertTrue(readme.contains("测试场") && readme.contains("知识笔记")
                        && readme.contains("MCP") && readme.contains("侧边栏"),
                "README.md must cover 测试场, 知识笔记, MCP, 侧边栏");
        assertTrue(arch.contains("v11.8.1"), "docs/ARCHITECTURE.md must mention v11.8.1");
        java.util.regex.Matcher vcMatcher = java.util.regex.Pattern.compile("--version-code\\s+(\\d+)").matcher(buildSh);
        assertTrue(vcMatcher.find() && Integer.parseInt(vcMatcher.group(1)) >= 120,
                "launcher/build-local.sh must be versionCode >= 120");
        assertTrue(buildSh.contains("--version-name "),
                "launcher/build-local.sh must specify --version-name");
        assertTrue(ciYml.contains("V1181PolishAndAuditRegressionTest"),
                "ci.yml must run V1181PolishAndAuditRegressionTest");
    }

    private static File locateJavaSourceDir() {
        File[] candidates = new File[] {
                new File("app/src/main/java/local/u39/containers"),
                new File("launcher/app/src/main/java/local/u39/containers")
        };
        for (File c : candidates) {
            if (c.isDirectory() && new File(c, "MainActivity.java").isFile()) return c;
        }
        throw new AssertionError("Cannot locate Java source dir from cwd=" + new File(".").getAbsolutePath());
    }

    private static File locateRepoRoot() {
        File[] candidates = new File[] {
                new File(".."),
                new File(".")
        };
        for (File c : candidates) {
            if (new File(c, ".gitignore").isFile() && new File(c, "README.md").isFile()
                    && new File(c, "launcher/build-local.sh").isFile()) {
                return c;
            }
        }
        throw new AssertionError("Cannot locate repo root from cwd=" + new File(".").getAbsolutePath());
    }

    private static String readFile(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERT FAILED: " + msg);
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("ASSERT EQ FAILED (" + msg + "): expected=<" + expected + "> actual=<" + actual + ">");
        }
    }
}
