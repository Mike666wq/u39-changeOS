package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * v11.8.0 Regression Tests — Adaptive Collapsible Sidebar (212dp <-> 56dp icon rail)
 * and Notes Auto-Immersive Single-Line Toolbar / Floating Restore Pill.
 *
 * Pure Java 8 — zero android.* or org.json.* imports.
 */
public final class V118AdaptiveChromeAndNotesTest {

    public static void main(String[] args) throws Exception {
        testShellChromePolicyAllModes();
        testScrollCollapseDeltaThresholds();
        testStaticWiringAndSecurityInvariants();
        System.out.println("ALL V118 ADAPTIVE CHROME & NOTES TESTS PASSED");
    }

    private static void testShellChromePolicyAllModes() {
        // 1. Tablet / landscape expanded sidebar (212dp)
        ShellChromePolicy.ChromeState tabExp = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        false, WorkspaceNav.Workspace.DASHBOARD, false, false, false, false));
        assertEq(ShellChromePolicy.SidebarMode.EXPANDED, tabExp.sidebarMode, "tablet expanded sidebarMode");
        assertTrue(tabExp.showSidebarDivider, "tablet expanded divider");
        assertTrue(!tabExp.showTopCompactBar && !tabExp.showBottomTabBar, "tablet expanded no compact bars");
        assertTrue(tabExp.showOpsStatusBar && tabExp.allowWorkspaceToolbar, "tablet expanded status & toolbar");
        assertTrue(!tabExp.showNotesTopBar && !tabExp.showNotesFloatingPill, "non-notes hides notes chrome");

        // 2. Tablet / landscape collapsed icon rail (56dp)
        ShellChromePolicy.ChromeState tabRail = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        false, WorkspaceNav.Workspace.COMPUTE, true, false, false, false));
        assertEq(ShellChromePolicy.SidebarMode.RAIL, tabRail.sidebarMode, "tablet collapsed rail");
        assertTrue(tabRail.showSidebarDivider, "rail keeps divider");
        assertTrue(!tabRail.showTopCompactBar && !tabRail.showBottomTabBar, "rail no compact bars");
        assertTrue(tabRail.showOpsStatusBar && tabRail.allowWorkspaceToolbar, "rail keeps status & toolbar");
        assertTrue(!tabRail.showNotesTopBar && !tabRail.showNotesFloatingPill, "rail non-notes hides notes chrome");

        // 3. Compact portrait layout
        ShellChromePolicy.ChromeState compact = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        true, WorkspaceNav.Workspace.CLUSTER, false, false, false, false));
        assertEq(ShellChromePolicy.SidebarMode.HIDDEN, compact.sidebarMode, "compact hides sidebar");
        assertTrue(!compact.showSidebarDivider, "compact hides divider");
        assertTrue(compact.showTopCompactBar && compact.showBottomTabBar, "compact shows top & bottom bars");
        assertTrue(compact.showOpsStatusBar && compact.allowWorkspaceToolbar, "compact keeps status & toolbar");
        assertTrue(!compact.showNotesTopBar && !compact.showNotesFloatingPill, "compact non-notes hides notes chrome");

        // 4. Lab wallboard precedence (overrides compact / sidebar / everything)
        ShellChromePolicy.ChromeState wb = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        false, WorkspaceNav.Workspace.LAB, false, true, true, false));
        assertEq(ShellChromePolicy.SidebarMode.HIDDEN, wb.sidebarMode, "wallboard hides sidebar");
        assertTrue(!wb.showSidebarDivider && !wb.showTopCompactBar && !wb.showBottomTabBar, "wallboard hides nav");
        assertTrue(!wb.showOpsStatusBar && !wb.allowWorkspaceToolbar, "wallboard hides status & toolbar");
        assertTrue(!wb.showNotesTopBar && !wb.showNotesFloatingPill, "wallboard hides notes chrome");

        // 5. Notes immersive + narrow single-line top bar visible
        ShellChromePolicy.ChromeState notesImmBar = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        false, WorkspaceNav.Workspace.NOTES, false, false, true, false));
        assertEq(ShellChromePolicy.SidebarMode.HIDDEN, notesImmBar.sidebarMode, "notes immersive hides sidebar");
        assertTrue(!notesImmBar.showSidebarDivider && !notesImmBar.showTopCompactBar && !notesImmBar.showBottomTabBar,
                "notes immersive hides shell nav");
        assertTrue(!notesImmBar.showOpsStatusBar && !notesImmBar.allowWorkspaceToolbar,
                "notes immersive hides ops bar & workspace toolbar");
        assertTrue(notesImmBar.showNotesTopBar, "notes immersive shows narrow top bar when not collapsed");
        assertTrue(!notesImmBar.showNotesFloatingPill, "notes immersive hides pill when top bar visible");

        // 6. Notes immersive + collapsed top bar (shows top-left floating restore pill)
        ShellChromePolicy.ChromeState notesImmPill = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        true, WorkspaceNav.Workspace.NOTES, false, false, true, true));
        assertEq(ShellChromePolicy.SidebarMode.HIDDEN, notesImmPill.sidebarMode, "notes immersive compact hides sidebar");
        assertTrue(!notesImmPill.showTopCompactBar && !notesImmPill.showBottomTabBar,
                "notes immersive compact hides compact bars");
        assertTrue(!notesImmPill.showNotesTopBar, "notes immersive collapsed hides top bar");
        assertTrue(notesImmPill.showNotesFloatingPill, "notes immersive collapsed shows floating pill");

        // 7. Notes non-immersive (user explicitly toggled sidebar back open)
        ShellChromePolicy.ChromeState notesRegular = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        false, WorkspaceNav.Workspace.NOTES, true, false, false, false));
        assertEq(ShellChromePolicy.SidebarMode.RAIL, notesRegular.sidebarMode, "notes non-immersive respects user rail");
        assertTrue(notesRegular.showSidebarDivider && notesRegular.showOpsStatusBar, "notes non-immersive restores chrome");
        assertTrue(notesRegular.showNotesTopBar && !notesRegular.showNotesFloatingPill, "notes non-immersive shows notes top bar");

        // 8. Leaving Notes back to another workspace restores regular layout even if notesTopBarCollapsed was true
        ShellChromePolicy.ChromeState leftNotes = ShellChromePolicy.resolve(
                new ShellChromePolicy.ChromeInput(
                        false, WorkspaceNav.Workspace.TERMINAL, false, false, false, true));
        assertEq(ShellChromePolicy.SidebarMode.EXPANDED, leftNotes.sidebarMode, "leaving notes restores expanded sidebar");
        assertTrue(leftNotes.showSidebarDivider && leftNotes.showOpsStatusBar && leftNotes.allowWorkspaceToolbar,
                "leaving notes restores shell bars");
        assertTrue(!leftNotes.showNotesTopBar && !leftNotes.showNotesFloatingPill,
                "leaving notes hides both notes bar and pill");
    }

    private static void testScrollCollapseDeltaThresholds() {
        // Scroll down past threshold -> +1 (collapse)
        assertEq(1, ShellChromePolicy.evaluateScrollCollapseDelta(36, 36, 28), "exact down threshold collapses");
        assertEq(1, ShellChromePolicy.evaluateScrollCollapseDelta(80, 36, 28), "above down threshold collapses");

        // Scroll up past threshold -> -1 (expand)
        assertEq(-1, ShellChromePolicy.evaluateScrollCollapseDelta(-28, 36, 28), "exact up threshold expands");
        assertEq(-1, ShellChromePolicy.evaluateScrollCollapseDelta(-60, 36, 28), "above up threshold expands");

        // Deadzone -> 0
        assertEq(0, ShellChromePolicy.evaluateScrollCollapseDelta(0, 36, 28), "zero delta deadzone");
        assertEq(0, ShellChromePolicy.evaluateScrollCollapseDelta(35, 36, 28), "just below down threshold deadzone");
        assertEq(0, ShellChromePolicy.evaluateScrollCollapseDelta(-27, 36, 28), "just below up threshold deadzone");

        // Non-positive thresholds clamped to 1
        assertEq(1, ShellChromePolicy.evaluateScrollCollapseDelta(1, 0, 0), "clamped down threshold=1");
        assertEq(-1, ShellChromePolicy.evaluateScrollCollapseDelta(-1, -5, -5), "clamped up threshold=1");
        assertEq(0, ShellChromePolicy.evaluateScrollCollapseDelta(0, 0, 0), "zero delta with clamped thresholds");
    }

    private static void testStaticWiringAndSecurityInvariants() throws Exception {
        File javaDir = locateJavaSourceDir();
        String policySrc = readFile(new File(javaDir, "ShellChromePolicy.java"));
        String mainSrc = readFile(new File(javaDir, "MainActivity.java"));
        String notesSrc = readFile(new File(javaDir, "NotesWebUi.java"));

        // Pure Java boundary on ShellChromePolicy
        assertTrue(!policySrc.contains("import android."), "ShellChromePolicy must not import android.*");
        assertTrue(!policySrc.contains("import org.json."), "ShellChromePolicy must not import org.json.*");

        // MainActivity wiring & security invariants
        assertTrue(mainSrc.contains("FLAG_SECURE"), "MainActivity preserves FLAG_SECURE");
        assertTrue(mainSrc.contains("PREF_SIDEBAR_COLLAPSED") && mainSrc.contains("shell_sidebar_collapsed"),
                "MainActivity persists sidebar collapsed pref");
        assertTrue(mainSrc.contains("PREF_NOTES_AUTO_IMMERSIVE") && mainSrc.contains("notes_auto_immersive"),
                "MainActivity reads notes auto-immersive pref");
        assertTrue(mainSrc.contains("ShellChromePolicy.resolve(") && mainSrc.contains("applySidebarMode("),
                "MainActivity delegates layout to ShellChromePolicy and applySidebarMode");
        assertTrue(mainSrc.contains("sidebarCollapseBtn") && mainSrc.contains("sidebarMiniDock")
                && mainSrc.contains("sidebarMiniEngineDot"),
                "MainActivity builds collapsible sidebar and mini power dock");
        assertTrue(mainSrc.contains("notesWebUi.handleBackPress()"),
                "MainActivity wires onBackPressed to notesWebUi.handleBackPress()");
        assertTrue(mainSrc.contains("notesWebUi.applyChromeState(") && mainSrc.contains("notesWebUi.onEnteredWorkspace()"),
                "MainActivity wires notesWebUi chrome state and workspace entry");

        // NotesWebUi wiring & zero JavascriptInterface invariant
        assertTrue(!notesSrc.contains("@JavascriptInterface") && !notesSrc.contains("addJavascriptInterface"),
                "NotesWebUi must never expose JavascriptInterface");
        assertTrue(notesSrc.contains("PREF_NOTES_AUTO_IMMERSIVE")
                && notesSrc.contains("PREF_NOTES_AUTO_HIDE_TOPBAR")
                && notesSrc.contains("PREF_NOTES_SCROLL_AUTO_HIDE"),
                "NotesWebUi defines all 3 immersive preference keys");
        assertTrue(notesSrc.contains("floatingPill")
                && (notesSrc.contains("Gravity.TOP | Gravity.CENTER_HORIZONTAL")
                || notesSrc.contains("Gravity.TOP | Gravity.START")),
                "NotesWebUi places floating restore pill at TOP avoiding Xiao A bubble");
        assertTrue(notesSrc.contains("setOnScrollChangeListener")
                && notesSrc.contains("ShellChromePolicy.evaluateScrollCollapseDelta"),
                "NotesWebUi uses native scroll listener with ShellChromePolicy");
        assertTrue(notesSrc.contains("applyChromeState(ShellChromePolicy.ChromeState")
                && notesSrc.contains("handleBackPress()")
                && notesSrc.contains("onEnteredWorkspace()"),
                "NotesWebUi exposes chrome state, back press, and workspace entry hooks");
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
