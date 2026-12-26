package local.u39.containers;

/**
 * v11.8.0 Pure-Java Shell Chrome & Adaptive Sidebar / Notes Immersive Policy.
 * Zero android.* or org.json.* dependencies so all layout state transitions can be
 * deterministically verified on the JVM.
 */
final class ShellChromePolicy {

    enum SidebarMode {
        /** Full 212dp macOS-style sidebar with brand, group headers, labels, badges and power dock. */
        EXPANDED,
        /** Compact 56dp icon rail with centered icons and mini power dot. */
        RAIL,
        /** Completely hidden (0dp) in compact portrait, lab wallboard, or notes immersive mode. */
        HIDDEN
    }

    static final class ChromeInput {
        final boolean compact;
        final WorkspaceNav.Workspace workspace;
        final boolean userSidebarCollapsed;
        final boolean labWallboardActive;
        final boolean notesImmersive;
        final boolean notesTopBarCollapsed;

        ChromeInput(boolean compact,
                    WorkspaceNav.Workspace workspace,
                    boolean userSidebarCollapsed,
                    boolean labWallboardActive,
                    boolean notesImmersive,
                    boolean notesTopBarCollapsed) {
            this.compact = compact;
            this.workspace = workspace;
            this.userSidebarCollapsed = userSidebarCollapsed;
            this.labWallboardActive = labWallboardActive;
            this.notesImmersive = notesImmersive;
            this.notesTopBarCollapsed = notesTopBarCollapsed;
        }
    }

    static final class ChromeState {
        final SidebarMode sidebarMode;
        final boolean showSidebarDivider;
        final boolean showTopCompactBar;
        final boolean showBottomTabBar;
        final boolean showOpsStatusBar;
        final boolean allowWorkspaceToolbar;
        final boolean showNotesTopBar;
        final boolean showNotesFloatingPill;

        ChromeState(SidebarMode sidebarMode,
                    boolean showSidebarDivider,
                    boolean showTopCompactBar,
                    boolean showBottomTabBar,
                    boolean showOpsStatusBar,
                    boolean allowWorkspaceToolbar,
                    boolean showNotesTopBar,
                    boolean showNotesFloatingPill) {
            this.sidebarMode = sidebarMode;
            this.showSidebarDivider = showSidebarDivider;
            this.showTopCompactBar = showTopCompactBar;
            this.showBottomTabBar = showBottomTabBar;
            this.showOpsStatusBar = showOpsStatusBar;
            this.allowWorkspaceToolbar = allowWorkspaceToolbar;
            this.showNotesTopBar = showNotesTopBar;
            this.showNotesFloatingPill = showNotesFloatingPill;
        }
    }

    private ShellChromePolicy() { }

    static ChromeState resolve(ChromeInput in) {
        if (in == null) {
            return new ChromeState(SidebarMode.EXPANDED, true, false, false, true, true, false, false);
        }

        // 1. Lab Wallboard takes highest precedence
        if (in.labWallboardActive && in.workspace == WorkspaceNav.Workspace.LAB) {
            return new ChromeState(
                    SidebarMode.HIDDEN,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false);
        }

        // 2. Notes Immersive full-width mode
        if (in.workspace == WorkspaceNav.Workspace.NOTES && in.notesImmersive) {
            return new ChromeState(
                    SidebarMode.HIDDEN,
                    false,
                    false,
                    false,
                    false,
                    false,
                    !in.notesTopBarCollapsed,
                    in.notesTopBarCollapsed);
        }

        // 3. Regular layout (non-immersive)
        boolean isNotes = (in.workspace == WorkspaceNav.Workspace.NOTES);
        boolean showNotesTop = isNotes && !in.notesTopBarCollapsed;
        boolean showNotesPill = isNotes && in.notesTopBarCollapsed;

        if (in.compact) {
            return new ChromeState(
                    SidebarMode.HIDDEN,
                    false,
                    true,
                    true,
                    true,
                    true,
                    showNotesTop,
                    showNotesPill);
        }

        SidebarMode mode = in.userSidebarCollapsed ? SidebarMode.RAIL : SidebarMode.EXPANDED;
        return new ChromeState(
                mode,
                true,
                false,
                false,
                true,
                true,
                showNotesTop,
                showNotesPill);
    }

    /**
     * Evaluates a vertical scroll delta (scrollY - oldScrollY) for auto-collapsing/expanding
     * the Notes top toolbar.
     *
     * @return +1 to collapse, -1 to expand, 0 for deadzone / no change.
     */
    static int evaluateScrollCollapseDelta(int dyPx, int downThresholdPx, int upThresholdPx) {
        int down = Math.max(1, downThresholdPx);
        int up = Math.max(1, upThresholdPx);
        if (dyPx >= down) return 1;
        if (dyPx <= -up) return -1;
        return 0;
    }
}
