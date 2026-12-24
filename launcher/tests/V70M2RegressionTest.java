package local.u39.containers;

import java.util.*;

/**
 * v7.0-M2 Regression Test Suite:
 * 1. WorkspaceNav.DASHBOARD unified 2-tab Segmented Control ("概览" / "深度遥测") + legacy NAV_MONITOR(7) routing
 * 2. SettingsHubUi 5 macOS System Settings categories & icon bindings
 * 3. OverviewUi responsive KPI & Active Cloud Services grid geometry (landscape vs portrait)
 * 4. OverviewUi deterministic active-services fingerprint diffing (prevents redundant list redraws)
 * 5. OverviewUi conditional health alert banner visibility (hidden when healthy / INFO only)
 */
public final class V70M2RegressionTest {

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // 1. WorkspaceNav.DASHBOARD unified Segmented Control
        WorkspaceNav.Workspace dash = WorkspaceNav.Workspace.DASHBOARD;
        check(dash.subTabLabels.length == 2, "DASHBOARD must have 2 sub-tabs, got " + dash.subTabLabels.length);
        check("概览".equals(dash.subTabLabels[0]), "DASHBOARD subTab[0] must be 概览");
        check("深度遥测".equals(dash.subTabLabels[1]), "DASHBOARD subTab[1] must be 深度遥测");
        check(dash.legacyIndices[0] == 0 && dash.legacyIndices[1] == 7, "DASHBOARD legacyIndices must be [0, 7]");

        WorkspaceNav.Route rMon = WorkspaceNav.resolveLegacyIndex(7);
        check(rMon.workspace == dash && rMon.subTab == 1 && rMon.openMonitorDetail && rMon.legacyNavIndex() == 7,
                "Legacy index 7 must map to (DASHBOARD, 1, openMonitorDetail=true)");
        WorkspaceNav.Route rTel = WorkspaceNav.resolveLegacy("telemetry");
        check(rTel.workspace == dash && rTel.subTab == 1 && rTel.openMonitorDetail,
                "String 'telemetry' must map to (DASHBOARD, 1)");
        WorkspaceNav.Route rMonStr = WorkspaceNav.resolveLegacy("monitor");
        check(rMonStr.workspace == dash && rMonStr.subTab == 1 && rMonStr.openMonitorDetail,
                "String 'monitor' must map to (DASHBOARD, 1)");
        // Both DASHBOARD sub-tabs visible in BASIC and PRO modes
        for (ProductExperience.UiMode m : ProductExperience.UiMode.values()) {
            check(WorkspaceNav.isSubTabVisible(dash, 0, m), "DASHBOARD[0] visible in " + m);
            check(WorkspaceNav.isSubTabVisible(dash, 1, m), "DASHBOARD[1] visible in " + m);
        }
        System.out.println("PASS 7.0-M2 WorkspaceNav DASHBOARD unified Segmented Control & routing");

        // 2. SettingsHubUi 5 macOS System Settings categories
        SettingsHubUi.Category[] cats = SettingsHubUi.Category.values();
        check(cats.length == 5, "SettingsHubUi must have 5 categories, got " + cats.length);
        Set<String> labels = new HashSet<>();
        for (SettingsHubUi.Category c : cats) {
            check(c.label != null && !c.label.isEmpty(), "Empty category label: " + c);
            check(c.icon != null, "Null category icon: " + c);
            labels.add(c.label);
        }
        check(labels.size() == 5, "Duplicate SettingsHubUi category labels");
        check(labels.contains("计算与实例") && labels.contains("宿主与权限")
                && labels.contains("存储与备份") && labels.contains("无人值守与告警")
                && labels.contains("外观与诊断"), "Missing expected SettingsHubUi category label");
        System.out.println("PASS 7.0-M2 SettingsHubUi 5-category macOS dual-pane model");

