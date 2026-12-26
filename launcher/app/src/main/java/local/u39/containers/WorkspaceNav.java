package local.u39.containers;

/**
 * v7.0-M2 Pure-Java 5-Workspace Navigation Router.
 * Maps all legacy MainActivity NAV_* (0..9) indices and string targets losslessly
 * into 5 macOS Cloud-Ops workspaces while keeping ProductExperience.isNavVisible(0..9) intact.
 * v7.0-M2: DASHBOARD owns unified top Segmented Control [概览 | 深度遥测].
 */
final class WorkspaceNav {

    enum Group {
        CONSOLE("CONSOLE"),
        COMPUTE("COMPUTE"),
        SYSTEM("SYSTEM");

        final String header;
        Group(String header) { this.header = header; }
    }

    enum Workspace {
        DASHBOARD("控制台", "控制台", Group.CONSOLE,
                new String[]{"概览", "深度遥测"},
                new int[]{0, 7}),
        CLUSTER("服务器集群", "集群", Group.CONSOLE,
                new String[]{"服务器集群"},
                new int[]{10}),
        LAB("测试场", "测试场", Group.CONSOLE,
                new String[]{"测试场"},
                new int[]{11}),
        NOTES("知识笔记", "笔记", Group.CONSOLE,
                new String[]{"知识笔记"},
                new int[]{12}),
        COMPUTE("计算与容器", "计算", Group.COMPUTE,
                new String[]{"容器实例", "Compose 编排", "镜像与应用"},
                new int[]{1, 2, 3}),
        TERMINAL("终端", "终端", Group.COMPUTE,
                new String[]{"终端"},
                new int[]{6}),
        INFRA("存储与网络", "存储网络", Group.SYSTEM,
                new String[]{"网络拓扑", "存储与文件"},
                new int[]{5, 4}),
        SETTINGS("系统设置", "设置", Group.SYSTEM,
                new String[]{"偏好设置", "环境与实例"},
                new int[]{9, 8});

        final String label;
        final String shortLabel;
        final Group group;
        final String[] subTabLabels;
        final int[] legacyIndices;

        Workspace(String label, String shortLabel, Group group, String[] subTabLabels, int[] legacyIndices) {
            this.label = label;
            this.shortLabel = shortLabel;
            this.group = group;
            this.subTabLabels = subTabLabels;
            this.legacyIndices = legacyIndices;
        }

        boolean hasSubTabs() {
            return subTabLabels.length > 1;
        }

        int clampSubTab(int subTab) {
            if (subTab < 0) return 0;
            if (subTab >= legacyIndices.length) return legacyIndices.length - 1;
            return subTab;
        }

        int legacyIndexFor(int subTab) {
            return legacyIndices[clampSubTab(subTab)];
        }
    }

    static final class Route {
        final Workspace workspace;
        final int subTab;
        final boolean openMonitorDetail;

        Route(Workspace workspace, int subTab, boolean openMonitorDetail) {
            this.workspace = workspace;
            this.subTab = workspace.clampSubTab(subTab);
            this.openMonitorDetail = openMonitorDetail;
        }

        int legacyNavIndex() {
            return workspace.legacyIndexFor(subTab);
        }
    }

    /** Resolve legacy MainActivity NAV_* constant (0..9) into a v7.0 Workspace Route. */
    static Route resolveLegacyIndex(int navIdx) {
        switch (navIdx) {
            case 0: return new Route(Workspace.DASHBOARD, 0, false);
            case 1: return new Route(Workspace.COMPUTE, 0, false);
            case 2: return new Route(Workspace.COMPUTE, 1, false);
            case 3: return new Route(Workspace.COMPUTE, 2, false);
            case 4: return new Route(Workspace.INFRA, 1, false);
            case 5: return new Route(Workspace.INFRA, 0, false);
            case 6: return new Route(Workspace.TERMINAL, 0, false);
            case 7: return new Route(Workspace.DASHBOARD, 1, true);
            case 8: return new Route(Workspace.SETTINGS, 1, false);
            case 9: return new Route(Workspace.SETTINGS, 0, false);
            case 10: return new Route(Workspace.CLUSTER, 0, false);
            case 11: return new Route(Workspace.LAB, 0, false);
            case 12: return new Route(Workspace.NOTES, 0, false);
            default: return new Route(Workspace.DASHBOARD, 0, false);
        }
    }

    /** Resolve legacy string navigation target (from OverviewUi / Intent / Deep links). */
    static Route resolveLegacy(String tabName) {
        if (tabName == null) return new Route(Workspace.DASHBOARD, 0, false);
        String k = tabName.trim().toLowerCase();
        switch (k) {
            case "overview":
            case "dashboard":
                return new Route(Workspace.DASHBOARD, 0, false);
            case "monitor":
            case "telemetry":
                return new Route(Workspace.DASHBOARD, 1, true);
            case "containers":
            case "compute":
                return new Route(Workspace.COMPUTE, 0, false);
            case "compose":
                return new Route(Workspace.COMPUTE, 1, false);
            case "images":
            case "apps":
                return new Route(Workspace.COMPUTE, 2, false);
            case "remote":
            case "cluster":
            case "lan":
                return new Route(Workspace.CLUSTER, 0, false);
            case "lab":
            case "k8s":
            case "playground":
                return new Route(Workspace.LAB, 0, false);
            case "notes":
            case "openwebui":
            case "kb":
                return new Route(Workspace.NOTES, 0, false);
            case "network":
            case "infra":
                return new Route(Workspace.INFRA, 0, false);
            case "volumes":
            case "storage":
            case "files":
                return new Route(Workspace.INFRA, 1, false);
            case "terminal":
            case "tty":
                return new Route(Workspace.TERMINAL, 0, false);
            case "settings":
                return new Route(Workspace.SETTINGS, 0, false);
            case "env":
            case "instances":
            case "templates":
                return new Route(Workspace.SETTINGS, 1, false);
            default:
                return new Route(Workspace.DASHBOARD, 0, false);
        }
    }

    static int toLegacyIndex(Workspace ws, int subTab) {
        if (ws == null) return 0;
        return ws.legacyIndexFor(subTab);
    }

    /** Returns whether a specific sub-tab of a workspace should be visible under the active UiMode. */
    static boolean isSubTabVisible(Workspace ws, int subTab, ProductExperience.UiMode mode) {
        if (ws == null || subTab < 0 || subTab >= ws.legacyIndices.length) return false;
        if (ws == Workspace.DASHBOARD) return true; // Both 概览 and 深度遥测 always accessible
        return ProductExperience.isNavVisible(ws.legacyIndices[subTab], mode);
    }
}
