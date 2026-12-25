package local.u39.containers;

/**
 * v7.0-M1 Regression Test Suite:
 * 1. WorkspaceNav full legacy index (0..9) & string target routing + round-trip mapping
 * 2. ProductExperience.UiMode sub-tab visibility compatibility
 * 3. ThemePalette macOS Dark/Light Design Tokens & luminance contrast sanity
 * 4. VectorIcon 20-icon catalog & InspectorDrawer responsive geometry math
 */
public final class V70M1RegressionTest {

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static double relLuminance(int argb) {
        double r = ((argb >> 16) & 0xff) / 255.0;
        double g = ((argb >> 8) & 0xff) / 255.0;
        double b = (argb & 0xff) / 255.0;
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    public static void main(String[] args) {
        // 1. WorkspaceNav: 5 workspaces & 3 groups
        check(WorkspaceNav.Workspace.values().length == 6, "Expected 6 workspaces");
        check(WorkspaceNav.Group.values().length == 3, "Expected 3 sidebar groups");

        // All legacy indices 0..9 must map cleanly and round-trip (except 7 -> 0 with monitorDetail)
        for (int i = 0; i <= 9; i++) {
            WorkspaceNav.Route r = WorkspaceNav.resolveLegacyIndex(i);
            check(r != null && r.workspace != null, "Null route for legacy index " + i);
            if (i == 7) {
                check(r.workspace == WorkspaceNav.Workspace.DASHBOARD && r.openMonitorDetail,
                        "Legacy NAV_MONITOR(7) must open DASHBOARD detail");
            } else {
                check(r.legacyNavIndex() == i, "Round-trip mismatch for legacy index " + i + " -> " + r.legacyNavIndex());
            }
        }
        System.out.println("PASS 7.0-M1 WorkspaceNav legacy index 0..9 round-trip");

        // 2. String route resolution
        check(WorkspaceNav.resolveLegacy("overview").workspace == WorkspaceNav.Workspace.DASHBOARD, "overview -> DASHBOARD");
        check(WorkspaceNav.resolveLegacy("monitor").openMonitorDetail, "monitor -> openMonitorDetail");
        check(WorkspaceNav.resolveLegacy("containers").legacyNavIndex() == 1, "containers -> 1");
        check(WorkspaceNav.resolveLegacy("compose").legacyNavIndex() == 2, "compose -> 2");
        check(WorkspaceNav.resolveLegacy("images").legacyNavIndex() == 3, "images -> 3");
        check(WorkspaceNav.resolveLegacy("volumes").legacyNavIndex() == 4, "volumes -> 4");
        check(WorkspaceNav.resolveLegacy("network").legacyNavIndex() == 5, "network -> 5");
        check(WorkspaceNav.resolveLegacy("terminal").legacyNavIndex() == 6, "terminal -> 6");
        check(WorkspaceNav.resolveLegacy("env").legacyNavIndex() == 8, "env -> 8");
        check(WorkspaceNav.resolveLegacy("settings").legacyNavIndex() == 9, "settings -> 9");
        check(WorkspaceNav.resolveLegacy("unknown_tab").workspace == WorkspaceNav.Workspace.DASHBOARD, "fallback -> DASHBOARD");
        System.out.println("PASS 7.0-M1 WorkspaceNav string target resolution");

        // 3. ProductExperience compatibility
        check(WorkspaceNav.isSubTabVisible(WorkspaceNav.Workspace.COMPUTE, 0, ProductExperience.UiMode.BASIC), "BASIC containers visible");
        check(!WorkspaceNav.isSubTabVisible(WorkspaceNav.Workspace.COMPUTE, 1, ProductExperience.UiMode.BASIC), "BASIC compose hidden");
        check(WorkspaceNav.isSubTabVisible(WorkspaceNav.Workspace.COMPUTE, 1, ProductExperience.UiMode.PRO), "PRO compose visible");
        check(WorkspaceNav.isSubTabVisible(WorkspaceNav.Workspace.SETTINGS, 0, ProductExperience.UiMode.BASIC), "BASIC settings visible");
        check(!WorkspaceNav.isSubTabVisible(WorkspaceNav.Workspace.SETTINGS, 1, ProductExperience.UiMode.BASIC), "BASIC env hidden");
        check(WorkspaceNav.isSubTabVisible(WorkspaceNav.Workspace.SETTINGS, 1, ProductExperience.UiMode.PRO), "PRO env visible");
        System.out.println("PASS 7.0-M1 ProductExperience UiMode sub-tab visibility");

        // 4. ThemePalette macOS Dark & Light Design Tokens
        ThemePalette dark = new ThemePalette(true);
        ThemePalette light = new ThemePalette(false);
        check(dark.BG == 0xff0d1117, "Dark BG token");
        check(dark.SIDEBAR_BG == 0xff11161e, "Dark SIDEBAR_BG token");
        check(dark.CARD == 0xff161b22, "Dark CARD token");
        check(dark.CARD_ELEVATED == 0xff1c2128, "Dark CARD_ELEVATED token");
        check(dark.ACCENT == 0xff0a84ff, "Dark ACCENT token");
        check(dark.SUCCESS == 0xff30d158, "Dark SUCCESS token");
        check(light.BG == 0xfff2f4f8, "Light BG token");
        check(light.SIDEBAR_BG == 0xffebf0f5, "Light SIDEBAR_BG token");
        check(light.CARD == 0xffffffff, "Light CARD token");
        check(light.ACCENT == 0xff007aff, "Light ACCENT token");
        check(light.SUCCESS == 0xff16a34a, "Light SUCCESS token");
        // Contrast sanity: dark FG much brighter than dark BG; light FG much darker than light BG
        check(relLuminance(dark.FG) - relLuminance(dark.BG) > 0.70, "Dark FG/BG contrast");
        check(relLuminance(light.BG) - relLuminance(light.FG) > 0.70, "Light FG/BG contrast");
        System.out.println("PASS 7.0-M1 ThemePalette macOS Dark/Light tokens & contrast");

        // 5. VectorIcon & InspectorDrawer pure math
        check(VectorIcon.iconCount() == 20, "Expected 20 wireframe icons, got " + VectorIcon.iconCount());
        check(InspectorDrawer.computeDrawerWidthPx(1920, 600) == 600, "Landscape 1920px drawer capped at 400dp");
        check(InspectorDrawer.computeDrawerWidthPx(1000, 600) == 450, "Narrow landscape drawer capped at 45%");
        check(InspectorDrawer.computeBottomSheetHeightPx(1920) == 1574, "Portrait 1920px BottomSheet 82%");
        System.out.println("PASS 7.0-M1 VectorIcon(20) & InspectorDrawer responsive geometry");

        System.out.println("V70M1RegressionTest: ALL 5 SUITES PASS");
    }
}