        // 3. OverviewUi responsive grid columns
        check(OverviewUi.kpiGridColumns(false) == 4, "Landscape KPI grid must be 4 columns");
        check(OverviewUi.kpiGridColumns(true) == 2, "Portrait KPI grid must be 2x2 (2 columns)");
        check(OverviewUi.serviceGridColumns(true, 1) == 1, "Portrait services grid must be 1 column");
        check(OverviewUi.serviceGridColumns(true, 8) == 1, "Portrait services grid stays 1 column");
        check(OverviewUi.serviceGridColumns(false, 2) == 2, "Landscape services grid <=5 items -> 2 cols");
        check(OverviewUi.serviceGridColumns(false, 5) == 2, "Landscape services grid 5 items -> 2 cols");
        check(OverviewUi.serviceGridColumns(false, 6) == 3, "Landscape services grid >=6 items -> 3 cols");
        System.out.println("PASS 7.0-M2 OverviewUi responsive KPI & active services grid columns");

        // 4. OverviewUi deterministic active-services fingerprint diffing
        DockerClient.ContainerInfo c1 = new DockerClient.ContainerInfo("a1", "nginx", "nginx:alpine", "Up 2h", "running", "0.0.0.0:80->80/tcp");
        DockerClient.ContainerInfo c2 = new DockerClient.ContainerInfo("b2", "redis", "redis:7", "Exited (0)", "exited", "");
        InstalledAppStore.AppRecord a1 = new InstalledAppStore.AppRecord(
                "nginx", "Nginx", "builtin", "nginx:alpine", "sha256:1", "SINGLE", "", 39488, 80, 80, "/data", 1, false, 1L, 1L);
        String fp1 = OverviewUi.computeServicesFingerprint(Arrays.asList(c1, c2), Collections.singletonList(a1), false);
        String fp2 = OverviewUi.computeServicesFingerprint(Arrays.asList(c1, c2), Collections.singletonList(a1), false);
        check(fp1.equals(fp2), "Fingerprint must be deterministic for identical inputs");
        String fpCompact = OverviewUi.computeServicesFingerprint(Arrays.asList(c1, c2), Collections.singletonList(a1), true);
        check(!fp1.equals(fpCompact), "Fingerprint must change across compact/landscape orientation");
        DockerClient.ContainerInfo c2Run = new DockerClient.ContainerInfo("b2", "redis", "redis:7", "Up 1m", "running", "6379/tcp");
        String fpChanged = OverviewUi.computeServicesFingerprint(Arrays.asList(c1, c2Run), Collections.singletonList(a1), false);
        check(!fp1.equals(fpChanged), "Fingerprint must change when a stopped container starts running");
        System.out.println("PASS 7.0-M2 OverviewUi active-services fingerprint diffing");

        // 5. OverviewUi conditional health alert banner visibility
        check(!OverviewUi.hasActionableAlerts(null), "Null advisories -> no alert banner");
        check(!OverviewUi.hasActionableAlerts(Collections.<OverviewModel.Advisory>emptyList()), "Empty advisories -> no alert banner");
        OverviewModel.Advisory infoOnly = new OverviewModel.Advisory(OverviewModel.Severity.OK, "状态良好", "一切正常", "", "");
        check(!OverviewUi.hasActionableAlerts(Collections.singletonList(infoOnly)), "OK-only advisories -> hide alert banner");
        OverviewModel.Advisory warnAdv = new OverviewModel.Advisory(OverviewModel.Severity.WARN, "温度偏高", "44°C", "查看", "monitor");
        check(OverviewUi.hasActionableAlerts(Arrays.asList(infoOnly, warnAdv)), "WARN advisory -> show alert banner");
        OverviewModel.Advisory errAdv = new OverviewModel.Advisory(OverviewModel.Severity.ERROR, "内存告急", "可用 < 128MB", "设置", "settings");
        check(OverviewUi.hasActionableAlerts(Collections.singletonList(errAdv)), "ERROR advisory -> show alert banner");
        System.out.println("PASS 7.0-M2 OverviewUi conditional health alert banner logic");

        System.out.println("V70M2RegressionTest: ALL 5 SUITES PASS");
    }
}
