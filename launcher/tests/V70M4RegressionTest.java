package local.u39.containers;

import java.util.List;

/**
 * Pure-Java regression tests for v7.0.0 (M4):
 * - TerminalTabsUi 5-color env dot mapping & 260dp ops drawer / BottomSheet rules
 * - InfraHubUi Finder breadcrumb path decomposition, file byte formatting, volume archive path, 64 KiB edit guard
 */
public final class V70M4RegressionTest {
    private static int pass = 0;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        System.out.println("PASS: " + name);
        pass++;
    }

    public static void main(String[] args) {
        // 1. TerminalTabsUi 5-color env dots
        check("envDot HOST is green", TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.HOST) == TerminalTabsUi.ENV_DOT_UML);
        check("envDot EXEC is blue", TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.EXEC) == TerminalTabsUi.ENV_DOT_DOCKER);
        check("envDot PODMAN_EXEC is blue", TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.PODMAN_EXEC) == TerminalTabsUi.ENV_DOT_DOCKER);
        check("envDot DEBIAN_CHROOT is purple", TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.DEBIAN_CHROOT) == TerminalTabsUi.ENV_DOT_DEBIAN);
        check("envDot ANDROID_ROOT is amber", TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.ANDROID_ROOT) == TerminalTabsUi.ENV_DOT_ROOT);
        check("envDot SSH is gray", TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.SSH) == TerminalTabsUi.ENV_DOT_SSH);
        check("envDot ANDROID_SHELL is gray", TerminalTabsUi.envDotColor(TerminalSessionManager.Kind.ANDROID_SHELL) == TerminalTabsUi.ENV_DOT_SSH);
        check("envDot null defaults gray", TerminalTabsUi.envDotColor(null) == TerminalTabsUi.ENV_DOT_SSH);

        // 2. TerminalTabsUi 260dp Ops Drawer geometry & tabs
        check("ops drawer width is 260dp", TerminalTabsUi.OPS_DRAWER_WIDTH_DP == 260);
        check("portrait 600dp uses BottomSheet ops drawer", TerminalTabsUi.shouldUseBottomSheetOpsDrawer(600));
        check("landscape 960dp uses inline 260dp ops drawer", !TerminalTabsUi.shouldUseBottomSheetOpsDrawer(960));
        String[] tabs = TerminalTabsUi.opsDrawerTabs();
        check("ops drawer has 3 tabs", tabs.length == 3
                && "保存会话".equals(tabs[0]) && "快捷命令".equals(tabs[1]) && "搜索高亮".equals(tabs[2]));
        check("tab close button hidden for <=1 tab and shown for >=2 tabs",
                !TerminalTabsUi.shouldShowTabCloseButton(0)
                        && !TerminalTabsUi.shouldShowTabCloseButton(1)
                        && TerminalTabsUi.shouldShowTabCloseButton(2)
                        && TerminalTabsUi.shouldShowTabCloseButton(5));

        // 3. InfraHubUi Finder Breadcrumbs
        List<InfraHubUi.BreadcrumbSegment> b1 = InfraHubUi.buildBreadcrumbs("/persist/apps/memos");
        check("breadcrumb /persist/apps/memos has 3 segments", b1.size() == 3
                && "/persist".equals(b1.get(0).label) && "/persist".equals(b1.get(0).fullPath)
                && "apps".equals(b1.get(1).label) && "/persist/apps".equals(b1.get(1).fullPath)
                && "memos".equals(b1.get(2).label) && "/persist/apps/memos".equals(b1.get(2).fullPath));

        List<InfraHubUi.BreadcrumbSegment> b2 = InfraHubUi.buildBreadcrumbs("/persist");
        check("breadcrumb /persist has 1 segment", b2.size() == 1
                && "/persist".equals(b2.get(0).label) && "/persist".equals(b2.get(0).fullPath));

        List<InfraHubUi.BreadcrumbSegment> b3 = InfraHubUi.buildBreadcrumbs("/tmp/work/");
        check("breadcrumb /tmp/work/ trims trailing slash", b3.size() == 2
                && "/tmp".equals(b3.get(0).label) && "/tmp/work".equals(b3.get(1).fullPath));

        List<InfraHubUi.BreadcrumbSegment> b4 = InfraHubUi.buildBreadcrumbs("");
        check("breadcrumb empty defaults to /persist", b4.size() == 1 && "/persist".equals(b4.get(0).fullPath));

        // 4. InfraHubUi formatting, archive path & 64 KiB edit guard
        check("formatFileBytes B/KB/MB", "512 B".equals(InfraHubUi.formatFileBytes(512))
                && "2.0 KB".equals(InfraHubUi.formatFileBytes(2048))
                && "1.5 MB".equals(InfraHubUi.formatFileBytes(1572864)));
        check("buildVolumeArchivePath sanitizes name",
                "/persist/backups/vol-memos_data.tar.gz".equals(InfraHubUi.buildVolumeArchivePath("memos data")));
        check("isSafeInlineEditSize enforces 64 KiB cap",
                InfraHubUi.isSafeInlineEditSize(0)
                        && InfraHubUi.isSafeInlineEditSize(65536)
                        && !InfraHubUi.isSafeInlineEditSize(65537)
                        && !InfraHubUi.isSafeInlineEditSize(-1));

        System.out.println("ALL V70M4 REGRESSION TESTS PASSED (" + pass + " checks)");
    }
}
