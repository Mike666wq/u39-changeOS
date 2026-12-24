package local.u39.containers;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/**
 * v6.2 regression tests:
 * 1. QrCodeEncoder ISO/IEC 18004 matrix structure (Versions 1..4, finder/timing/dark module, bounds).
 * 2. PortForwardStore.setLanExposed toggle persistence & default-off security invariant.
 * 3. AppDeployWizard.rewritePrimaryComposePort multi-service Compose port sync.
 * 4. NetworkDiagnostics.buildLanUrl + InstalledAppStore digest update & revision rollback round-trip.
 */
public final class V62RegressionTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        testQrCodeEncoder();
        testPortLanToggle();
        testMultiServiceComposePortRewrite();
        testLanUrlAndAppRevisionRollback();
        System.out.println("V62RegressionTest: ALL 4 SUITES PASS");
    }

    private static void testQrCodeEncoder() {
        // Version 1 (<=17 bytes): 21x21
        boolean[][] m1 = QrCodeEncoder.encode("http" + "://10.0.0.1:80/");
        check(m1.length == 25 || m1.length == 21, "v1/v2 size expected, got " + m1.length);
        assertQrInvariants(m1);

        // Version 2 (28 bytes): 25x25
        String lanUrl = NetworkDiagnostics.buildLanUrl("192.168.31.31", 39488, "/");
        boolean[][] m2 = QrCodeEncoder.encode(lanUrl);
        check(m2.length == 25, "28-byte URL should be QR v2 (25x25), got " + m2.length);
        assertQrInvariants(m2);

        // Determinism
        boolean[][] m2b = QrCodeEncoder.encode(lanUrl);
        for (int r = 0; r < m2.length; r++) {
            for (int c = 0; c < m2.length; c++) {
                check(m2[r][c] == m2b[r][c], "QR encoding must be deterministic");
            }
        }

        // Version 4 (70 bytes): 33x33
        StringBuilder long70 = new StringBuilder();
        for (int i = 0; i < 70; i++) long70.append('a');
        boolean[][] m4 = QrCodeEncoder.encode(long70.toString());
        check(m4.length == 33, "70-byte payload should be QR v4 (33x33), got " + m4.length);
        assertQrInvariants(m4);

        // Oversize (>78 bytes) rejected cleanly
        boolean threw = false;
        try {
            QrCodeEncoder.encode(long70.toString() + "1234567890");
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "payload > 78 bytes must throw IllegalArgumentException");
        System.out.println("PASS [v6.2-1]: QrCodeEncoder ISO/IEC 18004 structure & bounds");
    }

    private static void assertQrInvariants(boolean[][] m) {
        int n = m.length;
        check(n == 21 || n == 25 || n == 29 || n == 33, "valid QR size");
        for (boolean[] row : m) check(row.length == n, "square matrix");
        // Top-left, top-right, bottom-left 7x7 finder outer corners + center dark
        int[][] origins = {{0, 0}, {0, n - 7}, {n - 7, 0}};
        for (int[] o : origins) {
            check(m[o[0]][o[1]], "finder corner dark");
            check(m[o[0] + 3][o[1] + 3], "finder center dark");
            check(!m[o[0] + 1][o[1] + 1], "finder inner white ring");
        }
        // Timing pattern alternating at row 6 / col 6
        for (int i = 8; i < n - 8; i++) {
            check(m[6][i] == ((i & 1) == 0), "horizontal timing");
            check(m[i][6] == ((i & 1) == 0), "vertical timing");
        }
        // Dark module at (n - 8, 8)
        check(m[n - 8][8], "dark module present");
    }

    private static void testPortLanToggle() throws Exception {
        File tmp = Files.createTempDirectory("u39_v62_ports_").toFile();
        try {
            PortForwardStore store = new PortForwardStore(tmp);
            String err = store.addOrUpdate(39510, 18110, "demo-app", "demo", "/", false);
            check(err == null, "addOrUpdate ok");
            PortForwardStore.Mapping m0 = findPort(store.list(), 39510);
            check(m0 != null && !m0.lanExposed && "127.0.0.1".equals(m0.bindAddress()), "default LAN off");

            check(store.setLanExposed(39510, true), "toggle LAN on");
            PortForwardStore.Mapping m1 = findPort(store.list(), 39510);
            check(m1 != null && m1.lanExposed && "0.0.0.0".equals(m1.bindAddress()), "LAN on persisted");

            check(!store.setLanExposed(39510, true), "no-op toggle returns false");
            check(store.setLanExposed(39510, false), "toggle LAN off");
            PortForwardStore.Mapping m2 = findPort(store.list(), 39510);
            check(m2 != null && !m2.lanExposed && "127.0.0.1".equals(m2.bindAddress()), "LAN off persisted");
            System.out.println("PASS [v6.2-2]: PortForwardStore.setLanExposed persistence");
        } finally {
            deleteRec(tmp);
        }
    }

    private static PortForwardStore.Mapping findPort(List<PortForwardStore.Mapping> list, int hp) {
        for (PortForwardStore.Mapping m : list) if (m.hostPort == hp) return m;
        return null;
    }

    private static void testMultiServiceComposePortRewrite() {
        String multi = "services:\n"
                + "  web:\n"
                + "    image: nginx:alpine\n"
                + "    ports:\n"
                + "      - \"8080:80\"\n"
                + "    depends_on:\n"
                + "      - redis\n"
                + "  redis:\n"
                + "    image: redis:7-alpine\n"
                + "    volumes:\n"
                + "      - /persist/apps/stack/redis:/data\n";
        String updated = AppDeployWizard.rewritePrimaryComposePort(multi, 18120, 80);
        check(updated.contains("- \"18120:80\""), "primary port rewritten");
        check(!updated.contains("- \"8080:80\""), "old port replaced");
        check(updated.contains("redis:7-alpine") && updated.contains("/persist/apps/stack/redis:/data"),
                "secondary DB/cache service preserved");
        System.out.println("PASS [v6.2-3]: Multi-service Compose primary port rewrite");
    }

    private static void testLanUrlAndAppRevisionRollback() throws Exception {
        check(("http" + "://192.168.31.31:39500/app").equals(
                NetworkDiagnostics.buildLanUrl("192.168.31.31", 39500, "app")), "buildLanUrl normalizes path");
        check("".equals(NetworkDiagnostics.buildLanUrl("", 39500, "/")), "empty IP returns empty URL");

        File tmp = Files.createTempDirectory("u39_v62_apps_").toFile();
        try {
            InstalledAppStore store = new InstalledAppStore(tmp);
            String v1Yaml = "services:\n  web:\n    image: nginx:1.25-alpine\n";
            String v2Yaml = "services:\n  web:\n    image: nginx:1.27-alpine\n";
            InstalledAppStore.AppRecord r1 = store.recordInstallOrUpdate(
                    "stack-demo", "Stack Demo", "owner/stack", "nginx:1.25-alpine",
                    "sha256:111111111111", "COMPOSE", "stack-demo", 39512, 18112, 80,
                    "/persist/apps/stack-demo", true, v1Yaml);
            check(r1.configVersion == 1, "v1 version");
            InstalledAppStore.AppRecord r2 = store.recordInstallOrUpdate(
                    "stack-demo", "Stack Demo", "owner/stack", "nginx:1.27-alpine",
                    "sha256:222222222222", "COMPOSE", "stack-demo", 39512, 18112, 80,
                    "/persist/apps/stack-demo", true, v2Yaml);
            check(r2.configVersion == 2 && "sha256:222222222222".equals(r2.imageDigest), "v2 digest persisted");
            List<Integer> revs = store.listRevisions("stack-demo");
            check(revs.size() == 2 && revs.get(0) == 1 && revs.get(1) == 2, "two revisions tracked");
            check(v1Yaml.equals(store.readRevisionYaml("stack-demo", 1)), "v1 YAML readable for rollback");
            check(v2Yaml.equals(store.readRevisionYaml("stack-demo", 2)), "v2 YAML readable");
            System.out.println("PASS [v6.2-4]: LAN URL builder & app revision/digest update-rollback");
        } finally {
            deleteRec(tmp);
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteRec(c);
        f.delete();
    }
}
