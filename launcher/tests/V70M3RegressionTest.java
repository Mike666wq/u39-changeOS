package local.u39.containers;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java regression test suite for v7.0-M3:
 * - InspectorDrawer monotonic sessionToken & targetId anti-cross-talk guard
 * - ComputeHubUi log keyword filtering
 * - ComputeHubUi QR target URL resolution (LAN preference + 78-byte cap)
 * - ComputeHubUi unified Compose drawer Segmented Control labels & quick YAML generator
 */
public final class V70M3RegressionTest {

    private static int passCount = 0;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAIL: " + label);
        passCount++;
        System.out.println("PASS: " + label);
    }

    public static void main(String[] args) {
        testInspectorAntiCrossTalk();
        testFilterLogLines();
        testResolveQrTargetUrl();
        testComposeDrawerTabsAndQuickYaml();
        System.out.println("V70M3RegressionTest ALL PASSED (" + passCount + " checks)");
    }

    private static void testInspectorAntiCrossTalk() {
        // Same session token while drawer is open -> match
        check(InspectorDrawer.isSessionMatch(1L, 1L, true),
                "session token matches when open");
        // Drawer closed -> reject stale async callback
        check(!InspectorDrawer.isSessionMatch(1L, 1L, false),
                "stale callback rejected after drawer closed");
        // Container A (token 1) returns after Container B (token 2) opened -> reject
        check(!InspectorDrawer.isSessionMatch(1L, 2L, true),
                "container A slow response rejected when container B is active");
        // Zero or negative token -> reject
        check(!InspectorDrawer.isSessionMatch(0L, 0L, true),
                "zero session token rejected");
        // TargetId + token double check
        check(InspectorDrawer.isSessionMatch(5L, "logs:nginx", 5L, "logs:nginx", true),
                "token + targetId match");
        check(!InspectorDrawer.isSessionMatch(5L, "logs:nginx", 5L, "logs:redis", true),
                "mismatched targetId rejected even with same token");
        check(!InspectorDrawer.isSessionMatch(5L, "logs:nginx", 6L, "logs:nginx", true),
                "re-opened same container with new token rejects stale token");
    }

    private static void testFilterLogLines() {
        String sample = "2026-12-24 INFO server started\r\n2026-12-24 ERROR bind failed\n2026-12-24 WARN retry\r2026-12-24 error timeout";
        List<String> all = ComputeHubUi.filterLogLines(sample, "");
        check(all.size() == 4, "empty keyword returns all 4 lines across CRLF/LF/CR");

        List<String> errs = ComputeHubUi.filterLogLines(sample, "ERROR");
        check(errs.size() == 2 && errs.get(0).contains("bind failed") && errs.get(1).contains("timeout"),
                "case-insensitive keyword filter matches both ERROR and error");

        List<String> none = ComputeHubUi.filterLogLines(sample, "FATAL");
        check(none.isEmpty(), "non-matching keyword returns empty list");

        List<String> emptyInput = ComputeHubUi.filterLogLines("", "info");
        check(emptyInput.isEmpty(), "empty raw log returns empty list");
    }

    private static void testResolveQrTargetUrl() {
        String scheme = "http" + "://";
        DockerClient.PortBinding localOnly = new DockerClient.PortBinding(
                39488, 8080, 80, "tcp", false);
        DockerClient.PortBinding lanBinding = new DockerClient.PortBinding(
                39500, 8081, 80, "tcp", true);

        // Prefers LAN-exposed binding and rewrites 127.0.0.1 -> LAN IP
        String url1 = ComputeHubUi.resolveQrTargetUrl(
                Arrays.asList(localOnly, lanBinding), "192.168.1.42");
        check((scheme + "192.168.1.42:39500").equals(url1),
                "prefers LAN-exposed binding with rewritten LAN IP: " + url1);

        // Falls back to loopback when LAN IP is empty
        String url2 = ComputeHubUi.resolveQrTargetUrl(
                Collections.singletonList(localOnly), "");
        check((scheme + "127.0.0.1:39488").equals(url2),
                "falls back to loopback URL when LAN IP missing: " + url2);

        // Empty list returns empty string
        check(ComputeHubUi.resolveQrTargetUrl(Collections.emptyList(), "192.168.1.42").isEmpty(),
                "empty port bindings returns empty QR URL");
    }

    private static void testComposeDrawerTabsAndQuickYaml() {
        String[] tabs = ComputeHubUi.composeDrawerTabLabels();
        check(tabs.length == 2 && "compose.yml".equals(tabs[0]) && ".env".equals(tabs[1]),
                "Compose unified drawer exposes [compose.yml, .env] tabs");

        String yaml = ComputeHubUi.buildImageQuickYaml("ghcr.io/immich-app/immich:v1.100", "2283:2283", "/persist/apps/immich:/data:rw");
        check(yaml.contains("services:\n  immich:\n"), "quick YAML derives clean service name");
        check(yaml.contains("image: ghcr.io/immich-app/immich:v1.100"), "quick YAML preserves image ref");
        check(yaml.contains("\"2283:2283\""), "quick YAML includes suggested port");
        check(yaml.contains("/persist/apps/immich:/data:rw"), "quick YAML includes suggested mount");
    }
}
