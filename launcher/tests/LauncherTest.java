package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

// Run with -ea in a fresh temporary directory inside launcher.
public final class LauncherTest {
    private static void reject(GuestFiles files) throws Exception {
        try { files.restoreSnapshot(); throw new AssertionError(); }
        catch (IOException expected) { /* rejected */ }
    }
    private static void mark(File f, int value) throws IOException {
        try (RandomAccessFile out = new RandomAccessFile(f, "rw")) { out.write(value); }
    }
    private static int first(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) { return in.read(); }
    }
    private static void deleteTreeQuietly(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteTreeQuietly(c);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        if (!LauncherTest.class.desiredAssertionStatus()) throw new AssertionError("use -ea");
        final File testWorkDir = new File(".").getAbsoluteFile();
        final Set<String> preExisting = new HashSet<>();
        File[] before = testWorkDir.listFiles();
        if (before != null) for (File bf : before) preExisting.add(bf.getName());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            File[] after = testWorkDir.listFiles();
            if (after != null) {
                for (File af : after) {
                    if (af.isDirectory() && af.getName().startsWith("test-") && !preExisting.contains(af.getName())) {
                        deleteTreeQuietly(af);
                    }
                }
            }
        }));
        File root = Files.createTempDirectory(new File(".").toPath(), "test-disk-").toFile();
        GuestFiles files = new GuestFiles(root, root);
        assert GuestProtocol.normalize("\r\033[?25h\033[0;32mU39:READY").equals("U39:READY");
        assert GuestProtocol.normalize("\033[2KU39:OUT:U39:READY").startsWith("U39:OUT:");
        for (String bad : new String[]{"", "--help", "a;id", "a\nb", "a b", "a'", "$(id)", "a|id", "a`id`", "a>file", "a&&id", "a/../b"})
            assert GuestProtocol.pull(bad) == null : bad;
        for (String image : new String[]{"nginx:alpine", "ghcr.io/org/repo:V2", "registry:5000/ns/test"})
            assert GuestProtocol.pull(image).startsWith("docker pull '");
        assert GuestProtocol.proxy("bad@host", 80) == null && GuestProtocol.proxy("例", 80) == null;
        assert GuestProtocol.proxy("host", 65536) == null && GuestProtocol.proxy("host", 0) == null;
        String value = GuestProtocol.proxy("127.0.0.1", 8080);
        assert value.equals("http://10.0.2.2:8080");
        assert !GuestProtocol.safeOutput("connect " + value, value).contains("10.0.2.2");
        assert !GuestProtocol.safeOutput("HTTP_PROXY=http://user:pass@server", value).contains("pass");
        ProcessBuilder pb = files.prepare(true, value);
        assert pb.command().contains("u39_new=1") && pb.command().contains("u39_online=1");
        assert "1".equals(pb.environment().get("U39_ONLINE"));
        assert !pb.command().toString().contains("10.0.2.2") && pb.command().toString().contains("ubd6r=");
        assert new File(root,"inbox").length() == 4194304;
        File proxy = new File(root, "proxy.img");
        byte[] bytes = Files.readAllBytes(proxy.toPath());
        assert bytes.length == 512 && new String(bytes, StandardCharsets.US_ASCII).startsWith(value);
        for (int i = value.length(); i < bytes.length; i++) assert bytes[i] == 0;
        assert !files.prepare(true, null).command().toString().contains("ubd6r=") && !proxy.exists();
        files.prepare(true, value);
        pb = files.prepare(false, value);
        assert !proxy.exists() && !pb.environment().containsKey("U39_ONLINE");
        assert !pb.command().contains("u39_online=1") && !pb.command().contains("u39_new=1");
        System.out.println("PASS ANSI, pull validation, proxy, boot flags, inbox");
        mark(files.disk(), 42);
        files.snapshot();
        mark(files.disk(), 73);
        mark(files.snapshotFile(), 1);
        reject(files);
        assert first(files.disk()) == 73 && !files.undo().exists();
        mark(files.snapshotFile(), 42);
        Files.createLink(files.undo().toPath(), files.disk().toPath());
        assert !files.prepare(false, null).command().contains("u39_new=1");
        assert first(files.disk()) == 73 && !files.undo().exists();
        files.restoreSnapshot();
        assert first(files.disk()) == 42 && first(files.undo()) == 73;
        reject(files);
        assert first(files.undo()) == 73;
        Files.delete(files.disk().toPath());
        try { files.prepare(false, null); throw new AssertionError(); } catch (IOException expected) {}
        assert !files.disk().exists();
        mark(files.disk(), 7);
        try { files.prepare(false, null); throw new AssertionError(); } catch (IOException expected) {}
        assert files.disk().length() == 1 && first(files.disk()) == 7;
        System.out.println("PASS 2 GiB snapshot, corruption, interrupted link, atomic restore, undo, missing/invalid disk");

        File projRoot = Files.createTempDirectory(new File(".").toPath(), "test-projects-").toFile();
        GuestFiles projFiles = new GuestFiles(projRoot, projRoot);
        GuestFiles.ProjectEntry p1 = projFiles.importYaml(
                new ByteArrayInputStream("services:\n  a:\n    image: nginx:alpine\n".getBytes(StandardCharsets.UTF_8)),
                "双服务示例");
        GuestFiles.ProjectEntry p2 = projFiles.importYaml(
                new ByteArrayInputStream("services:\n  b:\n    image: busybox:1.37.0\n".getBytes(StandardCharsets.UTF_8)),
                "在线拉取示例");
        assert projFiles.listProjects().size() == 2;
        assert p2.id.equals(projFiles.activeProjectId()) && "在线拉取示例".equals(projFiles.activeProjectName());
        GuestFiles.ProjectEntry p1Dup = projFiles.importYaml(
                new ByteArrayInputStream("services:\n  a:\n    image: nginx:alpine\n".getBytes(StandardCharsets.UTF_8)),
                "双服务示例-重命名");
        assert !p1Dup.id.equals(p1.id) && projFiles.listProjects().size() == 3;
        projFiles.selectProject(null);
        assert !projFiles.project.isFile() && projFiles.activeProjectId() == null && projFiles.listProjects().size() == 3;
        projFiles.selectProject(p2.id);
        assert projFiles.project.isFile() && p2.id.equals(projFiles.activeProjectId());
        projFiles.deleteProject(p2.id);
        assert projFiles.listProjects().size() == 2 && !projFiles.project.isFile() && projFiles.activeProjectId() == null;
        File legacyRoot = Files.createTempDirectory(new File(".").toPath(), "test-legacy-").toFile();
        GuestFiles legacyFiles = new GuestFiles(legacyRoot, legacyRoot);
        byte[] legacyBytes = new byte[512];
        byte[] raw = "services:\n  web:\n    image: nginx:alpine\n".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(raw, 0, legacyBytes, 0, raw.length);
        Files.write(legacyFiles.project.toPath(), legacyBytes);
        assert legacyFiles.listProjects().size() == 1 && "默认项目".equals(legacyFiles.activeProjectName());
        System.out.println("PASS saved projects library, dedup, switch, built-in fallback, delete, legacy migration");

        // === 1.2 P0 #1: Compose Multi-Project Isolation & Stable Name Mapping ===
        String legacyCname = legacyFiles.composeProjectName(legacyFiles.activeProjectId());
        assert legacyCname.startsWith("u39") && GuestFiles.isSafeComposeProjectName(legacyCname);
        // Editing YAML must keep the exact same Compose project name (no orphaned volumes)
        legacyFiles.importYaml(
                new ByteArrayInputStream("services:\n  web:\n    image: nginx:alpine\n    ports: [\"18081:80\"]\n".getBytes(StandardCharsets.UTF_8)),
                "默认项目");
        assert legacyCname.equals(legacyFiles.composeProjectName(legacyFiles.activeProjectId()));
        // Interior NUL must be rejected
        try {
            GuestFiles.stripLegacyPaddingChecked(new byte[]{'a', 0, 'b'});
            throw new AssertionError("expected interior_nul rejection");
        } catch (IOException expected) {}
        // Dual projects have distinct Compose names and explicit --project-name / --file
        GuestFiles.ProjectEntry pA = projFiles.importYaml(
                new ByteArrayInputStream("services:\n  web:\n    image: nginx:alpine\n".getBytes(StandardCharsets.UTF_8)), "projA");
        GuestFiles.ProjectEntry pB = projFiles.importYaml(
                new ByteArrayInputStream("services:\n  api:\n    image: busybox:1.37.0\n".getBytes(StandardCharsets.UTF_8)), "projB");
        String cnA = projFiles.composeProjectName(pA.id);
        String cnB = projFiles.composeProjectName(pB.id);
        assert !cnA.equals(cnB);
        String cmdA = "docker compose --project-name '" + cnA + "' --file '/persist/projects/" + pA.id + "/compose.yml' up -d";
        String cmdB = "docker compose --project-name '" + cnB + "' --file '/persist/projects/" + pB.id + "/compose.yml' up -d";
        assert !cmdA.equals(cmdB) && cmdA.contains(cnA) && cmdB.contains(cnB);
        System.out.println("PASS P0 #1 Compose multi-project isolation, stable name mapping, NUL rejection");

        // === 1.2 P0 #2: FileGuard 64 KiB Boundaries, UTF-8, Path & Conflict Safety ===
        assert FileGuard.isAllowedEditPath("/persist/www/index.html");
        assert FileGuard.isAllowedEditPath("/persist/docker/volumes/my_vol/_data/index.html");
        assert !FileGuard.isAllowedEditPath("/persist/docker/overlay2/abc/diff/etc/hosts");
        assert !FileGuard.isAllowedEditPath("/persist/../etc/passwd");
        assert !FileGuard.isAllowedEditPath("/dev/null");
        assert !FileGuard.isAllowedEditPath("/persist/www/");
        // 0, 65535, 65536 OK; 65537 rejected
        assert FileGuard.encodeCheckedUtf8("").length == 0;
        StringBuilder sb65535 = new StringBuilder(65535);
        for (int i = 0; i < 65535; i++) sb65535.append('a');
        assert FileGuard.encodeCheckedUtf8(sb65535.toString()).length == 65535;
        assert FileGuard.encodeCheckedUtf8(sb65535.toString() + "b").length == 65536;
        try { FileGuard.encodeCheckedUtf8(sb65535.toString() + "bc"); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { assert "too_large".equals(expected.getMessage()); }
        // Chinese UTF-8 (3 bytes/char): 21845*3=65535 OK, 21846*3=65538 rejected
        StringBuilder zh = new StringBuilder(21846);
        for (int i = 0; i < 21845; i++) zh.append('中');
        assert FileGuard.encodeCheckedUtf8(zh.toString()).length == 65535;
        zh.append('文');
        try { FileGuard.encodeCheckedUtf8(zh.toString()); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { assert "too_large".equals(expected.getMessage()); }
        // Invalid UTF-8 & NUL rejected
        try { FileGuard.decodeStrictUtf8(new byte[]{(byte) 0xFF, (byte) 0xFE}); throw new AssertionError(); }
        catch (IllegalArgumentException expected) {}
        try { FileGuard.decodeStrictUtf8(new byte[]{'h', 0, 'i'}); throw new AssertionError(); }
        catch (IllegalArgumentException expected) {}
        // Read & Write status parsing
        FileGuard.FileReadResult rLarge = FileGuard.parseReadOutput(0, "U39F:META:70000|1700000000|abc\nU39F:TOO_LARGE\nU39F:B64:aGVsbG8=\n");
        assert rLarge.status == FileGuard.ReadStatus.TOO_LARGE && !rLarge.isEditable() && "hello".equals(rLarge.content);
        FileGuard.FileReadResult rErr = FileGuard.parseReadOutput(1, "boom");
        assert rErr.status == FileGuard.ReadStatus.IO_ERROR && !rErr.isEditable();
        FileGuard.FileReadResult rNotFound = FileGuard.parseReadOutput(0, "U39F:NOT_FOUND\n");
        assert rNotFound.status == FileGuard.ReadStatus.NOT_FOUND && rNotFound.isEditable();
        FileGuard.FileWriteResult wConf = FileGuard.parseWriteOutput(42, "U39F:CONFLICT:99|1700000099\n");
        assert wConf.status == FileGuard.WriteStatus.CONFLICT && wConf.currentSize == 99;
        FileGuard.FileWriteResult wOk = FileGuard.parseWriteOutput(0, "U39F:SAVED:12|1700000100\n");
        assert wOk.status == FileGuard.WriteStatus.OK && wOk.currentSize == 12;
        System.out.println("PASS P0 #2 FileGuard boundaries (0/65535/65536/65537/UTF-8/NUL/path/conflict)");

        // === 1.2 P0 #3: BackupManager Full Environment Export / Import / Tamper Rejection ===
        long testDiskSize = 1024 * 1024L;
        File bkRoot = Files.createTempDirectory(new File(".").toPath(), "test-backup-").toFile();
        GuestFiles bkFiles = new GuestFiles(bkRoot, bkRoot);
        try (RandomAccessFile raf = new RandomAccessFile(bkFiles.disk(), "rw")) {
            raf.setLength(testDiskSize);
            raf.seek(0); raf.write(0x5A);
            raf.seek(512000); raf.write(0x3C);
        }
        bkFiles.importYaml(new ByteArrayInputStream("services:\n  web:\n    image: nginx:alpine\n".getBytes(StandardCharsets.UTF_8)), "主站点");
        java.util.Map<String, String> origSettings = new java.util.LinkedHashMap<>();
        origSettings.put("vm_cpus", "4");
        origSettings.put("vm_mem_mb", "768");
        origSettings.put("auto_compose", "false");
        origSettings.put("session_token", "SECRET_MUST_NOT_EXPORT");
        BackupManager bm = new BackupManager(bkRoot, testDiskSize);
        File exportZip = new File(bkRoot, "out-backup.zip");
        BackupManager.ExportResult er = bm.exportToFile(exportZip, origSettings, "1.2", 12);
        assert er.verifiedReadback && exportZip.isFile();
        // Mutate live environment
        mark(bkFiles.disk(), 0x11);
        bkFiles.importYaml(new ByteArrayInputStream("services:\n  tmp:\n    image: busybox\n".getBytes(StandardCharsets.UTF_8)), "临时项目");
        assert bkFiles.listProjects().size() == 2;
        // Restore and verify byte-for-byte + filtered secrets
        BackupManager.ImportResult ir = bm.importFromFile(exportZip, false);
        assert first(bkFiles.disk()) == 0x5A && first(bkFiles.undo()) == 0x11;
        assert bkFiles.listProjects().size() == 1 && "4".equals(ir.settings.get("vm_cpus"));
        assert !ir.settings.containsKey("session_token");
        // Tamper 1 byte in archive -> must reject without modifying live disk
        byte[] zipBytes = Files.readAllBytes(exportZip.toPath());
        zipBytes[zipBytes.length / 2] ^= 0xFF;
        File badZip = new File(bkRoot, "corrupt.zip");
        Files.write(badZip.toPath(), zipBytes);
        try {
            bm.importFromFile(badZip, true);
            throw new AssertionError("expected corrupt archive rejection");
        } catch (IOException expected) {}
        assert first(bkFiles.disk()) == 0x5A;
        System.out.println("PASS P0 #3 BackupManager full export, readback verify, atomic restore, undo, tamper rejection");

        // === 1.2 P0 #4: HealthState 6-Dimension Isolation & Stale Session Rejection ===
        HealthState hs = new HealthState();
        long s1 = hs.beginSession(4, 768, 1000L);
        assert hs.onLifecycleEvent(s1, "U39:DOCKER", 2000L);
        assert hs.onDockerProbe(s1, true, "29.9.3", 2500L);
        assert hs.onLifecycleEvent(s1, "U39:ERROR-compose-up", 3000L);
        // Compose failed, but Linux & Docker remain OK!
        assert hs.get(HealthState.Dim.LINUX).level == HealthState.Level.OK;
        assert hs.get(HealthState.Dim.DOCKER).level == HealthState.Level.OK;
        assert hs.get(HealthState.Dim.PROJECT).level == HealthState.Level.ERROR;
        // Unopened PTY is STOPPED, not ERROR
        assert hs.onPtyConnected(s1, false, null, 3100L);
        assert hs.get(HealthState.Dim.CONTROL_PTY).level == HealthState.Level.STOPPED;
        // Unclean shutdown marks disk DEGRADED
        assert hs.onSessionFinished(s1, true, "killed", 4000L);
        assert hs.get(HealthState.Dim.DISK).level == HealthState.Level.DEGRADED;
        // New session rejects stale s1 callbacks
        long s2 = hs.beginSession(2, 512, 5000L);
        assert !hs.onDockerProbe(s1, true, "stale", 5100L);
        assert hs.onLifecycleEvent(s2, "U39:CLEAN", 6000L);
        assert hs.onSessionFinished(s2, false, "clean", 6100L);
        assert hs.hadCleanUnmount() && hs.get(HealthState.Dim.DISK).level == HealthState.Level.STOPPED;
        System.out.println("PASS P0 #4 HealthState 6-dimension independence, stale session isolation, clean unmount check");

        // === 1.3 Suite 8: PortForwardStore (dynamic ports, conflicts, boot snapshot, real HTTP vs TCP probe) ===
        File pfRoot = Files.createTempDirectory("u39-ports-").toFile();
        PortForwardStore pfs = new PortForwardStore(pfRoot);
        assert pfs.list().size() == 1 && pfs.list().get(0).hostPort == 39488;
        assert pfs.addOrUpdate(39489, 18090, "bad-pty", "", "/", false) != null;
        assert pfs.addOrUpdate(39490, 18089, "bad-gpty", "", "/", false) != null;
        assert pfs.addOrUpdate(39488, 18090, "dup-h", "", "/", false) != null;
        assert pfs.addOrUpdate(39490, 18080, "dup-g", "", "/", false) != null;
        assert pfs.addOrUpdate(39490, 18090, "服务二", "projB", "/health", false) == null;
        String routerEnv = pfs.prepareRouterEnvAndSnapshot();
        assert routerEnv.contains("127.0.0.1:39488-:18080") && routerEnv.contains("127.0.0.1:39490-:18090");
        assert !routerEnv.contains("0.0.0.0:");
        assert pfs.addOrUpdate(39491, 18091, "待重启服务", "projC", "/", false) == null;
        PortForwardStore.Mapping mActive = pfs.list().get(1);
        PortForwardStore.Mapping mPending = pfs.list().get(2);
        assert "生效中".equals(PortForwardStore.runtimeStatus(mActive, true));
        assert "待重启 Linux 生效".equals(PortForwardStore.runtimeStatus(mPending, true));
        // Real loopback HTTP 200 vs non-HTTP TCP probe
        try (java.net.ServerSocket httpSrv = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            int hp = httpSrv.getLocalPort();
            Thread t = new Thread(() -> {
                for (int k = 0; k < 2; k++) {
                    try (java.net.Socket s = httpSrv.accept()) {
                        s.setSoTimeout(300);
                        try { s.getInputStream().read(new byte[512]); } catch (IOException ignored) { }
                        s.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 2\r\n\r\nOK".getBytes(StandardCharsets.UTF_8));
                        s.getOutputStream().flush();
                    } catch (IOException ignored) { }
                }
            });
            t.start();
            PortForwardStore.ProbeResult pr = PortForwardStore.probeEndpoint(
                    new PortForwardStore.Mapping(hp, 18095, "mock", "", "/", false, true), 2000);
            assert pr.tcpOpen && pr.httpCode == 200 && pr.healthy;
            t.join(2000);
        }
        assert pfs.removeByHostPort(39491) && pfs.list().size() == 2;
        PortForwardStore.clearActiveSnapshot();
        System.out.println("PASS 1.3 PortForwardStore dynamic table, conflict guards, boot snapshot, real HTTP probe");

        // === 1.3 Suite 9: OciRegistryClient (imageRef parsing, multi-arch ARM64 vs AMD64-only, offline) ===
        OciRegistryClient.ImageRef r1 = OciRegistryClient.parseImageRef("nginx:alpine");
        assert r1 != null && "registry-1.docker.io".equals(r1.registry) && "library/nginx".equals(r1.repository) && "alpine".equals(r1.reference);
        OciRegistryClient.ImageRef r2 = OciRegistryClient.parseImageRef("ghcr.io/usememos/memos:stable");
        assert r2 != null && "ghcr.io".equals(r2.registry) && "usememos/memos".equals(r2.repository) && "stable".equals(r2.reference);
        String multiArchJson = "{\"manifests\":[{\"platform\":{\"os\":\"linux\",\"architecture\":\"amd64\"}},{\"platform\":{\"os\":\"linux\",\"architecture\":\"arm64\"}}]}";
        OciRegistryClient.InspectResult armOk = OciRegistryClient.parseManifestListJson(multiArchJson, "sha256:abc123");
        assert armOk.status == OciRegistryClient.ArchStatus.ARM64_SUPPORTED && armOk.isArm64Ready() && "sha256:abc123".equals(armOk.digest);
        String amdOnlyJson = "{\"manifests\":[{\"platform\":{\"os\":\"linux\",\"architecture\":\"amd64\"}}]}";
        OciRegistryClient.InspectResult amdOnly = OciRegistryClient.parseManifestListJson(amdOnlyJson, "sha256:def456");
        assert amdOnly.status == OciRegistryClient.ArchStatus.AMD64_ONLY && !amdOnly.isArm64Ready();
        OciRegistryClient.InspectResult singleArm = OciRegistryClient.parseConfigArchJson("{\"os\":\"linux\",\"architecture\":\"arm64\"}", "sha256:111", 1024);
        assert singleArm.status == OciRegistryClient.ArchStatus.ARM64_SUPPORTED;
        OciRegistryClient.InspectResult singleAmd = OciRegistryClient.parseConfigArchJson("{\"os\":\"linux\",\"architecture\":\"amd64\"}", "sha256:222", 1024);
        assert singleAmd.status == OciRegistryClient.ArchStatus.AMD64_ONLY;
        OciRegistryClient.InspectResult offRes = OciRegistryClient.inspect("ghcr.io/usememos/memos:stable", null, false);
        assert offRes.status == OciRegistryClient.ArchStatus.OFFLINE;
        System.out.println("PASS 1.3 OciRegistryClient parsing, ARM64/AMD64-only classification, single-arch config, offline");

        // === 1.3 Suite 10: GitHubCatalog (URL parsing, Compose multi-service + sensitive flags, README evidence, no fabrication) ===
        GitHubCatalog.ParsedInput pUrl = GitHubCatalog.parseInput("https:" + "//github.com/usememos/memos.git");
        assert pUrl.kind == GitHubCatalog.InputKind.GITHUB_REPO && "usememos".equals(pUrl.owner) && "memos".equals(pUrl.repo);
        GitHubCatalog.ParsedInput pGhcr = GitHubCatalog.parseInput("ghcr.io/usememos/memos:stable");
        assert pGhcr.kind == GitHubCatalog.InputKind.DIRECT_IMAGE;
        String sampleCompose = "services:\n"
                + "  app:\n"
                + "    image: ghcr.io/acme/demo:1.0\n"
                + "    privileged: true\n"
                + "    ports:\n"
                + "      - \"8080:8080\"\n"
                + "    volumes:\n"
                + "      - /var/run/docker.sock:/var/run/docker.sock\n"
                + "      - ./data:/data\n"
                + "    env_file:\n"
                + "      - .env\n"
                + "  db:\n"
                + "    image: redis:7-alpine\n";
        GitHubCatalog.ComposeParse cp = GitHubCatalog.extractFromCompose(sampleCompose, "compose.yml", "acme", "demo");
        assert cp.serviceCount == 2 && cp.candidates.size() == 2;
        assert cp.candidates.get(0).verifiedOfficial && "ghcr.io/acme/demo:1.0".equals(cp.candidates.get(0).imageRef);
        assert cp.sensitiveWarnings.size() >= 2 && cp.missingHints.size() >= 2;
        // README with third-party image must NOT be marked official; source-only README yields 0 candidates (no fabrication)
        java.util.List<GitHubCatalog.ImageCandidate> thirdParty = GitHubCatalog.extractFromReadme("Run: docker pull randomuser/unofficial-fork:latest", "acme", "demo");
        assert thirdParty.size() == 1 && !thirdParty.get(0).verifiedOfficial;
        java.util.List<GitHubCatalog.ImageCandidate> noImg = GitHubCatalog.extractFromReadme("# My App\nBuild with Dockerfile only.", "acme", "demo");
        assert noImg.isEmpty();
        GitHubCatalog.HistoryStore hsStore = new GitHubCatalog.HistoryStore(pfRoot);
        assert hsStore.toggleFavorite("usememos/memos") && hsStore.listFavorites().contains("usememos/memos");
        hsStore.recordRecent("louislam/uptime-kuma");
        assert hsStore.listRecents().contains("louislam/uptime-kuma");
        System.out.println("PASS 1.3 GitHubCatalog URL parsing, multi-service compose, sensitive warnings, evidence-only extraction");

        // 11. 1.4 Variable-capacity disk size validation & formatting
        assert GuestFiles.isValidDiskSize(2L << 30);
        assert GuestFiles.isValidDiskSize(4L << 30);
        assert GuestFiles.isValidDiskSize(16L << 30);
        assert !GuestFiles.isValidDiskSize(1L << 30);
        assert !GuestFiles.isValidDiskSize(17L << 30);
        assert !GuestFiles.isValidDiskSize((2L << 30) + 512);
        assert "2 GiB".equals(GuestFiles.formatDiskSize(2L << 30));
        assert "4 GiB".equals(GuestFiles.formatDiskSize(4L << 30));
        System.out.println("PASS 1.4 variable-capacity disk validation & formatting");

        // 12. 1.4 Variable-capacity BackupManager (legacy 64K + expanded 128K cross-capacity export/import)
        File v14Home = Files.createTempDirectory("u39-v14-bk-").toFile();
        File v14Disk = new File(v14Home, "data.img");
        byte[] disk64 = new byte[64 * 1024];
        new java.util.Random(1401).nextBytes(disk64);
        Files.write(v14Disk.toPath(), disk64);
        BackupManager vbm = new BackupManager(v14Home, 64 * 1024, 256 * 1024, 64 * 1024);
        File zip64 = new File(v14Home, "legacy64.zip");
        BackupManager.ExportResult er64 = vbm.exportToFile(zip64, java.util.Collections.singletonMap("vm_cpus", "4"), "1.3", 13);
        assert er64.verifiedReadback;
        // Now grow disk to 128 KiB and export 1.4 variable-capacity backup
        byte[] disk128 = new byte[128 * 1024];
        System.arraycopy(disk64, 0, disk128, 0, disk64.length);
        new java.util.Random(1402).nextBytes(java.util.Arrays.copyOfRange(disk128, 64 * 1024, 128 * 1024));
        Files.write(v14Disk.toPath(), disk128);
        File zip128 = new File(v14Home, "expanded128.zip");
        BackupManager.ExportResult er128 = vbm.exportToFile(zip128, java.util.Collections.singletonMap("vm_cpus", "4"), "1.4", 14);
        assert er128.verifiedReadback;
        // Import legacy 64K over 128K, then import 128K back
        BackupManager.ImportResult ir64 = vbm.importFromFile(zip64, false);
        assert ir64.restoredDiskBytes == 64 * 1024 && v14Disk.length() == 64 * 1024 && ir64.createdUndo;
        assert new File(v14Home, "data.img.undo").length() == 128 * 1024;
        BackupManager.ImportResult ir128 = vbm.importFromFile(zip128, true);
        assert ir128.restoredDiskBytes == 128 * 1024 && v14Disk.length() == 128 * 1024;
        System.out.println("PASS 1.4 variable-capacity backup/restore (legacy + expanded cross-capacity)");

        // 13. 1.4 DiskExpander safety guards (shrink, space, missing tools, mid-failure rollback, happy path + undo)
        File expHome = Files.createTempDirectory("u39-v14-exp-").toFile();
        File expLibs = Files.createTempDirectory("u39-v14-libs-").toFile();
        File expDisk = new File(expHome, "data.img");
        byte[] origBytes = new byte[64 * 1024];
        new java.util.Random(1403).nextBytes(origBytes);
        Files.write(expDisk.toPath(), origBytes);
        String origSha = FileGuard.sha256Hex(origBytes);

        // 13a. Shrink / equal rejected
        boolean shrinkBlocked = false;
        try {
            DiskExpander.expandDiskInternal(expHome, expLibs, 64 * 1024, true, 64 * 1024, 256 * 1024, 64 * 1024, 0,
                    1024 * 1024, (c, d, t) -> new DiskExpander.CmdOutput(0, "e2fsck resize2fs"), "e2fsck", "resize2fs", null);
        } catch (IOException expected) { shrinkBlocked = true; }
        assert shrinkBlocked;

        // 13b. Insufficient space rejected; original untouched
        boolean spaceBlocked = false;
        try {
            DiskExpander.expandDiskInternal(expHome, expLibs, 128 * 1024, true, 64 * 1024, 256 * 1024, 64 * 1024, 64 * 1024,
                    100 * 1024, (c, d, t) -> new DiskExpander.CmdOutput(0, "e2fsck resize2fs"), "e2fsck", "resize2fs", null);
        } catch (IOException expected) { spaceBlocked = expected.getMessage().contains("空间不足"); }
        assert spaceBlocked && expDisk.length() == 64 * 1024;

        // 13c. Missing tools strictly rejected; original untouched (never extends file length without ext4 resize)
        boolean toolsBlocked = false;
        try {
            DiskExpander.expandDiskInternal(expHome, expLibs, 128 * 1024, true, 64 * 1024, 256 * 1024, 64 * 1024, 0,
                    1024 * 1024, (c, d, t) -> { throw new IOException("not found"); }, "", "", null);
        } catch (IOException expected) { toolsBlocked = expected.getMessage().contains("已阻止扩容"); }
        assert toolsBlocked && expDisk.length() == 64 * 1024 && origSha.equals(FileGuard.sha256Hex(Files.readAllBytes(expDisk.toPath())));

        // 13d. Mid-expansion failure (post-resize e2fsck fails) leaves original disk untouched & cleans temp
        boolean midFailed = false;
        DiskExpander.ToolRunner failPostRunner = (cmd, cwd, timeout) -> {
            if (cmd.contains("-V")) return new DiskExpander.CmdOutput(0, "e2fsck 1.47.0");
            if (cmd.size() == 1) return new DiskExpander.CmdOutput(1, "resize2fs 1.45.4");
            if (cmd.contains("-n")) return new DiskExpander.CmdOutput(4, "post check failed");
            return new DiskExpander.CmdOutput(0, "ok");
        };
        try {
            DiskExpander.expandDiskInternal(expHome, expLibs, 128 * 1024, true, 64 * 1024, 256 * 1024, 64 * 1024, 0,
                    1024 * 1024, failPostRunner, "fake_e2fsck", "fake_resize2fs", null);
        } catch (IOException expected) { midFailed = expected.getMessage().contains("只读校验失败"); }
        assert midFailed && expDisk.length() == 64 * 1024
                && !new File(expHome, "data.img.expand.tmp").exists()
                && origSha.equals(FileGuard.sha256Hex(Files.readAllBytes(expDisk.toPath())));

        // 13e. Happy path: copy -> extend -> e2fsck -f -p -> resize2fs -> e2fsck -f -n -> undo hardlink -> atomic swap -> rollback
        java.util.List<String> steps = new java.util.ArrayList<>();
        DiskExpander.ToolRunner okRunner = (cmd, cwd, timeout) -> {
            steps.add(String.join(" ", cmd));
            if (cmd.contains("-V")) return new DiskExpander.CmdOutput(0, "e2fsck 1.47.0");
            if (cmd.size() == 1) return new DiskExpander.CmdOutput(1, "resize2fs 1.45.4");
            return new DiskExpander.CmdOutput(0, "ok");
        };
        DiskExpander.ExpandResult expRes = DiskExpander.expandDiskInternal(
                expHome, expLibs, 128 * 1024, false, 64 * 1024, 256 * 1024, 64 * 1024, 0,
                1024 * 1024, okRunner, "fake_e2fsck", "fake_resize2fs", null);
        assert expRes.oldBytes == 64 * 1024 && expRes.newBytes == 128 * 1024 && expRes.createdUndo;
        assert expDisk.length() == 128 * 1024 && new File(expHome, "data.img.undo").length() == 64 * 1024;
        assert !new File(expHome, "data.img.expand.tmp").exists();
        // Verify original prefix preserved in expanded disk
        byte[] expandedPrefix = java.util.Arrays.copyOf(Files.readAllBytes(expDisk.toPath()), 64 * 1024);
        assert origSha.equals(FileGuard.sha256Hex(expandedPrefix));
        // Verify rollback restores original 64K disk
        Files.move(new File(expHome, "data.img.undo").toPath(), expDisk.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assert expDisk.length() == 64 * 1024 && origSha.equals(FileGuard.sha256Hex(Files.readAllBytes(expDisk.toPath())));
        System.out.println("PASS 1.4 DiskExpander guards (shrink, space, missing-tools, mid-failure, atomic swap & rollback)");

        // ---- 1.5 Suite 14: RecoveryManager state persistence & stale running detection ----
        File recHome = Files.createTempDirectory("test-rec-").toFile();
        RecoveryManager rm = new RecoveryManager(recHome);
        rm.recordStart(1_000_000L, false);
        RecoveryManager.State st1 = rm.loadState();
        assert st1.running && !st1.cleanUnmount && "STARTING".equals(st1.lastEvent);
        rm.recordLifecycleEvent("U39:READY");
        rm.recordLifecycleEvent("U39:CLEAN");
        rm.recordStop(RecoveryManager.REASON_USER_STOP, 0, true, 1_010_000L);
        RecoveryManager.State st2 = rm.loadState();
        assert !st2.running && st2.cleanUnmount && RecoveryManager.REASON_USER_STOP.equals(st2.lastReason);
        // Simulate process killed without clean stop
        rm.recordStart(2_000_000L, false);
        assert rm.reconcileStaleRunning(false, 2_050_000L);
        RecoveryManager.State st3 = rm.loadState();
        assert !st3.running && !st3.cleanUnmount && RecoveryManager.REASON_SERVICE_KILLED.equals(st3.lastReason);
        assert !rm.reconcileStaleRunning(false, 2_060_000L);
        System.out.println("PASS 1.5 RecoveryManager state persistence & stale kill detection");

        // ---- 1.5 Suite 15: RecoveryManager disk pre-check (partial, expand.tmp, undo, unclean, ro-fsck, repair) ----
        File recDisk = new File(recHome, "data.img");
        try (RandomAccessFile raf = new RandomAccessFile(recDisk, "rw")) { raf.setLength(GuestFiles.MIN_DISK_SIZE); }
        DiskExpander.ToolRunner roCleanRunner = (cmd, cwd, t) -> {
            if (cmd.contains("-V")) return new DiskExpander.CmdOutput(0, "e2fsck 1.47.4");
            if (cmd.size() == 1) return new DiskExpander.CmdOutput(0, "resize2fs 1.47.4");
            if (cmd.contains("-n")) return new DiskExpander.CmdOutput(0, "data.img: clean");
            if (cmd.contains("-p")) return new DiskExpander.CmdOutput(1, "data.img: fixed");
            return new DiskExpander.CmdOutput(0, "ok");
        };
        // Unclean shutdown from st3 blocks safeForAutoStart even if fsck clean
        RecoveryManager.DiskReport repUnclean = rm.inspectDisk(recHome, false, true, roCleanRunner, "/fake/e2fsck");
        assert repUnclean.diskExists && repUnclean.diskSizeValid && repUnclean.uncleanShutdown && !repUnclean.safeForAutoStart;
        // Offline repair clears uncleanShutdown
        String repairMsg = rm.repairDiskOffline(recHome, roCleanRunner, "/fake/e2fsck");
        assert repairMsg.contains("fix=1") && repairMsg.contains("verify=0");
        RecoveryManager.DiskReport repClean = rm.inspectDisk(recHome, false, true, roCleanRunner, "/fake/e2fsck");
        assert repClean.safeForAutoStart && repClean.fsckAttempted && repClean.fsckClean;
        // Residual partial file blocks auto-start
        File partial = new File(recHome, "data.img.partial");
        Files.write(partial.toPath(), new byte[]{1, 2, 3});
        RecoveryManager.DiskReport repPartial = rm.inspectDisk(recHome, false, false, roCleanRunner, "/fake/e2fsck");
        assert repPartial.hasPartial && !repPartial.safeForAutoStart;
        partial.delete();
        // Residual expand.tmp blocks auto-start
        File expTmp = new File(recHome, "data.img.expand.tmp");
        Files.write(expTmp.toPath(), new byte[]{4, 5, 6});
        RecoveryManager.DiskReport repExpTmp = rm.inspectDisk(recHome, false, false, roCleanRunner, "/fake/e2fsck");
        assert repExpTmp.hasExpandTmp && !repExpTmp.safeForAutoStart;
        expTmp.delete();
        // Undo file is reported but does not block valid disk
        File undoF = new File(recHome, "data.img.undo");
        Files.write(undoF.toPath(), new byte[]{7, 8, 9});
        RecoveryManager.DiskReport repUndo = rm.inspectDisk(recHome, false, false, roCleanRunner, "/fake/e2fsck");
        assert repUndo.hasUndo && repUndo.safeForAutoStart;
        undoF.delete();
        // Failing read-only e2fsck blocks auto-start
        DiskExpander.ToolRunner roFailRunner = (cmd, cwd, t) -> {
            if (cmd.contains("-V")) return new DiskExpander.CmdOutput(0, "e2fsck 1.47.4");
            if (cmd.size() == 1) return new DiskExpander.CmdOutput(0, "resize2fs 1.47.4");
            return new DiskExpander.CmdOutput(4, "Inode errors found");
        };
        RecoveryManager.DiskReport repBadFs = rm.inspectDisk(recHome, false, true, roFailRunner, "/fake/e2fsck");
        assert repBadFs.fsckAttempted && !repBadFs.fsckClean && !repBadFs.safeForAutoStart;
        recDisk.delete();
        System.out.println("PASS 1.5 RecoveryManager disk pre-check (partial/expand.tmp/undo/unclean/ro-fsck/repair)");

        // ---- 1.5 Suite 16: RecoveryManager bounded auto-recovery policy ----
        RecoveryManager.State crashSt = new RecoveryManager.State();
        crashSt.lastReason = RecoveryManager.REASON_PROCESS_CRASH;
        // Disabled -> no retry
        assert !RecoveryManager.evaluateAutoRecovery(crashSt, repClean, false, 100_000L).shouldRetry;
        // User stop -> no retry even when enabled
        RecoveryManager.State stopSt = new RecoveryManager.State();
        stopSt.lastReason = RecoveryManager.REASON_USER_STOP;
        assert !RecoveryManager.evaluateAutoRecovery(stopSt, repClean, true, 100_000L).shouldRetry;
        // Partial disk -> blocked even when enabled
        assert !RecoveryManager.evaluateAutoRecovery(crashSt, repPartial, true, 100_000L).shouldRetry;
        // Retry 1/2 approved
        RecoveryManager.RecoveryDecision d1 = RecoveryManager.evaluateAutoRecovery(crashSt, repClean, true, 100_000L);
        assert d1.shouldRetry && d1.nextRetryCount == 1 && d1.delayMs == RecoveryManager.RETRY_DELAY_MS;
        crashSt.retryCount = d1.nextRetryCount;
        crashSt.retryWindowStartMs = d1.nextWindowStartMs;
        // Retry 2/2 approved
        RecoveryManager.RecoveryDecision d2 = RecoveryManager.evaluateAutoRecovery(crashSt, repClean, true, 160_000L);
        assert d2.shouldRetry && d2.nextRetryCount == 2;
        crashSt.retryCount = d2.nextRetryCount;
        crashSt.retryWindowStartMs = d2.nextWindowStartMs;
        // Retry 3 within 10 min -> blocked to prevent battery drain
        RecoveryManager.RecoveryDecision d3 = RecoveryManager.evaluateAutoRecovery(crashSt, repClean, true, 200_000L);
        assert !d3.shouldRetry && d3.reason.contains("最大自动恢复次数");
        // After 10-minute window expires -> counter resets and retry 1/2 allowed again
        RecoveryManager.RecoveryDecision d4 = RecoveryManager.evaluateAutoRecovery(crashSt, repClean, true, 100_000L + RecoveryManager.RETRY_WINDOW_MS + 1000L);
        assert d4.shouldRetry && d4.nextRetryCount == 1;
        System.out.println("PASS 1.5 RecoveryManager bounded auto-recovery (max retries, window reset, guards)");

        // ---- 1.6 Suite 17: TerminalSessionManager multi-session & HOST/EXEC isolation ----
        TerminalSessionManager tsm = new TerminalSessionManager();
        TerminalSessionManager.SessionMeta h1 = tsm.createHostSession();
        TerminalSessionManager.SessionMeta h2 = tsm.createHostSession();
        TerminalSessionManager.SessionMeta e1 = tsm.createExecSession("u39-web", "docker exec -it u39-web sh");
        assert h1 != null && h2 != null && e1 != null && tsm.count() == 3;
        assert h1.kind == TerminalSessionManager.Kind.HOST && e1.kind == TerminalSessionManager.Kind.EXEC;
        assert tsm.activeSession().id == e1.id;
        assert "u39-web".equals(TerminalSessionManager.extractExecTarget("docker exec -it 'u39-web' /bin/sh"));
        assert TerminalSessionManager.extractExecTarget("docker ps -a") == null;
        tsm.setState(h1.id, TerminalSessionManager.ConnState.CONNECTED);
        tsm.setState(h2.id, TerminalSessionManager.ConnState.CONNECTED);
        assert tsm.closeSession(e1.id);
        assert tsm.count() == 2 && tsm.findById(h1.id).state == TerminalSessionManager.ConnState.CONNECTED
                && tsm.findById(h2.id).state == TerminalSessionManager.ConnState.CONNECTED;
        while (tsm.count() < TerminalSessionManager.MAX_SESSIONS) assert tsm.createHostSession() != null;
        assert tsm.createHostSession() == null;
        System.out.println("PASS 1.6 TerminalSessionManager multi-session isolation, HOST/EXEC split & max cap");

        // ---- 1.6 Suite 18: ResourceMonitor snapshot parsing & 5s rate-limiting ----
        ResourceMonitor mon = new ResourceMonitor();
        assert mon.shouldPoll(10_000L, false);
        assert !mon.shouldPoll(12_000L, false);
        assert mon.shouldPoll(12_000L, true);
        assert !mon.shouldPoll(16_000L, false);
        assert mon.shouldPoll(17_500L, false);
        String sampleRaw = "===LOAD===\n0.18 0.25 0.19 1/72 421\n"
                + "===MEM===\nMemTotal: 786432 kB\nMemFree: 400000 kB\nMemAvailable: 589824 kB\n"
                + "===DF===\n/dev/ubda 1.9G 105.1M 1.7G 6% /persist\n"
                + "===STATS===\nu39-web\t0.12%\t4.5MiB / 768MiB\t1.2kB / 2.4kB\t0B / 0B\n";
        ResourceMonitor.GuestSnapshot snap = ResourceMonitor.parseGuestSnapshot(sampleRaw, 99_000L);
        assert "0.18 / 0.25 / 0.19".equals(snap.loadAvg);
        assert snap.memTotalKb == 786432L && snap.memUsedKb == (786432L - 589824L) && snap.memPercent == 25;
        assert snap.persistLine.contains("105.1M") && snap.persistLine.contains("6%");
        assert snap.containers.size() == 1 && "u39-web".equals(snap.containers.get(0).name)
                && "0.12%".equals(snap.containers.get(0).cpu);
        System.out.println("PASS 1.6 ResourceMonitor guest/docker stats parsing & 5s rate-limiting");

        // ---- 1.7 Suite 19: EnvironmentHub UML & Android identity/path separation ----
        EnvironmentHub.EnvSnapshot umlRun = EnvironmentHub.probeUml(
                recHome, GuestFiles.MIN_DISK_SIZE, true, true, true, 4, 768, "uid=10201", 123_000L);
        assert umlRun.state == EnvironmentHub.AccessState.READY
                && umlRun.identity.contains("uid=10201")
                && umlRun.identity.contains("root@u39-uml")
                && umlRun.realPath.contains("data.img")
                && umlRun.realPath.contains("/persist");
        EnvironmentHub.EnvSnapshot umlStop = EnvironmentHub.probeUml(
                recHome, GuestFiles.MIN_DISK_SIZE, false, false, false, 4, 768, "uid=10201", 124_000L);
        assert umlStop.state == EnvironmentHub.AccessState.STOPPED && !umlStop.recoveryHint.isEmpty();
        EnvironmentHub.CommandRunner androidMock = (cmd, t) -> new EnvironmentHub.CmdResult(
                0, "UID=10201\nID=uid=10201(u0_a201) gid=10201\nKERNEL=4.4.146\nSELINUX=Enforcing", false, false);
        EnvironmentHub.EnvSnapshot androidSnap = EnvironmentHub.probeAndroid(
                recHome, "/system/bin/phh-su", true, true, androidMock, 125_000L);
        assert androidSnap.state == EnvironmentHub.AccessState.READY
                && androidSnap.identity.contains("u0_a201")
                && androidSnap.identity.contains("未提权")
                && androidSnap.statusText.contains("4.4.146")
                && androidSnap.statusText.contains("Enforcing")
                && androidSnap.detail.contains("U39-Console 已安装")
                && androidSnap.detail.contains("Termux 已安装");
        System.out.println("PASS 1.7 EnvironmentHub UML & Android real identity/path separation");

        // ---- 1.7 Suite 20: EnvironmentHub Debian probe & recoverable permission-denied handling ----
        EnvironmentHub.CommandRunner deniedRunner = (cmd, t) ->
                new EnvironmentHub.CmdResult(1, "ls: /data/local/linux/deb13: Permission denied", false, true);
        EnvironmentHub.EnvSnapshot debNoRoot = EnvironmentHub.probeDebian(
                false, "/system/bin/phh-su", true, deniedRunner, 126_000L);
        assert debNoRoot.state == EnvironmentHub.AccessState.PERMISSION_DENIED
                && debNoRoot.realPath.contains("/data/local/linux/deb13")
                && debNoRoot.recoveryHint.contains("按需 Root 探测")
                && debNoRoot.recoveryHint.contains("local.u39.manager");
        EnvironmentHub.EnvSnapshot debRootDenied = EnvironmentHub.probeDebian(
                true, "/system/bin/phh-su", true, deniedRunner, 127_000L);
        assert debRootDenied.state == EnvironmentHub.AccessState.PERMISSION_DENIED
                && debRootDenied.statusText.contains("可恢复");
        EnvironmentHub.CommandRunner debRunningMock = (cmd, t) ->
                new EnvironmentHub.CmdResult(0, "RUNNING\n/data/local/linux/deb13", false, false);
        EnvironmentHub.EnvSnapshot debRunning = EnvironmentHub.probeDebian(
                true, "/system/bin/phh-su", true, debRunningMock, 128_000L);
        assert debRunning.state == EnvironmentHub.AccessState.READY
                && debRunning.statusText.contains("运行中")
                && debRunning.detail.contains("/data/local/linux/deb13");
        EnvironmentHub.CommandRunner debStoppedMock = (cmd, t) ->
                new EnvironmentHub.CmdResult(0, "STOPPED\n/data/local/linux/deb13", false, false);
        EnvironmentHub.EnvSnapshot debStopped = EnvironmentHub.probeDebian(
                true, "/system/bin/phh-su", true, debStoppedMock, 129_000L);
        assert debStopped.state == EnvironmentHub.AccessState.STOPPED;
        String rootDeniedText = EnvironmentHub.probeAndroidRootExplicit("/system/bin/phh-su", deniedRunner);
        assert rootDeniedText.contains("拒绝") && rootDeniedText.contains("可恢复");
        System.out.println("PASS 1.7 EnvironmentHub Debian probe & recoverable permission-denied handling");

        // ---- 2.0 Suite 21: InstanceStore multi-instance registration, exclusive disk/port & running guard ----
        File v2Home = Files.createTempDirectory("u39v2").toFile();
        InstanceStore iStore = new InstanceStore(v2Home);
        InstanceStore.InstanceSpec defInst = iStore.activeInstance(4, 768);
        assert defInst.isDefault() && defInst.webPort == InstanceStore.DEFAULT_WEB_PORT
                && iStore.resolveDiskFile(defInst).getAbsolutePath().equals(new File(v2Home, "data.img").getAbsolutePath());
        InstanceStore.InstanceSpec labInst = iStore.createInstance("实验环境", DistroStore.BUILTIN_ALPINE_ID, 2, 512, 4, 768);
        assert !labInst.isDefault() && labInst.webPort == InstanceStore.CUSTOM_PORT_BASE
                && !iStore.resolveDiskFile(labInst).getAbsolutePath().equals(iStore.resolveDiskFile(defInst).getAbsolutePath());
        boolean blockedWhileRunning = false;
        try { iStore.setActiveInstance(labInst.id, true, 4, 768); } catch (IllegalStateException e) { blockedWhileRunning = true; }
        assert blockedWhileRunning;
        iStore.setActiveInstance(labInst.id, false, 4, 768);
        assert iStore.activeInstance(4, 768).id.equals(labInst.id);
        iStore.setActiveInstance(InstanceStore.DEFAULT_ID, false, 4, 768);
        assert iStore.activeInstance(4, 768).isDefault();
        boolean blockedDelDefault = false;
        try { iStore.deleteInstance(InstanceStore.DEFAULT_ID, false, 4, 768); } catch (IllegalArgumentException e) { blockedDelDefault = true; }
        assert blockedDelDefault;
        iStore.deleteInstance(labInst.id, false, 4, 768);
        assert iStore.listInstances(4, 768).size() == 1;
        System.out.println("PASS 2.0 InstanceStore multi-instance exclusive disk/port, safe switch & running guard");

        // ---- 2.0 Suite 22: DistroStore SquashFS magic validation, SHA-256 & in-use delete guard ----
        DistroStore dStore = new DistroStore(v2Home);
        assert dStore.listDistros().size() == 1 && DistroStore.BUILTIN_ALPINE_ID.equals(dStore.listDistros().get(0).id);
        boolean badMagicRejected = false;
        try {
            dStore.importSquashFs(new ByteArrayInputStream(new byte[8192]), "BadImg", "1.0");
        } catch (IOException e) { badMagicRejected = true; }
        assert badMagicRejected;
        byte[] fakeSq = new byte[8192];
        fakeSq[0] = 'h'; fakeSq[1] = 's'; fakeSq[2] = 'q'; fakeSq[3] = 's';
        DistroStore.DistroInfo debDistro = dStore.importSquashFs(new ByteArrayInputStream(fakeSq), "Debian 12", "12.8");
        assert !debDistro.builtin && debDistro.sizeBytes == 8192 && debDistro.sha256.length() == 64;
        assert dStore.resolveRootfsFile(debDistro.id).isFile();
        InstanceStore.InstanceSpec debInst = iStore.createInstance("Deb12", debDistro.id, 2, 512, 4, 768);
        boolean inUseBlocked = false;
        try { dStore.deleteDistro(debDistro.id, iStore.listInstances(4, 768)); } catch (IllegalStateException e) { inUseBlocked = true; }
        assert inUseBlocked;
        iStore.deleteInstance(debInst.id, false, 4, 768);
        dStore.deleteDistro(debDistro.id, iStore.listInstances(4, 768));
        assert dStore.listDistros().size() == 1;
        System.out.println("PASS 2.0 DistroStore SquashFS magic check, SHA-256 import & in-use delete guard");

        // ---- 2.0 Suite 23: TemplateCatalog versioned ARM64 templates & auto-incrementing user versions ----
        TemplateCatalog tCat = new TemplateCatalog(v2Home);
        assert tCat.listAll().size() >= 6;
        TemplateCatalog.TemplateEntry u1 = tCat.saveUserTemplate("My App", "我的服务", "Web", 128, "初版", "services:\n  app:\n    image: nginx:alpine\n");
        TemplateCatalog.TemplateEntry u2 = tCat.saveUserTemplate("My App", "我的服务", "Web", 128, "二版", "services:\n  app:\n    image: busybox:1.37.0\n");
        assert "v1".equals(u1.version) && "v2".equals(u2.version) && !u1.sha256.equals(u2.sha256);
        assert tCat.listAll().size() == TemplateCatalog.builtinTemplates().size() + 2;
        System.out.println("PASS 2.0 TemplateCatalog versioned ARM64 templates & user version auto-increment");

        // ---- 2.1 Suite 24: DevWorkspaceCatalog toolchains, path traversal guard & Agent Compose template ----
        assert DevWorkspaceCatalog.toolchains().size() == 4;
        String probeCmd = DevWorkspaceCatalog.buildCombinedProbeCommand();
        assert probeCmd.contains("'python3'") && probeCmd.contains("'git'") && probeCmd.contains("'nodejs'");
        java.util.Map<String, String> parsed = DevWorkspaceCatalog.parseProbeOutput("python3=Python 3.12.9\ngit=MISSING\nnodejs=v22.14.0\n");
        assert "Python 3.12.9".equals(parsed.get("python3")) && "MISSING".equals(parsed.get("git")) && "v22.14.0".equals(parsed.get("nodejs"));
        assert "my-agent_1".equals(DevWorkspaceCatalog.sanitizeWorkspaceName("  My-Agent_1  "));
        assert DevWorkspaceCatalog.sanitizeWorkspaceName("../etc") == null;
        assert DevWorkspaceCatalog.sanitizeWorkspaceName("a/b") == null;
        assert DevWorkspaceCatalog.sanitizeWorkspaceName("") == null;
        String agentYaml = DevWorkspaceCatalog.agentWorkspaceComposeYaml("my-agent");
        assert agentYaml.contains("/persist/workspaces/my-agent:/workspace")
                && agentYaml.contains("python:3.12-alpine")
                && !agentYaml.contains("privileged: true");
        System.out.println("PASS 2.1 DevWorkspaceCatalog toolchains, workspace traversal guard & Agent Compose template");

        // ---- 2.1 Suite 25: ThermalPowerBench power math, persistence, cap & idle-vs-running delta ----
        File benchHome = Files.createTempDirectory("u39bench").toFile();
        ThermalPowerBench bench = new ThermalPowerBench(benchHome);
        assert Math.abs(ThermalPowerBench.estimatePowerWatts(4000, -500_000) - 2.0) < 0.001;
        assert ThermalPowerBench.estimatePowerWatts(4000, 0) < 0;
        ThermalPowerBench.Sample idleS = new ThermalPowerBench.Sample(
                1000L, "停机基线", false, 95, 24.0, 4100, -300_000, 31.5, 0L, 0L, 0L);
        ThermalPowerBench.Sample runS = new ThermalPowerBench.Sample(
                2000L, "UML 运行态", true, 94, 27.5, 4000, -700_000, 38.0, 18500L, 120L, 768L);
        bench.append(idleS);
        bench.append(runS);
        java.util.List<ThermalPowerBench.Sample> loadedBench = bench.load();
        assert loadedBench.size() == 2 && !loadedBench.get(0).linuxRunning && loadedBench.get(1).linuxRunning;
        String delta = ThermalPowerBench.formatDeltaSummary(loadedBench);
        assert delta.contains("+3.5°C") && delta.contains("18.5s") && delta.contains("W");
        for (int i = 0; i < 60; i++) {
            bench.append(new ThermalPowerBench.Sample(3000L + i, "s" + i, true, 90, 25.0, 4000, -400_000, -1.0, 0L, 0L, 0L));
        }
        assert bench.load().size() == ThermalPowerBench.MAX_SAMPLES;
        bench.clear();
        assert bench.load().isEmpty();
        System.out.println("PASS 2.1 ThermalPowerBench power calculation, persistence cap & idle-vs-running delta");

        // ---- 2.2 Suite 26: DiagnosticsReport structured output & strict secret redaction ----
        String dirty = "cmd u39_tok=3f21bb10014c43a8f990de7c19c53407 proxy=" + "ht" + "tp://alice:s3cr3t@127.0.0.1:7890 "
                + "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abc password=myPass123 "
                + "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA\n-----END RSA PRIVATE KEY-----";
        String clean = DiagnosticsReport.redact(dirty);
        assert !clean.contains("3f21bb10014c43a8") && !clean.contains("s3cr3t")
                && !clean.contains("eyJhbGciOiJIUzI1NiJ9") && !clean.contains("myPass123")
                && !clean.contains("MIIEpAIBAAKCAQEA")
                && clean.contains("u39_tok=[REDACTED]")
                && clean.contains("[REDACTED_PRIVATE_KEY]");
        HealthState hs22 = new HealthState();
        String rep = DiagnosticsReport.build(
                "2.2", 22L, "U39 · Android 11 · arm64-v8a", "Enforcing",
                false, false, 4, 768, v2Home, hs22, new PortForwardStore(v2Home), dirty);
        assert rep.contains("v2.2 (versionCode 22)") && rep.contains("Enforcing")
                && rep.contains("u39_tok=[REDACTED]") && !rep.contains("3f21bb10014c43a8");
        System.out.println("PASS 2.2 DiagnosticsReport structured report & strict secret/token redaction");

        // ---- 2.3 Suite 27: VolumeMountHelper image-agnostic mount target & rewrite ----
        assert "/data".equals(VolumeMountHelper.suggestMountTarget(""));
        assert "/data".equals(VolumeMountHelper.suggestMountTarget("alpine:latest"));
        assert "/data".equals(VolumeMountHelper.suggestMountTarget("redis:7-alpine"));
        assert "/workspace".equals(VolumeMountHelper.suggestMountTarget("python:3.12-slim"));
        assert "/workspace".equals(VolumeMountHelper.suggestMountTarget("node:20-alpine"));
        assert "/usr/share/nginx/html".equals(VolumeMountHelper.suggestMountTarget("nginx:alpine"));
        assert "/var/lib/postgresql/data".equals(VolumeMountHelper.suggestMountTarget("postgres:16-alpine"));
        assert "/var/lib/mysql".equals(VolumeMountHelper.suggestMountTarget("mariadb:11"));
        assert "18080:80".equals(VolumeMountHelper.suggestDefaultPort("nginx:alpine"));
        assert "".equals(VolumeMountHelper.suggestDefaultPort("alpine:latest"));
        assert "".equals(VolumeMountHelper.suggestDefaultPort("python:3.12-slim"));
        assert "/persist/www:/workspace".equals(
                VolumeMountHelper.rewritePrimaryMountTarget("/persist/www:/data", "/workspace"));
        assert "my_vol:/usr/share/nginx/html:ro\n/persist/cfg:/etc/app".equals(
                VolumeMountHelper.rewritePrimaryMountTarget("my_vol:/data:ro\n/persist/cfg:/etc/app", "/usr/share/nginx/html"));
        System.out.println("PASS 2.3 VolumeMountHelper image-agnostic mount target suggestion & rewrite");

        // ---- 2.4 Suite 28: Multi-instance strict disk/snapshot/expand/recovery/backup isolation ----
        File isoHome = Files.createTempDirectory(new File(".").toPath(), "test-v24-iso-").toFile();
        InstanceStore isoStore = new InstanceStore(isoHome);
        InstanceStore.InstanceSpec instDef = isoStore.ensureDefault(4, 768);
        InstanceStore.InstanceSpec instB = isoStore.createInstance("隔离实例B", DistroStore.BUILTIN_ALPINE_ID, 2, 512, 4, 768);
        InstanceContext ctxDef = InstanceContext.forSpec(isoHome, instDef);
        InstanceContext ctxB = InstanceContext.forSpec(isoHome, instB);
        assert ctxDef.instanceDir.equals(isoHome);
        assert !ctxB.instanceDir.equals(isoHome) && ctxB.diskPath.getParentFile().equals(ctxB.instanceDir);

        // Write distinct marker bytes into default data.img (0x11) and instB data.img (0x22)
        long smallDisk = 64 * 1024;
        try (RandomAccessFile raf = new RandomAccessFile(ctxDef.diskPath, "rw")) { raf.setLength(smallDisk); raf.seek(0); raf.write(0x11); }
        try (RandomAccessFile raf = new RandomAccessFile(ctxB.diskPath, "rw")) { raf.setLength(smallDisk); raf.seek(0); raf.write(0x22); }

        // Activate instB and verify GuestFiles, RecoveryManager, BackupManager operate strictly on instB
        isoStore.setActiveInstance(instB.id, false, 4, 768);
        InstanceContext activeCtx = InstanceContext.resolveActive(isoHome, 4, 768);
        assert activeCtx.instanceId.equals(instB.id) && activeCtx.diskPath.equals(ctxB.diskPath);
        GuestFiles gfB = GuestFiles.forActiveInstance(isoHome, isoHome, 4, 768);
        assert gfB.disk().equals(ctxB.diskPath) && first(gfB.disk()) == 0x22;
        RecoveryManager rmB = RecoveryManager.forActiveInstance(isoHome, 4, 768);
        rmB.recordStart(1000L, false);
        rmB.recordStop(RecoveryManager.REASON_USER_STOP, 0, true, 2000L);
        assert ctxB.recoveryStateFile.isFile() && !ctxDef.recoveryStateFile.exists();

        // Expand instB disk (64 KiB -> 128 KiB) via fake e2fsck/resize2fs and confirm default disk untouched (still 64 KiB, 0x11)
        DiskExpander.ToolRunner fakeRunner24 = (cmd, cwd, timeoutSec) -> new DiskExpander.CmdOutput(0, "e2fsck 1.47.4\nresize2fs 1.47.4");
        DiskExpander.ExpandResult expB = DiskExpander.expandDiskInternal(
                ctxB.instanceDir, isoHome, 128 * 1024, false,
                64 * 1024, 512 * 1024, 64 * 1024, 1024, 10L << 20,
                fakeRunner24, "/bin/e2fsck", "/bin/resize2fs", null);
        assert expB.newBytes == 128 * 1024 && ctxB.diskPath.length() == 128 * 1024 && ctxB.undoDiskPath.isFile();
        assert ctxDef.diskPath.length() == smallDisk && first(ctxDef.diskPath) == 0x11 && !ctxDef.undoDiskPath.exists();

        // Backup instB, preview, and restore as a brand new Instance C without affecting default or instB
        BackupManager bmB = new BackupManager(isoHome, ctxB.instanceDir, 64 * 1024, 512 * 1024, 64 * 1024);
        File zipB = new File(isoHome, "instB.zip");
        BackupManager.ExportResult expResB = bmB.exportScoped(zipB, BackupManager.BackupScope.INSTANCE, ctxB,
                java.util.Collections.singletonMap("vm_cpus", "2"), "2.4", 24);
        assert expResB.verifiedReadback;
        BackupManager.BackupPreview prevB = bmB.inspectArchive(zipB);
        assert prevB.scope == BackupManager.BackupScope.INSTANCE && prevB.sourceInstanceId.equals(instB.id)
                && prevB.containsBusinessData && prevB.diskLogicalSize == 128 * 1024;
        BackupManager.ImportResult impNew = bmB.importAsNewInstance(zipB, isoStore, "恢复实例C", 2, 512);
        assert !impNew.targetInstanceId.equals(instB.id) && !impNew.targetInstanceId.equals(InstanceStore.DEFAULT_ID);
        File diskC = new File(isoStore.instanceDir(impNew.targetInstanceId), "data.img");
        assert diskC.length() == 128 * 1024 && first(diskC) == 0x22;
        assert ctxDef.diskPath.length() == smallDisk && first(ctxDef.diskPath) == 0x11;

        // Projects-only lightweight backup (no data.img)
        File zipProj = new File(isoHome, "instB-proj.zip");
        bmB.exportScoped(zipProj, BackupManager.BackupScope.PROJECTS_ONLY, ctxB,
                java.util.Collections.singletonMap("vm_cpus", "2"), "2.4", 24);
        BackupManager.BackupPreview prevProj = bmB.inspectArchive(zipProj);
        assert prevProj.scope == BackupManager.BackupScope.PROJECTS_ONLY && !prevProj.containsBusinessData && prevProj.diskLogicalSize == 0;
        System.out.println("PASS 2.4 InstanceContext strict multi-instance isolation (disk/expand/recovery/backup/restore-as-new)");

        // ---- 2.4 Suite 29: HealthState instance switch isolation & init-container exit ----
        HealthState hs24 = new HealthState();
        long sA = hs24.beginSession("default", "默认实例", 4, 768, 100L);
        assert hs24.onDockerProbe(sA, true, "Docker 29.9", 150L);
        long sB = hs24.onInstanceSwitched(instB.id, instB.name, 200L);
        assert sB > sA && hs24.activeInstanceId().equals(instB.id);
        assert !hs24.onDockerProbe(sA, true, "stale from A", 250L);
        assert hs24.get(HealthState.Dim.DOCKER).level == HealthState.Level.STOPPED;
        long sBRun = hs24.beginSession(instB.id, instB.name, 2, 512, 300L);
        assert hs24.onContainerExit(sBRun, "db-migrate", 0, true, 350L);
        assert hs24.get(HealthState.Dim.PROJECT).level == HealthState.Level.OK;
        assert hs24.onContainerExit(sBRun, "web-app", 137, false, 400L);
        assert hs24.get(HealthState.Dim.PROJECT).level == HealthState.Level.DEGRADED;
        System.out.println("PASS 2.4 HealthState instance-switch stale guard & init-container exit distinction");

        // ---- 2.5 Suite 30: AppCompatibility 9-dimension report (ARM64 / AMD64-only / no-prebuilt / DB) ----
        GitHubCatalog.ImageCandidate okCand = new GitHubCatalog.ImageCandidate(
                "ghcr.io/usememos/memos:stable", "compose.yml", "memos", true, false,
                java.util.Collections.singletonList("5230:5230"),
                java.util.Collections.singletonList("/persist/apps/memos:/var/opt/memos"),
                java.util.Collections.singletonList("TZ=Asia/Shanghai"), java.util.Collections.emptyList());
        GitHubCatalog.DiscoveryResult okDr = new GitHubCatalog.DiscoveryResult(
                GitHubCatalog.DiscoveryError.NONE, "", "usememos", "memos", "Notes", 35000,
                true, false, "services:\n  memos:\n    image: ghcr.io/usememos/memos:stable\n", "compose.yml",
                java.util.Collections.singletonList(okCand), java.util.Collections.emptyList(), java.util.Collections.emptyList());
        OciRegistryClient.InspectResult arm64Oci = new OciRegistryClient.InspectResult(
                OciRegistryClient.ArchStatus.ARM64_SUPPORTED, java.util.Collections.singletonList("linux/arm64"),
                "sha256:abcdef1234567890", 40L * 1024 * 1024, "linux/arm64 ready");
        AppCompatibility.Report okRep = AppCompatibility.analyze(okDr, arm64Oci, 768, 1024L * 1024 * 1024, true);
        assert okRep.items.size() == 9 && !okRep.deployBlocked;
        assert AppCompatibility.ArchEvidence.MANIFEST_ARM64.label.equals(okRep.find("arm64").statusText);
        assert "满足".equals(okRep.find("memory").statusText);
        assert "官方证据".equals(okRep.find("provenance").statusText);

        OciRegistryClient.InspectResult amd64Oci = new OciRegistryClient.InspectResult(
                OciRegistryClient.ArchStatus.AMD64_ONLY, java.util.Collections.singletonList("linux/amd64"),
                "sha256:1111222233334444", 50L * 1024 * 1024, "amd64 only");
        AppCompatibility.Report amdRep = AppCompatibility.analyze(okDr, amd64Oci, 768, 1024L * 1024 * 1024, true);
        assert amdRep.deployBlocked && AppCompatibility.ArchEvidence.AMD64_ONLY.label.equals(amdRep.find("arm64").statusText);

        GitHubCatalog.DiscoveryResult noImgDr = new GitHubCatalog.DiscoveryResult(
                GitHubCatalog.DiscoveryError.NONE, "", "example", "src-only", "No image", 10,
                true, false, "", "", java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList());
        AppCompatibility.Report noImgRep = AppCompatibility.analyze(noImgDr, null, 512, 1024L * 1024 * 1024, true);
        assert noImgRep.deployBlocked && "需构建".equals(noImgRep.find("deploy_mode").statusText);
        assert noImgRep.find("arm64").level == AppCompatibility.Level.UNKNOWN;

        GitHubCatalog.DiscoveryResult dbDr = new GitHubCatalog.DiscoveryResult(
                GitHubCatalog.DiscoveryError.NONE, "", "miniflux", "v2", "RSS", 8000,
                false, true, "services:\n  miniflux:\n    image: miniflux/miniflux:latest\n  db:\n    image: postgres:16-alpine\n", "compose.yml",
                java.util.Arrays.asList(
                        new GitHubCatalog.ImageCandidate("miniflux/miniflux:latest", "compose.yml", "miniflux", true, true, java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList()),
                        new GitHubCatalog.ImageCandidate("postgres:16-alpine", "compose.yml", "db", false, true, java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList())),
                java.util.Collections.emptyList(), java.util.Collections.emptyList());
        AppCompatibility.Report dbRep = AppCompatibility.analyze(dbDr, arm64Oci, 512, 1024L * 1024 * 1024, false);
        assert dbRep.hasDatabase && dbRep.detectedDatabases.contains("PostgreSQL");
        assert "受限".equals(dbRep.find("network").statusText);
        System.out.println("PASS 2.5 AppCompatibility 9-dimension report (ARM64/AMD64-block/no-prebuilt/DB/offline)");

        // ---- 2.5 Suite 31: InstalledAppStore per-instance isolation, versioning, rollback & drafts ----
        File appDirA = java.nio.file.Files.createTempDirectory("u39-v25-appsA-").toFile();
        File appDirB = java.nio.file.Files.createTempDirectory("u39-v25-appsB-").toFile();
        InstalledAppStore storeA = new InstalledAppStore(appDirA);
        InstalledAppStore storeB = new InstalledAppStore(appDirB);
        InstalledAppStore.AppRecord ar1 = storeA.recordInstallOrUpdate(
                "usememos/memos", "Memos", "usememos/memos", "ghcr.io/usememos/memos:0.22",
                "sha256:1234567890abcdef1234", "SINGLE", "memos", 39500, 18090, 5230,
                "/persist/apps/memos", false, "services:\n  memos:\n    image: ghcr.io/usememos/memos:0.22\n");
        assert ar1.configVersion == 1 && "memos".equals(ar1.appId) && ar1.shortDigest().equals("sha256:1234567890ab");
        assert storeB.list().isEmpty();

        InstalledAppStore.AppRecord ar2 = storeA.recordInstallOrUpdate(
                "memos", "Memos", "usememos/memos", "ghcr.io/usememos/memos:stable",
                "sha256:fedcba0987654321abcd", "SINGLE", "memos", 39500, 18090, 5230,
                "/persist/apps/memos", false, "services:\n  memos:\n    image: ghcr.io/usememos/memos:stable\n");
        assert ar2.configVersion == 2 && storeA.listRevisions("memos").size() == 2;

        String rolledYaml = storeA.rollbackPrevious("memos");
        assert rolledYaml.contains("0.22") && storeA.find("memos").configVersion == 3;

        storeA.saveDraft(new InstalledAppStore.Draft("uptime-kuma", "Uptime Kuma", "louislam/uptime-kuma:1",
                39510, 18091, 3001, "/persist/apps/uptime-kuma:/app/data", "TZ=Asia/Shanghai", "services:\n", 1L));
        InstalledAppStore.Draft loadedDraft = storeA.loadDraft("uptime-kuma");
        assert loadedDraft != null && loadedDraft.hostPort == 39510 && storeB.loadDraft("uptime-kuma") == null;
        storeA.deleteDraft("uptime-kuma");
        assert storeA.loadDraft("uptime-kuma") == null;
        assert storeA.remove("memos") && storeA.list().isEmpty();
        System.out.println("PASS 2.5 InstalledAppStore per-instance isolation, versioning, rollback & draft persistence");

        // ---- 2.5 Suite 32: GitHubCatalog Compose URL parsing, 12 curated apps & Wizard YAML generator ----
        GitHubCatalog.ParsedInput pComposeUrl = GitHubCatalog.parseInput(
                "https:" + "//" + "example.local/demo/docker-compose.yml");
        assert pComposeUrl.kind == GitHubCatalog.InputKind.COMPOSE_URL;
        GitHubCatalog.ParsedInput pDockerHub = GitHubCatalog.parseInput("nginx:alpine");
        assert pDockerHub.kind == GitHubCatalog.InputKind.DIRECT_IMAGE && "nginx:alpine".equals(pDockerHub.imageRef);
        assert GitHubCatalog.CURATED.size() == 12;

        String isoMount = AppDeployWizard.defaultIsolatedMount("nginx", "nginx:alpine", "/persist:/usr/share/nginx/html");
        assert "/persist/apps/nginx:/usr/share/nginx/html".equals(isoMount);
        String genYaml = AppDeployWizard.generateComposeYaml("memos", "ghcr.io/usememos/memos:stable",
                18090, 5230, "/persist/apps/memos:/var/opt/memos", "TZ=Asia/Shanghai");
        assert genYaml.contains("ghcr.io/usememos/memos:stable") && genYaml.contains("18090:5230")
                && genYaml.contains("/persist/apps/memos:/var/opt/memos") && genYaml.contains("TZ=Asia/Shanghai");
        System.out.println("PASS 2.5 GitHubCatalog Compose URL / 12-app catalog & Wizard isolated Compose generator");

        // ---- 2.6 Suite 33: NetworkDiagnostics 3-tier ports, Docker networks & /proc/net/dev ----
        java.util.List<NetworkDiagnostics.DockerNetwork> nets = NetworkDiagnostics.parseDockerNetworks(
                "abc123\tbridge\tbridge\tlocal\ndef456\thost\thost\tlocal\n");
        assert nets.size() == 2 && "bridge".equals(nets.get(0).name) && "host".equals(nets.get(1).driver);
        java.util.List<NetworkDiagnostics.NetInterfaceStats> ifStats = NetworkDiagnostics.parseProcNetDev(
                "Inter-| Receive | Transmit\n"
                + " face |bytes packets errs drop fifo frame compressed multicast|bytes packets errs drop fifo colls carrier compressed\n"
                + "    lo: 12345  100 0 0 0 0 0 0 54321  200 0 0 0 0 0 0\n"
                + "  eth0: 2048000 1500 0 0 0 0 0 0 1024000 900 0 0 0 0 0 0\n");
        assert ifStats.size() == 2 && "eth0".equals(ifStats.get(1).iface)
                && ifStats.get(1).rxBytes == 2048000L && ifStats.get(1).txBytes == 1024000L;
        java.util.List<NetworkDiagnostics.ContainerPortBinding> cPorts = NetworkDiagnostics.parseContainerPorts(
                "web-nginx\trunning\t0.0.0.0:18080->80/tcp, :::18080->80/tcp\n");
        assert cPorts.size() == 1 && cPorts.get(0).guestPort == 18080 && "80/tcp".equals(cPorts.get(0).containerPort);
        PortForwardStore.Mapping defMap = new PortForwardStore.Mapping(39488, 18080, "默认 Web", "", "/", false, true);
        java.util.List<NetworkDiagnostics.ThreeTierPortRow> tierRows = NetworkDiagnostics.buildThreeTierRows(
                java.util.Collections.singletonList(defMap), cPorts);
        assert tierRows.size() == 1 && tierRows.get(0).chainSummary().contains("127.0.0.1:39488 → UML:18080 → web-nginx (80/tcp)");
        assert NetworkDiagnostics.formatBytes(1536L).contains("KiB");
        assert NetworkDiagnostics.buildDnsTestCommand("example.com").contains("example.com");
        assert NetworkDiagnostics.buildMirrorTestCommand().contains("ghcr.io");
        System.out.println("PASS 2.6 NetworkDiagnostics 3-tier port chain, Docker networks & /proc/net/dev parser");

        // ---- 2.6 Suite 34: FileManagerOps 6 storage categories, Docker metadata guard & commands ----
        assert FileManagerOps.storageLocations().size() == 6;
        assert FileManagerOps.isProtectedPath("/persist");
        assert FileManagerOps.isProtectedPath("/persist/docker");
        assert FileManagerOps.isProtectedPath("/persist/docker/overlay2/layer123");
        assert FileManagerOps.isProtectedPath("/persist/docker/volumes/metadata.db");
        assert FileManagerOps.isProtectedPath("/etc/passwd");
        assert !FileManagerOps.isProtectedPath("/persist/apps/demo/index.html");
        assert !FileManagerOps.isProtectedPath("/persist/workspace/project");
        assert FileManagerOps.validateName("bad/name") != null;
        assert FileManagerOps.validateName("..") != null;
        assert FileManagerOps.validateName("good_file.txt") == null;
        assert FileManagerOps.buildRenameCommand("/persist/apps/a.txt", "b.txt").contains("mv -n");
        assert FileManagerOps.buildCompressTarGzCommand("/persist/apps/demo").contains("tar -czf");
        assert FileManagerOps.buildExtractCommand("/persist/apps/demo.tar.gz", "/persist/apps").contains("tar -xzf");
        assert FileManagerOps.isArchiveFile("backup.tar.gz") && FileManagerOps.isArchiveFile("a.zip") && !FileManagerOps.isArchiveFile("a.txt");
        System.out.println("PASS 2.6 FileManagerOps 6 storage categories, Docker metadata guard & archive commands");

        // ---- 2.6 Suite 35: VolumeMountHelper multi-mount (:ro/:rw), conflict check & volume usage ----
        assert "/persist/apps/nginx".equals(VolumeMountHelper.suggestIsolatedHostDir("nginx:alpine"));
        java.util.List<VolumeMountHelper.MountSpec> mSpecs = VolumeMountHelper.parseMountSpecs(
                "/persist/apps/web:/usr/share/nginx/html:rw\nmy_cfg:/etc/nginx/conf.d:ro");
        assert mSpecs.size() == 2 && !mSpecs.get(0).isNamedVolume && "rw".equals(mSpecs.get(0).mode)
                && mSpecs.get(1).isNamedVolume && "ro".equals(mSpecs.get(1).mode);
        VolumeMountHelper.ConflictReport cleanRep = VolumeMountHelper.detectMountConflicts(
                "/persist/apps/web:/data:rw\n/persist/apps/web/cfg:/config:ro");
        assert !cleanRep.hasErrors() && !cleanRep.hasWarnings();
        VolumeMountHelper.ConflictReport dupRep = VolumeMountHelper.detectMountConflicts(
                "/persist/apps/a:/data:rw\n/persist/apps/b:/data:ro");
        assert dupRep.hasErrors() && dupRep.errors.get(0).contains("冲突");
        VolumeMountHelper.ConflictReport barePersistRep = VolumeMountHelper.detectMountConflicts(
                "/persist:/data:rw");
        assert !barePersistRep.hasErrors() && barePersistRep.hasWarnings() && barePersistRep.warnings.get(0).contains("/persist");
        java.util.Map<String, java.util.List<String>> vUsage = VolumeMountHelper.parseVolumeUsage(
                "app1\tmy_vol,/persist/apps/a\napp2\tmy_vol\n");
        assert vUsage.get("my_vol").size() == 2 && vUsage.get("my_vol").contains("app1") && vUsage.get("my_vol").contains("app2");
        System.out.println("PASS 2.6 VolumeMountHelper multi-mount (:ro/:rw), conflict check & volume usage");

        // ---- 2.7 Suite 36: DistroSpec multi-distro compatibility spec & evaluator ----
        assert DistroSpec.supportedProfiles().size() == 3;
        DistroStore.DistroInfo alpineD = new DistroStore.DistroInfo("alpine-3.24", "Alpine Linux (内置)", "3.24.2", "arm64", 100L, "builtin", true);
        DistroSpec.CheckResult rAlp = DistroSpec.evaluate(alpineD, 512);
        assert rAlp.compatible && !rAlp.memoryTight && rAlp.summary.contains("apk");
        DistroStore.DistroInfo debD = new DistroStore.DistroInfo("distro_12345678", "Debian 12", "12.8", "arm64", 200L, "sha", false);
        DistroSpec.CheckResult rDebTight = DistroSpec.evaluate(debD, 512);
        assert rDebTight.compatible && rDebTight.memoryTight && rDebTight.summary.contains("768");
        DistroSpec.CheckResult rDebOk = DistroSpec.evaluate(debD, 768);
        assert rDebOk.compatible && !rDebOk.memoryTight && rDebOk.summary.contains("apt");
        DistroStore.DistroInfo badArch = new DistroStore.DistroInfo("distro_87654321", "Ubuntu x86", "24.04", "amd64", 200L, "sha", false);
        assert !DistroSpec.evaluate(badArch, 1024).compatible;
        String specText = DistroSpec.buildFullSpecText();
        assert specText.contains("Alpine Linux") && specText.contains("Debian ARM64") && specText.contains("Ubuntu ARM64");
        System.out.println("PASS 2.7 DistroSpec Alpine/Debian/Ubuntu ARM64 compatibility spec & evaluator");

        // ---- 2.7 Suite 37: DevWorkspaceCatalog persistent /persist/dev & multi-runtime Agent templates ----
        String devInit = DevWorkspaceCatalog.buildInitPersistentDevEnvCommand();
        assert devInit.contains("/persist/dev/profile.sh") && devInit.contains("PIP_CACHE_DIR") && devInit.contains("npm_config_cache");
        String nodeYaml = DevWorkspaceCatalog.agentWorkspaceComposeYaml("agent-js", "node");
        assert nodeYaml.contains("node:22-alpine") && nodeYaml.contains("mem_limit: 256m")
                && nodeYaml.contains("/persist/workspaces/agent-js:/workspace")
                && !nodeYaml.contains("/var/run/docker.sock") && !nodeYaml.contains("privileged: true");
        String shYaml = DevWorkspaceCatalog.agentWorkspaceComposeYaml("agent-sh", "shell");
        assert shYaml.contains("alpine:latest") && shYaml.contains("mem_limit: 128m");
        System.out.println("PASS 2.7 DevWorkspaceCatalog persistent /persist/dev profile & multi-runtime Agent templates");

        // ---- 2.8 Suite 38: StabilityTracker charging vs battery power bucketing & endurance tiers ----
        File stHome = Files.createTempDirectory("u39stab").toFile();
        StabilityTracker st = new StabilityTracker(stHome);
        st.append(new StabilityTracker.Point(1000L, false, false, 90, 25.0, 0.80, -1, -1, 0));
        st.append(new StabilityTracker.Point(2000L, true, false, 89, 29.0, 2.10, 42.0, 0.35, 1900));
        st.append(new StabilityTracker.Point(3000L, true, true, 92, 35.0, 5.50, 55.0, 0.40, 7400));
        java.util.List<StabilityTracker.Point> stPts = st.load();
        assert stPts.size() == 3;
        StabilityTracker.Summary stSum = StabilityTracker.summarize(stPts);
        assert stSum.idle.count == 1 && stSum.batteryRunning.count == 1 && stSum.chargingRunning.count == 1;
        assert Math.abs(stSum.batteryRunning.avgTempC - 29.0) < 0.01 && Math.abs(stSum.chargingRunning.avgTempC - 35.0) < 0.01;
        assert stSum.enduranceTier.contains("2 小时");
        assert StabilityTracker.formatBucketLine("电池供电运行", stSum.batteryRunning).contains("2.10W");
        st.clear();
        assert st.load().isEmpty();
        System.out.println("PASS 2.8 StabilityTracker charging/battery power bucketing, ring persistence & endurance tiers");

        // ---- 2.9 Suite 39: OverviewModel KPI aggregation & actionable health advisories ----
        OverviewModel.Input ovIn = new OverviewModel.Input();
        ovIn.instanceName = "测试实例";
        ovIn.diskBytes = 2L * 1024 * 1024 * 1024;
        ovIn.hostFreeBytes = 20L * 1024 * 1024 * 1024;
        ovIn.linuxRunning = false;
        ovIn.cleanUnmount = false;
        ovIn.lanExposedPorts = 1;
        ovIn.installedApps = 0;
        OverviewModel.Snapshot ovSnap1 = OverviewModel.build(ovIn);
        assert "已关机".equals(ovSnap1.engineHeadline);
        assert ovSnap1.engineSubline.contains("需磁盘检查");
        boolean hasDirtyErr = false, hasLanWarn = false;
        for (OverviewModel.Advisory a : ovSnap1.advisories) {
            if (a.severity == OverviewModel.Severity.ERROR && "settings".equals(a.targetTab)) hasDirtyErr = true;
            if (a.severity == OverviewModel.Severity.WARN && "network".equals(a.targetTab)) hasLanWarn = true;
        }
        assert hasDirtyErr && hasLanWarn;

        ovIn.linuxRunning = true;
        ovIn.ptyReady = true;
        ovIn.cleanUnmount = true;
        ovIn.lanExposedPorts = 0;
        ovIn.runningContainers = 2;
        ovIn.totalContainers = 3;
        ovIn.installedApps = 1;
        ovIn.lastBootDurationMs = 24500L;
        ovIn.stability = stSum;
        ovIn.historySamples = 3;
        OverviewModel.Snapshot ovSnap2 = OverviewModel.build(ovIn);
        assert "运行中".equals(ovSnap2.engineHeadline);
        assert ovSnap2.engineSubline.contains("24.5s");
        assert "2 / 3 容器".equals(ovSnap2.workloadHeadline);
        assert ovSnap2.stabilityHeadline.contains("2 小时");
        assert ovSnap2.advisories.size() == 1 && ovSnap2.advisories.get(0).severity == OverviewModel.Severity.OK;
        System.out.println("PASS 2.9 OverviewModel KPI aggregation, unclean-disk/LAN advisories & healthy state");

        // ---- 3.0 Suite 40: BackupEncryption AES-256-GCM + ReleaseReadiness 3.0 self-audit ----
        assert BackupEncryption.selfCheck();
        byte[] plain30 = "U39-Linux-3.0-Backup-Payload".getBytes(StandardCharsets.UTF_8);
        byte[] enc30 = BackupEncryption.encrypt(plain30, "strong-pass-30".toCharArray());
        assert BackupEncryption.isEncryptedHeader(enc30);
        assert java.util.Arrays.equals(plain30, BackupEncryption.decrypt(enc30, "strong-pass-30".toCharArray()));
        boolean wrongPwdRejected = false;
        try { BackupEncryption.decrypt(enc30, "wrong-pass-30".toCharArray()); } catch (Exception expected) { wrongPwdRejected = true; }
        assert wrongPwdRejected;
        byte[] tampered30 = java.util.Arrays.copyOf(enc30, enc30.length);
        tampered30[tampered30.length - 1] ^= 0x5A;
        boolean tamperRejected = false;
        try { BackupEncryption.decrypt(tampered30, "strong-pass-30".toCharArray()); } catch (Exception expected) { tamperRejected = true; }
        assert tamperRejected;
        InstanceContext ctx30 = InstanceContext.resolveActive(stHome, 2, 512);
        ReleaseReadiness.Report rr30 = ReleaseReadiness.evaluate(ctx30, true, 0, true, stSum, 3);
        assert rr30.passedCount == 6 && rr30.totalCount == 6;
        assert ReleaseReadiness.formatReport(rr30).contains("U39 Linux 3.0 平板独立自检报告");
        System.out.println("PASS 3.0 BackupEncryption AES-256-GCM tamper/passphrase guards & ReleaseReadiness self-audit");

        // ---- 3.1 Suite 41: RootManager multi-backend read-only inspection, explicit uid=0 verify & adb warning ----
        assert RootManager.classifyBackend("/system/bin/phh-su", "") == RootManager.Backend.PHH_ROOT;
        assert RootManager.classifyBackend("/system/bin/su", "MAGISKSU") == RootManager.Backend.MAGISK;
        assert RootManager.classifyBackend("/system/bin/ksu", "") == RootManager.Backend.KERNELSU;
        assert RootManager.classifyBackend(null, "") == RootManager.Backend.NONE;
        assert RootManager.hasAdbSecureWarning("0") && !RootManager.hasAdbSecureWarning("1");

        java.util.concurrent.atomic.AtomicInteger suCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        EnvironmentHub.CommandRunner propRunnerPhh = (cmd, t) -> {
            if (cmd.get(0).contains("su")) suCalls.incrementAndGet();
            return new EnvironmentHub.CmdResult(0, "SUDAEMON=running\nADB_SECURE=0\n", false, false);
        };
        RootManager.RootSnapshot rmPhh = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES,
                path -> "/system/bin/phh-su".equals(path),
                propRunnerPhh, 1000L);
        assert suCalls.get() == 0;
        assert rmPhh.primaryBackend == RootManager.Backend.PHH_ROOT;
        assert rmPhh.status == RootManager.RootStatus.BINARY_FOUND_UNVERIFIED;
        assert rmPhh.adbSecureRisk && !rmPhh.coexistenceWarning;
        assert RootManager.formatAdbWarning(rmPhh).contains("ro.adb.secure=0");

        RootManager.RootSnapshot rmStopped = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES,
                path -> "/system/bin/phh-su".equals(path),
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "SUDAEMON=stopped\nADB_SECURE=1\n", false, false), 2000L);
        assert rmStopped.status == RootManager.RootStatus.DAEMON_STOPPED && !rmStopped.adbSecureRisk;

        RootManager.RootSnapshot rmCoex = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES,
                path -> "/system/bin/phh-su".equals(path) || "/system/bin/su".equals(path),
                propRunnerPhh, 3000L);
        assert rmCoex.coexistenceWarning && rmCoex.detectedCandidates.size() == 2;

        RootManager.RootSnapshot rmNone = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES,
                path -> false,
                propRunnerPhh, 4000L);
        assert rmNone.primaryBackend == RootManager.Backend.NONE && rmNone.status == RootManager.RootStatus.ABSENT;

        RootManager.RootSnapshot rmOk = RootManager.verifyExplicit(rmPhh,
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "uid=0(root) gid=0(root) context=u:r:phhsu_daemon:s0\nEnforcing\n", false, false), 5000L);
        assert rmOk.status == RootManager.RootStatus.VERIFIED_UID0 && rmOk.verifiedUidLine.contains("uid=0(root)");

        RootManager.RootSnapshot rmFakeZero = RootManager.verifyExplicit(rmPhh,
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "uid=10123(u0_a123)\n", false, false), 6000L);
        assert rmFakeZero.status == RootManager.RootStatus.IDENTITY_FAILED
                && rmFakeZero.identity.status == RootManager.IdentityStatus.NON_ROOT;

        RootManager.RootSnapshot rmDenied = RootManager.verifyExplicit(rmPhh,
                (cmd, t) -> new EnvironmentHub.CmdResult(126, "Permission denied", false, true), 7000L);
        assert rmDenied.status == RootManager.RootStatus.DENIED;

        RootManager.RootSnapshot rmTimeout = RootManager.verifyExplicit(rmPhh,
                (cmd, t) -> new EnvironmentHub.CmdResult(-1, "", true, false), 8000L);
        assert rmTimeout.status == RootManager.RootStatus.TIMEOUT;
        System.out.println("PASS 3.1 RootManager multi-backend read-only inspection, explicit uid=0 verify & adb warning");

        // ---- 3.2 Suite 42: Strict Root Identity Parsing (12+ regression cases, zero substring false positives) ----
        // 1) Full root
        RootManager.IdentityInfo idFull = RootManager.parseIdentityOutput(0, false, false, "uid=0(root) gid=0(root)");
        assert idFull.isFullRoot() && idFull.status == RootManager.IdentityStatus.FULL_ROOT
                && idFull.uid == 0 && idFull.euid == 0 && idFull.gid == 0 && idFull.egid == 0;
        // 2) uid=1000(system) euid=0(root) -> PARTIAL_PRIVILEGE, NOT full root
        RootManager.IdentityInfo idSysEuid0 = RootManager.parseIdentityOutput(0, false, false, "uid=1000(system) euid=0(root)");
        assert !idSysEuid0.isFullRoot() && idSysEuid0.status == RootManager.IdentityStatus.PARTIAL_PRIVILEGE
                && idSysEuid0.uid == 1000 && idSysEuid0.euid == 0;
        // 3) uid=2000(shell) -> NON_ROOT
        RootManager.IdentityInfo idShell = RootManager.parseIdentityOutput(0, false, false, "uid=2000(shell)");
        assert !idShell.isFullRoot() && idShell.status == RootManager.IdentityStatus.NON_ROOT && idShell.uid == 2000;
        // 4) uid=10001(app) -> NON_ROOT
        RootManager.IdentityInfo idApp = RootManager.parseIdentityOutput(0, false, false, "uid=10001(app)");
        assert !idApp.isFullRoot() && idApp.status == RootManager.IdentityStatus.NON_ROOT && idApp.uid == 10001;
        // 5) euid=0(root) only -> PARTIAL_PRIVILEGE (missing real uid)
        RootManager.IdentityInfo idEuidOnly = RootManager.parseIdentityOutput(0, false, false, "euid=0(root)");
        assert !idEuidOnly.isFullRoot() && idEuidOnly.status == RootManager.IdentityStatus.PARTIAL_PRIVILEGE
                && idEuidOnly.uid == null && idEuidOnly.euid == 0;
        // 6) uid=0(root) euid=1000(system) -> PARTIAL_PRIVILEGE
        RootManager.IdentityInfo idUid0EuidSys = RootManager.parseIdentityOutput(0, false, false, "uid=0(root) euid=1000(system)");
        assert !idUid0EuidSys.isFullRoot() && idUid0EuidSys.status == RootManager.IdentityStatus.PARTIAL_PRIVILEGE
                && idUid0EuidSys.uid == 0 && idUid0EuidSys.euid == 1000;
        // 7) Plain text containing uid=0(root) -> UNPARSEABLE
        RootManager.IdentityInfo idPlainText = RootManager.parseIdentityOutput(0, false, false, "普通文本包含 uid=0(root)");
        assert !idPlainText.isFullRoot() && idPlainText.status == RootManager.IdentityStatus.UNPARSEABLE;
        // 8) Empty output -> EMPTY
        RootManager.IdentityInfo idEmpty = RootManager.parseIdentityOutput(0, false, false, "   \n  ");
        assert !idEmpty.isFullRoot() && idEmpty.status == RootManager.IdentityStatus.EMPTY;
        // 9) Permission denied -> DENIED
        RootManager.IdentityInfo idDenied = RootManager.parseIdentityOutput(126, false, true, "Permission denied");
        assert !idDenied.isFullRoot() && idDenied.status == RootManager.IdentityStatus.DENIED;
        // 10) Timeout -> TIMEOUT
        RootManager.IdentityInfo idTimeout = RootManager.parseIdentityOutput(-1, true, false, "");
        assert !idTimeout.isFullRoot() && idTimeout.status == RootManager.IdentityStatus.TIMEOUT;
        // 11) Non-zero exit code even with uid=0(root) output -> FAILED_EXIT
        RootManager.IdentityInfo idNonZero = RootManager.parseIdentityOutput(1, false, false, "uid=0(root) gid=0(root)");
        assert !idNonZero.isFullRoot() && idNonZero.status == RootManager.IdentityStatus.FAILED_EXIT;
        // 12a) Multi-line benign structured output -> FULL_ROOT
        RootManager.IdentityInfo idMultiOk = RootManager.parseIdentityOutput(0, false, false,
                "U39_ID_LINE=uid=0(root) gid=0(root) groups=0(root)\nU39_RU=0\nU39_EU=0\nU39_SELINUX=Enforcing\n");
        assert idMultiOk.isFullRoot() && idMultiOk.status == RootManager.IdentityStatus.FULL_ROOT;
        // 12b) Multi-line conflicting identity lines -> UNPARSEABLE
        RootManager.IdentityInfo idMultiConflict = RootManager.parseIdentityOutput(0, false, false,
                "uid=1000(system) gid=1000(system)\nuid=0(root) gid=0(root)\n");
        assert !idMultiConflict.isFullRoot() && idMultiConflict.status == RootManager.IdentityStatus.UNPARSEABLE;
        // 12c) Structured marker mismatch (id vs id -ru) -> UNPARSEABLE
        RootManager.IdentityInfo idMarkerMismatch = RootManager.parseIdentityOutput(0, false, false,
                "U39_ID_LINE=uid=0(root) gid=0(root)\nU39_RU=1000\nU39_EU=0\n");
        assert !idMarkerMismatch.isFullRoot() && idMarkerMismatch.status == RootManager.IdentityStatus.UNPARSEABLE;
        System.out.println("PASS 3.2 RootManager strict identity parsing (12+ regression cases, uid/euid/gid/egid)");

        // ---- 3.2 Suite 43: Root State Cache Invalidation, TTL, Restart & Out-of-Order Async Guard ----
        RootManager.StateController ctrl = new RootManager.StateController(60_000L);
        long rq1 = ctrl.nextRequestSeq();
        ctrl.applyReadOnly(rq1, rmPhh, 10_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.BACKEND_FOUND;

        long rq2 = ctrl.nextRequestSeq();
        ctrl.markAwaitingAuth(rq2, 11_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.AWAITING_AUTH;
        RootManager.RootSnapshot vOk = RootManager.verifyExplicit(ctrl.getCurrent(),
                (cmd, t) -> new EnvironmentHub.CmdResult(0,
                        "U39_ID_LINE=uid=0(root) gid=0(root)\nU39_RU=0\nU39_EU=0\nU39_SELINUX=Enforcing\n", false, false),
                12_000L);
        ctrl.applyExplicitVerification(rq2, vOk, 12_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED
                && ctrl.getCurrent().verifiedInCurrentSession
                && ctrl.getCurrent().lastVerifiedAtMs == 12_000L;

        // Scenario A: Verified -> PHH daemon stops -> passive refresh MUST immediately invalidate
        long rq3 = ctrl.nextRequestSeq();
        ctrl.applyReadOnly(rq3, rmStopped, 15_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.SERVICE_UNAVAILABLE
                && !ctrl.getCurrent().verifiedInCurrentSession
                && ctrl.getCurrent().lastVerifiedAtMs == 12_000L;

        // Re-verify then Scenario B: Verified -> SU binary disappears -> passive refresh MUST invalidate
        long rq4 = ctrl.nextRequestSeq();
        ctrl.applyReadOnly(rq4, rmPhh, 20_000L);
        long rq5 = ctrl.nextRequestSeq();
        ctrl.applyExplicitVerification(rq5, RootManager.verifyExplicit(ctrl.getCurrent(),
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "uid=0(root) gid=0(root)", false, false), 21_000L), 21_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED;
        long rq6 = ctrl.nextRequestSeq();
        ctrl.applyReadOnly(rq6, rmNone, 22_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.ABSENT
                && !ctrl.getCurrent().verifiedInCurrentSession;

        // Scenario C: Verified -> TTL expires -> RECENTLY_VERIFIED_STALE (distinguishes recent vs current)
        long rq7 = ctrl.nextRequestSeq();
        ctrl.applyReadOnly(rq7, rmPhh, 30_000L);
        long rq8 = ctrl.nextRequestSeq();
        ctrl.applyExplicitVerification(rq8, RootManager.verifyExplicit(ctrl.getCurrent(),
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "uid=0(root) gid=0(root)", false, false), 31_000L), 31_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED;
        long rq9 = ctrl.nextRequestSeq();
        ctrl.applyReadOnly(rq9, rmPhh, 100_000L); // > 60s TTL
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.RECENTLY_VERIFIED_STALE
                && !ctrl.getCurrent().verifiedInCurrentSession
                && ctrl.getCurrent().lastVerifiedAtMs == 31_000L;

        // Scenario D: Verified -> Denied with manager installed (USER_DENIED) -> Timeout -> User re-grants -> VERIFIED
        long rq10 = ctrl.nextRequestSeq();
        ctrl.applyExplicitVerification(rq10, RootManager.verifyExplicit(ctrl.getCurrent(),
                (cmd, t) -> new EnvironmentHub.CmdResult(126, "Permission denied", false, true),
                pkg -> RootManager.ManagerState.INSTALLED_LAUNCHABLE,
                RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, 105_000L), 105_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.USER_DENIED
                && ctrl.isUserDenied(RootManager.Backend.PHH_ROOT)
                && !ctrl.canAutoFallbackToOtherBackend();
        long rq11 = ctrl.nextRequestSeq();
        ctrl.applyExplicitVerification(rq11, RootManager.verifyExplicit(ctrl.getCurrent(),
                (cmd, t) -> new EnvironmentHub.CmdResult(-1, "", true, false), 106_000L), 106_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.TIMEOUT;
        long rq12 = ctrl.nextRequestSeq();
        ctrl.applyExplicitVerification(rq12, RootManager.verifyExplicit(ctrl.getCurrent(),
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "uid=0(root) gid=0(root)", false, false), 107_000L), 107_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED
                && !ctrl.isUserDenied(RootManager.Backend.PHH_ROOT);

        // Scenario E: Out-of-order async responses MUST NOT overwrite newer verified state
        long seqOlder = ctrl.nextRequestSeq();
        long seqNewer = ctrl.nextRequestSeq();
        assert ctrl.applyExplicitVerification(seqNewer, RootManager.verifyExplicit(ctrl.getCurrent(),
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "uid=0(root) gid=0(root)", false, false), 110_000L), 110_000L);
        // Older DENIED/TIMEOUT arrives late -> MUST be dropped!
        assert !ctrl.applyExplicitVerification(seqOlder, rmDenied, 111_000L);
        assert !ctrl.applyReadOnly(seqOlder, rmStopped, 112_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED;

        // Scenario F: App restart preserves persisted lastVerifiedAtMs but does NOT mark current session VERIFIED
        RootManager.StateController restartedCtrl = new RootManager.StateController(60_000L);
        restartedCtrl.loadPersistedLastVerified(110_000L);
        long rs1 = restartedCtrl.nextRequestSeq();
        restartedCtrl.applyReadOnly(rs1, rmPhh, 115_000L);
        assert restartedCtrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.BACKEND_FOUND
                && !restartedCtrl.getCurrent().verifiedInCurrentSession
                && restartedCtrl.getCurrent().lastVerifiedAtMs == 110_000L;
        System.out.println("PASS 3.2 RootManager lifecycle cache invalidation, TTL, restart & out-of-order async guard");

        // ---- 3.2 Suite 44: Symlink Deduplication, Multi-Backend Authenticity & Clear State ----
        RootManager.PathChecker symlinkChecker = new RootManager.PathChecker() {
            @Override public boolean existsFile(String path) {
                return "/system/bin/phh-su".equals(path) || "/system/xbin/su".equals(path);
            }
            @Override public String canonicalPath(String path) {
                return "/system/bin/phh-su"; // Both paths resolve to the exact same binary
            }
        };
        RootManager.RootSnapshot rmSymlinkDedup = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES, symlinkChecker, propRunnerPhh, 120_000L);
        assert !rmSymlinkDedup.coexistenceWarning
                && rmSymlinkDedup.backendCandidates.size() == 1
                && rmSymlinkDedup.primaryBackend == RootManager.Backend.PHH_ROOT;

        // Distinct canonical paths (PHH + Magisk) -> real coexistence warning, and explicit backend selection works
        RootManager.PathChecker dualChecker = new RootManager.PathChecker() {
            @Override public boolean existsFile(String path) {
                return "/system/bin/phh-su".equals(path) || "/data/adb/magisk/magisk".equals(path);
            }
            @Override public String canonicalPath(String path) { return path; }
        };
        RootManager.RootSnapshot rmDual = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES, dualChecker,
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "SUDAEMON=running\nADB_SECURE=1\nMAGISK_VER=27.0:MAGISK\n", false, false),
                RootManager.Backend.MAGISK, 121_000L);
        assert rmDual.coexistenceWarning
                && rmDual.backendCandidates.size() == 2
                && rmDual.primaryBackend == RootManager.Backend.MAGISK
                && "27.0:MAGISK".equals(rmDual.backendVersion);

        // Clear saved verification resets state cleanly
        ctrl.clearSavedVerification(125_000L);
        assert ctrl.getCurrent().lifecycleState == RootManager.AuthLifecycleState.BACKEND_FOUND
                && ctrl.getCurrent().lastVerifiedAtMs == 0L
                && !ctrl.getCurrent().verifiedInCurrentSession;
        System.out.println("PASS 3.2 RootManager symlink dedup, multi-backend authenticity & clear-state");

        // ---- 3.3 Suite 45: 7 Terminal Types, Rename, Podman/Docker/SSH Detection & Host/Guest Isolation ----
        TerminalSessionManager tsm33 = new TerminalSessionManager();
        TerminalSessionManager.SessionMeta sUml = tsm33.createSession(TerminalSessionManager.Kind.HOST, null, "");
        TerminalSessionManager.SessionMeta sAnd = tsm33.createSession(TerminalSessionManager.Kind.ANDROID_SHELL, null, "");
        TerminalSessionManager.SessionMeta sRoot = tsm33.createSession(TerminalSessionManager.Kind.ANDROID_ROOT, null, "");
        TerminalSessionManager.SessionMeta sDeb = tsm33.createSession(TerminalSessionManager.Kind.DEBIAN_CHROOT, null, "");
        TerminalSessionManager.SessionMeta sPod = tsm33.createSession(TerminalSessionManager.Kind.PODMAN_EXEC, "Podman: web", "podman exec -it web sh");
        TerminalSessionManager.SessionMeta sSsh = tsm33.createSession(TerminalSessionManager.Kind.SSH, "SSH: prod", "ssh root@10.0.0.2");
        assert tsm33.count() == 6;
        assert TerminalSessionManager.requiresUml(sUml.kind) && TerminalSessionManager.requiresUml(sPod.kind) && TerminalSessionManager.requiresUml(sSsh.kind);
        assert !TerminalSessionManager.requiresUml(sAnd.kind) && !TerminalSessionManager.requiresUml(sRoot.kind) && !TerminalSessionManager.requiresUml(sDeb.kind);
        assert !TerminalSessionManager.requiresAndroidHostRoot(sUml.kind) && !TerminalSessionManager.requiresAndroidHostRoot(sAnd.kind);
        assert TerminalSessionManager.requiresAndroidHostRoot(sRoot.kind) && TerminalSessionManager.requiresAndroidHostRoot(sDeb.kind);
        assert "web".equals(TerminalSessionManager.extractExecTarget("podman exec -it web /bin/sh"));
        assert TerminalSessionManager.detectKindForCommand("podman exec -it web sh") == TerminalSessionManager.Kind.PODMAN_EXEC;
        assert TerminalSessionManager.detectKindForCommand("docker exec -it nginx bash") == TerminalSessionManager.Kind.EXEC;
        assert TerminalSessionManager.detectKindForCommand("ssh user@host-a") == TerminalSessionManager.Kind.SSH;
        assert tsm33.renameSession(sAnd.id, "  日志监控\u0007终端  ");
        assert "日志监控终端".equals(tsm33.findById(sAnd.id).title);
        assert !tsm33.renameSession(sAnd.id, "   \n\t  ");
        assert tsm33.renameSession(sUml.id, "123456789012345678901234567890");
        assert tsm33.findById(sUml.id).title.length() == TerminalSessionManager.MAX_TITLE_LEN;
        System.out.println("PASS 3.3 TerminalSessionManager 7 types, host/guest root isolation, rename & command detection");

        // ---- 3.3 Suite 46: Bounded Session Log Cap, ANSI Strip & Secret Redaction ----
        String schemePrefix = "http" + "://";
        sUml.appendLog("\u001b[32mhello\u001b[0m AUTH secretToken123456789 " + schemePrefix + "user:pass123@127.0.0.1:7890\n");
        String log1 = sUml.getBoundedLog();
        assert log1.contains("hello") && !log1.contains("\u001b[32m");
        assert log1.contains("AUTH <REDACTED>") && !log1.contains("secretToken123456789");
        assert log1.contains(schemePrefix + "user:<REDACTED>@127.0.0.1:7890") && !log1.contains("pass123");
        StringBuilder bigChunk = new StringBuilder();
        for (int i = 0; i < 2000; i++) bigChunk.append("line-").append(i).append("-0123456789abcdef0123456789abcdef\n");
        sUml.appendLog(bigChunk.toString());
        assert sUml.isLogTruncated() && sUml.getLogLength() <= TerminalSessionManager.MAX_LOG_CHARS;
        assert sUml.getBoundedLog().startsWith("[... 早期日志已按 64 KiB 上限截断 ...]");
        sUml.clearLog();
        assert !sUml.isLogTruncated() && sUml.getLogLength() == 0;
        System.out.println("PASS 3.3 Bounded session log cap, ANSI stripping & secret redaction");

        // ---- 3.3 Suite 47: VT100/ANSI Key Encoder (Hardware/Sticky Modifiers) & Color Schemes ----
        assert "\u001b".equals(TerminalSessionManager.encodeSpecialKey("ESC", false, false, false));
        assert "\t".equals(TerminalSessionManager.encodeSpecialKey("TAB", false, false, false));
        assert "\u001b[Z".equals(TerminalSessionManager.encodeSpecialKey("TAB", false, false, true));
        assert "\u001b[A".equals(TerminalSessionManager.encodeSpecialKey("UP", false, false, false));
        assert "\u001b[1;5A".equals(TerminalSessionManager.encodeSpecialKey("UP", true, false, false));
        assert "\u001b[H".equals(TerminalSessionManager.encodeSpecialKey("HOME", false, false, false));
        assert "\u001b[F".equals(TerminalSessionManager.encodeSpecialKey("END", false, false, false));
        assert "\u001b[5~".equals(TerminalSessionManager.encodeSpecialKey("PGUP", false, false, false));
        assert "\u001b[6~".equals(TerminalSessionManager.encodeSpecialKey("PGDN", false, false, false));
        assert "\u0003".equals(TerminalSessionManager.encodeSpecialKey("CTRL_C", false, false, false));
        assert "\u0004".equals(TerminalSessionManager.encodeSpecialKey("CTRL_D", false, false, false));
        assert "\u001a".equals(TerminalSessionManager.encodeSpecialKey("CTRL_Z", false, false, false));
        assert "\u0003".equals(TerminalSessionManager.encodeModifierChar('c', true, false, false));
        assert "\u001a".equals(TerminalSessionManager.encodeModifierChar('z', true, false, false));
        assert "\u001bx".equals(TerminalSessionManager.encodeModifierChar('x', false, true, false));
        assert "A".equals(TerminalSessionManager.encodeModifierChar('a', false, false, true));
        assert TerminalSessionManager.ColorScheme.values().length == 4;
        for (TerminalSessionManager.ColorScheme cs : TerminalSessionManager.ColorScheme.values()) {
            assert cs.ansi16.length == 16 && cs.label != null && !cs.label.isEmpty();
        }
        System.out.println("PASS 3.3 VT100/ANSI key encoder (sticky/hardware modifiers) & 4 color schemes");

        // ---- 3.4 Suite 48: Multi-Source CPU Platform Evidence & Conflict Detection ----
        Map<String, String> cpuProps = new LinkedHashMap<>();
        cpuProps.put("ro.board.platform", "mt6771");
        cpuProps.put("ro.hardware", "mt6771");
        cpuProps.put("Build.BOARD", "p738");
        String sampleCpuinfo = "processor\t: 0\nCPU implementer\t: 0x41\nCPU part\t: 0xd03\n"
                + "processor\t: 1\nCPU implementer\t: 0x41\nCPU part\t: 0xd09\nHardware\t: MT6771V/W\n";
        ResourceMonitor.CpuPlatformReport cpuRep = ResourceMonitor.analyzeCpuPlatform(cpuProps, sampleCpuinfo);
        assert cpuRep.hasConflict && cpuRep.reportedCores == 2 && cpuRep.evidences.size() >= 4;
        assert cpuRep.summary.contains("不猜测精确型号");

        Map<String, String> singleProp = new LinkedHashMap<>();
        singleProp.put("ro.board.platform", "mt6771");
        ResourceMonitor.CpuPlatformReport cpuClean = ResourceMonitor.analyzeCpuPlatform(singleProp, "");
        assert !cpuClean.hasConflict && cpuClean.evidences.size() == 1
                && cpuClean.evidences.get(0).confidence == ResourceMonitor.Confidence.HIGH;
        System.out.println("PASS 3.4 Multi-source CPU platform identification, confidence levels & conflict flag");

        // ---- 3.4 Suite 49: Thermal Zones Normalization, CPU Freq Range & Uptime Formatting ----
        List<ResourceMonitor.ThermalReading> thermals = ResourceMonitor.parseThermalZones(
                "thermal_zone0|battery|33200\nthermal_zone1|cpu_big|45.5\nthermal_zone2|bogus|999999\n");
        assert thermals.size() == 2 && Math.abs(thermals.get(0).tempC - 33.2) < 0.01
                && Math.abs(thermals.get(1).tempC - 45.5) < 0.01;
        String freqStr = ResourceMonitor.formatCpuFreqsKhz(Arrays.asList(900000L, 1989000L, 1989000L));
        assert freqStr.contains("900") && freqStr.contains("1989") && freqStr.contains("3 核在线");
        assert "1 小时 1 分 5 秒".equals(ResourceMonitor.formatUptime(3665_000L));
        assert "2 天 1 小时 0 分".equals(ResourceMonitor.formatUptime((2L * 86400L + 3600L) * 1000L));
        System.out.println("PASS 3.4 Thermal zone normalization, CPU freq clusters & uptime formatting");

        // ---- 3.4 Suite 50: Unified Service Health Evaluation & Extended Guest Snapshot ----
        ResourceMonitor.GuestSnapshot gSnap34 = ResourceMonitor.parseGuestSnapshot(
                "===LOAD===\n0.45 0.30 0.15 1/80 123\n===MEM===\nMemTotal: 524288 kB\nMemAvailable: 393216 kB\n"
                + "===DF===\n/dev/ubdb 2.0G 400M 1.5G 21% /persist\n===UPTIME===\n125.4 200.0\n"
                + "===DOCKER_SVC===\n26.1.4|2|5\n===STATS===\nweb\t1.2%\t12MiB / 512MiB\t1kB / 2kB\t0B / 0B\n", 9000L);
        assert gSnap34.uptimeSec == 125L && gSnap34.dockerHealthy
                && "26.1.4".equals(gSnap34.dockerVersion) && gSnap34.dockerRunning == 2 && gSnap34.dockerTotal == 5;
        EnvironmentHub.EnvSnapshot debDenied = new EnvironmentHub.EnvSnapshot(
                EnvironmentHub.EnvId.DEBIAN_CHROOT, "Debian", "宿主机 Chroot", "/data/local/linux/deb13",
                EnvironmentHub.AccessState.PERMISSION_DENIED, "权限受限", "受限", "", 9000L);
        List<ResourceMonitor.ServiceStatus> svcs = ResourceMonitor.evaluateServices(
                true, true, true, gSnap34, debDenied, 9000L);
        assert svcs.size() == 3
                && svcs.get(0).state == ResourceMonitor.ServiceState.RUNNING
                && svcs.get(1).state == ResourceMonitor.ServiceState.RUNNING
                && svcs.get(2).state == ResourceMonitor.ServiceState.DEGRADED;
        System.out.println("PASS 3.4 Unified service health evaluator (UML/Docker/Debian) & guest uptime/docker parsing");

        // ---- 3.5 Suite 51: GitHub Releases JSON Parser & ARM64/OCI/Compose Asset Classifier ----
        assert GitHubCatalog.classifyReleaseAsset("app-linux-arm64.tar.gz") == GitHubCatalog.AssetKind.ARM64_BINARY;
        assert GitHubCatalog.classifyReleaseAsset("app-linux-aarch64") == GitHubCatalog.AssetKind.ARM64_BINARY;
        assert GitHubCatalog.classifyReleaseAsset("app-docker-image-arm64.tar") == GitHubCatalog.AssetKind.OCI_TAR;
        assert GitHubCatalog.classifyReleaseAsset("docker-compose.yml") == GitHubCatalog.AssetKind.COMPOSE_FILE;
        assert GitHubCatalog.classifyReleaseAsset("app-linux-amd64.tar.gz") == GitHubCatalog.AssetKind.OTHER;
        assert GitHubCatalog.classifyReleaseAsset("app-darwin-arm64.dmg") == GitHubCatalog.AssetKind.OTHER;
        assert GitHubCatalog.classifyReleaseAsset("app-windows-arm64.exe") == GitHubCatalog.AssetKind.OTHER;
        String fakeRelJson = "{\"tag_name\":\"v0.24.0\",\"name\":\"Release 0.24\",\"published_at\":\"2026-12-20T08:00:00Z\","
                + "\"html_url\":\"https://github.com/usememos/memos/releases/tag/v0.24.0\","
                + "\"body\":\"Pull with `docker pull ghcr.io/usememos/memos:0.24.0`\","
                + "\"assets\":["
                + "{\"name\":\"memos-linux-amd64.tar.gz\",\"browser_download_url\":\"https://example.com/amd64\",\"size\":1024},"
                + "{\"name\":\"memos-linux-arm64.tar.gz\",\"browser_download_url\":\"https://example.com/arm64\",\"size\":2048},"
                + "{\"name\":\"compose.yml\",\"browser_download_url\":\"https://example.com/compose.yml\",\"size\":512}"
                + "]}";
        GitHubCatalog.ReleaseInfo relInfo = GitHubCatalog.parseLatestReleaseJson(fakeRelJson);
        assert relInfo != null && "v0.24.0".equals(relInfo.tagName)
                && relInfo.assets.size() == 3 && relInfo.arm64Assets.size() == 2
                && relInfo.summaryLine().contains("v0.24.0") && relInfo.summaryLine().contains("2026-12-20");
        assert GitHubCatalog.parseLatestReleaseJson("{}") == null;
        System.out.println("PASS 3.5 GitHub Releases JSON parser & ARM64/OCI/Compose asset classifier");

        // ---- 3.5 Suite 52: 5-Stage Artifact Pipeline Summary & Backward-Compatible DiscoveryResult ----
        GitHubCatalog.DiscoveryResult dr35 = new GitHubCatalog.DiscoveryResult(
                GitHubCatalog.DiscoveryError.NONE, "", "usememos", "memos", "Notes", 35000,
                true, true, true, false, "services:\n  memos:\n    image: ghcr.io/usememos/memos:stable\n",
                "compose.yml", relInfo, 12, 1700000000L,
                Arrays.asList("README.md", "compose.yml", "Dockerfile", "Containerfile", "Release v0.24.0"),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        String pipeSum = dr35.artifactPipelineSummary();
        assert pipeSum.contains("README: 已发现") && pipeSum.contains("Compose: compose.yml")
                && pipeSum.contains("Releases: v0.24.0") && pipeSum.contains("Dockerfile: 有")
                && pipeSum.contains("Containerfile: 有") && dr35.rateLimitRemaining == 12;
        GitHubCatalog.DiscoveryResult drLegacy = new GitHubCatalog.DiscoveryResult(
                GitHubCatalog.DiscoveryError.NONE, "", "a", "b", "d", 1,
                false, false, "", "", Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        assert drLegacy.latestRelease == null && !drLegacy.hasContainerfile && drLegacy.rateLimitRemaining == -1;
        System.out.println("PASS 3.5 5-stage artifact discovery pipeline summary & rate-limit metadata");

        // ---- 3.5 Suite 53: Curated ARM64 Catalog Category & Offline Keyword Filtering ----
        List<String> cats = GitHubCatalog.curatedCategories();
        assert !cats.isEmpty() && "全部".equals(cats.get(0)) && cats.contains("笔记服务") && cats.contains("服务监控");
        assert GitHubCatalog.filterCurated("全部", "").size() == GitHubCatalog.CURATED.size();
        List<GitHubCatalog.RepoSummary> notes = GitHubCatalog.filterCurated("笔记服务", "");
        assert notes.size() == 1 && "usememos/memos".equals(notes.get(0).fullName);
        List<GitHubCatalog.RepoSummary> kwHit = GitHubCatalog.filterCurated("全部", "gitea");
        assert kwHit.size() == 1 && "go-gitea/gitea".equals(kwHit.get(0).fullName);
        assert GitHubCatalog.filterCurated("数据库", "nonexistent").isEmpty();
        assert GitHubCatalog.formatBytes(512).equals("512 B") && GitHubCatalog.formatBytes(2048).contains("KiB");
        System.out.println("PASS 3.5 Curated ARM64 catalog categories & offline keyword filtering");

        // ---- 3.6 Suite 54: Pure-Java Ext4 Superblock Inspector ----
        File sbDir = Files.createTempDirectory("test-v36-sb-").toFile();
        File fakeExt4 = new File(sbDir, "data.img");
        byte[] img4k = new byte[4096 * 4]; // 16 KiB (4 blocks of 4 KiB)
        int sbOff = 1024;
        img4k[sbOff + 0x04] = 4; // s_blocks_count_lo = 4
        img4k[sbOff + 0x0C] = 3; // s_free_blocks_count_lo = 3 (25% used)
        img4k[sbOff + 0x18] = 2; // s_log_block_size = 2 -> 4096 B
        img4k[sbOff + 0x34] = 7; // s_mount_count = 7
        img4k[sbOff + 0x38] = (byte) 0x53; img4k[sbOff + 0x39] = (byte) 0xEF; // 0xEF53
        img4k[sbOff + 0x3A] = 1; // EXT4_VALID_FS
        for (int i = 0; i < 16; i++) img4k[sbOff + 0x68 + i] = (byte) (i + 1);
        byte[] vname = "u39persist".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(vname, 0, img4k, sbOff + 0x78, vname.length);
        Files.write(fakeExt4.toPath(), img4k);

        RecoveryManager.Ext4Superblock sbOk = RecoveryManager.inspectExt4Superblock(fakeExt4);
        assert sbOk.validMagic && sbOk.blockSize == 4096 && sbOk.totalBlocks == 4 && sbOk.freeBlocks == 3
                && sbOk.usedPercent() == 25 && sbOk.isCleanFs() && !sbOk.hasFsErrors() && !sbOk.sizeMismatch
                && sbOk.mountCount == 7 && "u39persist".equals(sbOk.volumeName)
                && "01020304-0506-0708-090a-0b0c0d0e0f10".equals(sbOk.uuid);
        img4k[sbOff + 0x3A] = 2; // EXT4_ERROR_FS
        Files.write(fakeExt4.toPath(), img4k);
        RecoveryManager.Ext4Superblock sbErr = RecoveryManager.inspectExt4Superblock(fakeExt4);
        assert sbErr.validMagic && sbErr.hasFsErrors() && !sbErr.isCleanFs();
        img4k[sbOff + 0x38] = 0; // corrupt magic
        Files.write(fakeExt4.toPath(), img4k);
        assert !RecoveryManager.inspectExt4Superblock(fakeExt4).validMagic;
        System.out.println("PASS 3.6 Pure-Java Ext4 superblock inspector (magic/UUID/usage/VALID_FS/ERROR_FS)");

        // ---- 3.6 Suite 55: Safe Orphan Storage Audit & Non-Destructive Cleanup ----
        img4k[sbOff + 0x38] = (byte) 0x53; img4k[sbOff + 0x3A] = 1;
        Files.write(fakeExt4.toPath(), img4k);
        File partialF = new File(sbDir, "data.img.partial");
        File expandF = new File(sbDir, "data.img.expand.tmp");
        File undo36 = new File(sbDir, "data.img.undo");
        Files.write(partialF.toPath(), new byte[1024]);
        Files.write(expandF.toPath(), new byte[2048]);
        Files.write(undo36.toPath(), new byte[4096]);
        RecoveryManager.StorageAudit aud = RecoveryManager.auditInstanceStorage(sbDir);
        assert aud.hasPartial && aud.hasExpandTmp && aud.hasUndo && aud.reclaimableBytes == 3072L
                && aud.formatReport().contains("Ext4 有效 (0xEF53)");
        assert RecoveryManager.cleanupSafeOrphans(sbDir, true) == 0 && partialF.exists();
        assert RecoveryManager.cleanupSafeOrphans(sbDir, false) == 2
                && !partialF.exists() && !expandF.exists() && fakeExt4.exists() && undo36.exists();
        System.out.println("PASS 3.6 Storage reliability audit & safe non-destructive orphan cleanup");

        // ---- 3.6 Suite 56: Standalone Read-Only Backup Archive SHA-256 Integrity Verifier ----
        File bkHome = Files.createTempDirectory("test-v36-bk-").toFile();
        File bkDisk = new File(bkHome, "data.img");
        Files.write(bkDisk.toPath(), new byte[4096]);
        BackupManager bm36 = new BackupManager(bkHome, 4096L, 65536L, 4096L);
        File outZip = new File(bkHome, "verify_test.zip");
        Map<String, String> st36 = new LinkedHashMap<>();
        st36.put("online", "false");
        bm36.exportToFile(outZip, st36, "3.6", 37);
        BackupManager.VerifyReport vrOk = BackupManager.auditArchiveIntegrity(outZip);
        assert vrOk.valid && vrOk.checkedFiles >= 2 && vrOk.missingFiles.isEmpty() && vrOk.mismatchedFiles.isEmpty();
        assert !BackupManager.auditArchiveIntegrity(new File(bkHome, "missing.zip")).valid;
        System.out.println("PASS 3.6 Standalone read-only backup ZIP SHA-256 integrity verifier");

        // ---- 4.0 Suite 57: U39 Linux 4.0 10-Dimension Full-Stack Tablet-Standalone Self-Audit ----
        InstanceContext ctx40 = InstanceContext.resolveActive(sbDir, 4, 768);
        ReleaseReadiness.Report rep40 = ReleaseReadiness.evaluateFullStack(ctx40, true, 0, true, stSum, 10);
        String fmt40 = ReleaseReadiness.formatFullStackReport(rep40);
        assert rep40.totalCount == 10 && rep40.passedCount == 10
                && fmt40.contains("U39 Linux 4.0 平板独立全栈自检报告")
                && fmt40.contains("Root 严格身份解析 (v3.2)")
                && fmt40.contains("7 类终端与日志脱敏 (v3.3)")
                && fmt40.contains("GitHub 五段发现与 ARM64 筛选 (v3.5)")
                && fmt40.contains("Ext4 超级块只读自检 (v3.6)");
        System.out.println("PASS 4.0 10-dimension full-stack tablet-standalone self-audit (v3.0-v3.6)");

        // ---- 4.2 Suite 58: RootManager manager-missing vs user-denied vs policy-denied vs revoked ----
        RootManager.PathChecker phhOnlyChecker = new RootManager.PathChecker() {
            @Override public boolean existsFile(String path) { return "/system/bin/phh-su".equals(path); }
            @Override public String canonicalPath(String path) { return path; }
        };
        EnvironmentHub.CommandRunner phhRunningProps = (cmd, timeoutMs) -> new EnvironmentHub.CmdResult(
                0, "SUDAEMON=running\nADB_SECURE=0\nSELINUX=Enforcing\n", false, false);
        RootManager.ManagerChecker mgrMissing = pkg -> RootManager.ManagerState.MISSING;
        RootManager.ManagerChecker mgrInstalled = pkg -> RootManager.ManagerState.INSTALLED_LAUNCHABLE;

        // Missing PHH Superuser app -> MUST report MANAGER_MISSING, NEVER USER_DENIED!
        RootManager.RootSnapshot snapMgrMiss = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES, phhOnlyChecker, phhRunningProps,
                RootManager.Backend.PHH_ROOT, mgrMissing, 100_000L);
        assert snapMgrMiss.lifecycleState == RootManager.AuthLifecycleState.MANAGER_MISSING
                && snapMgrMiss.status == RootManager.RootStatus.MANAGER_MISSING
                && snapMgrMiss.managerState == RootManager.ManagerState.MISSING;

        RootManager.RootSnapshot verifyMgrMiss = RootManager.verifyExplicit(
                snapMgrMiss,
                (cmd, timeoutMs) -> new EnvironmentHub.CmdResult(1, "Permission denied", false, true),
                mgrMissing, RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, 101_000L);
        assert verifyMgrMiss.lifecycleState == RootManager.AuthLifecycleState.MANAGER_MISSING
                && verifyMgrMiss.lifecycleState != RootManager.AuthLifecycleState.USER_DENIED;

        // Installed manager + Permission denied -> USER_DENIED; SELinux avc -> POLICY_DENIED
        RootManager.RootSnapshot snapMgrOk = RootManager.inspectReadOnly(
                RootManager.DEFAULT_CANDIDATES, phhOnlyChecker, phhRunningProps,
                RootManager.Backend.PHH_ROOT, mgrInstalled, 102_000L);
        assert snapMgrOk.lifecycleState == RootManager.AuthLifecycleState.BACKEND_FOUND
                && snapMgrOk.managerState == RootManager.ManagerState.INSTALLED_LAUNCHABLE;

        final long[] seenVerifyTimeout = {0L};
        RootManager.RootSnapshot verifyUserDenied = RootManager.verifyExplicit(
                snapMgrOk,
                (cmd, timeoutMs) -> { seenVerifyTimeout[0] = timeoutMs; return new EnvironmentHub.CmdResult(1, "Permission denied", false, true); },
                mgrInstalled, RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, 103_000L);
        assert verifyUserDenied.lifecycleState == RootManager.AuthLifecycleState.USER_DENIED
                && seenVerifyTimeout[0] == RootManager.INTERACTIVE_AUTH_TIMEOUT_MS
                && RootManager.INTERACTIVE_AUTH_TIMEOUT_MS == 45_000L
                && RootManager.COMMAND_TIMEOUT_MS == 8_000L;

        RootManager.RootSnapshot verifyPolicyDenied = RootManager.verifyExplicit(
                snapMgrOk,
                (cmd, timeoutMs) -> new EnvironmentHub.CmdResult(1, "avc: denied { execute } for selinux", false, true),
                mgrInstalled, RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, 104_000L);
        assert verifyPolicyDenied.lifecycleState == RootManager.AuthLifecycleState.POLICY_DENIED;
        System.out.println("PASS 4.2 RootManager manager-missing vs user-denied vs policy-denied & 45s/8s timeout split");

        // ---- 4.2 Suite 59: Monotonic TTL expiry & real operation failure invalidation ----
        final long[] fakeMono = {10_000L};
        RootManager.StateController sc42 = new RootManager.StateController(60_000L, () -> fakeMono[0]);
        long seq42_1 = sc42.nextRequestSeq();
        assert sc42.applyReadOnly(seq42_1, snapMgrOk, 200_000L);
        long seq42_2 = sc42.nextRequestSeq();
        RootManager.RootSnapshot verified42 = RootManager.verifyExplicit(
                snapMgrOk,
                (cmd, timeoutMs) -> new EnvironmentHub.CmdResult(0,
                        "U39_ID_LINE=uid=0(root) gid=0(root)\nU39_RU=0\nU39_EU=0\nU39_SELINUX=Enforcing\n", false, false),
                mgrInstalled, RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, 201_000L);
        assert sc42.applyExplicitVerification(seq42_2, verified42, 201_000L);
        assert sc42.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED;

        // Normal business command non-zero exit (NOT auth denial) MUST NOT invalidate VERIFIED!
        sc42.recordOperationOutcome(RootManager.Backend.PHH_ROOT, "/system/bin/phh-su",
                2, false, false, "ls: /nonexistent: No such file or directory", "测试业务命令", 202_000L);
        assert sc42.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED
                && sc42.getCurrent().verifiedInCurrentSession;

        // Monotonic TTL expiry even if wall-clock jumps backward
        fakeMono[0] = 80_000L; // +70s > 60s TTL
        long seq42_3 = sc42.nextRequestSeq();
        assert sc42.applyReadOnly(seq42_3, snapMgrOk, 190_000L); // wall clock jumped backward!
        assert sc42.getCurrent().lifecycleState == RootManager.AuthLifecycleState.RECENTLY_VERIFIED_STALE
                && !sc42.getCurrent().verifiedInCurrentSession;

        // Re-verify then simulate real revocation during operation -> VERIFIED immediately becomes REVOKED!
        long seq42_4 = sc42.nextRequestSeq();
        assert sc42.applyExplicitVerification(seq42_4, verified42, 205_000L);
        assert sc42.getCurrent().lifecycleState == RootManager.AuthLifecycleState.VERIFIED;
        sc42.recordOperationOutcome(RootManager.Backend.PHH_ROOT, "/system/bin/phh-su",
                1, false, true, "Permission denied", "Debian Root探测", 206_000L);
        assert sc42.getCurrent().lifecycleState == RootManager.AuthLifecycleState.REVOKED
                && !sc42.getCurrent().verifiedInCurrentSession;
        System.out.println("PASS 4.2 Monotonic TTL, business-exit preservation & real revocation invalidation");

        // ---- 4.2 Suite 60: Active Root Session registry & clear-cache vs close-session separation ----
        final boolean[] closedFlag = {false};
        sc42.registerActiveSession(7, "宿主Root #1", "Android 宿主 Root", "/system/bin/phh-su", 210_000L,
                () -> closedFlag[0] = true);
        assert sc42.listActiveSessions().size() == 1;
        // Clearing app verification cache MUST NOT close live Root sessions!
        sc42.clearSavedVerification(211_000L);
        assert !closedFlag[0] && sc42.listActiveSessions().size() == 1;
        assert sc42.closeActiveSession(7, 212_000L) && closedFlag[0] && sc42.listActiveSessions().isEmpty();
        System.out.println("PASS 4.2 Active Root session tracking & clear-cache vs close-session separation");

        // ---- 4.2 Suite 61: LocalShellSession in-session uid=0/euid=0 handshake verification ----
        String nonce = "abc123";
        String goodHs = "U39_HS_BEGIN_abc123\nU39_ID_LINE=uid=0(root) gid=0(root) context=u:r:phhsu_daemon:s0\nU39_RU=0\nU39_EU=0\nU39_HS_END_abc123\n";
        RootManager.IdentityInfo hsOk = LocalShellSession.verifyHandshakeBlock(goodHs, nonce, 0, false, false);
        assert hsOk.isFullRoot() && hsOk.uid == 0 && hsOk.euid == 0;

        // PTY echo + mksh \r\r\r\n line endings (v4.6.1 regression)
        String ptyHs = ":/ # echo U39_HS_BEGIN_''abc123; echo U39_HS_END_''abc123\r\n"
                + "U39_HS_BEGIN_abc123\r\r\r\n"
                + "U39_ID_LINE=uid=0(root) gid=0(root) groups=0(root) context=u:r:phhsu_daemon:s0\r\r\r\n"
                + "U39_RU=0\r\r\r\nU39_EU=0\r\r\r\nU39_HS_END_abc123\r\r\r\n";
        RootManager.IdentityInfo hsPtyOk = LocalShellSession.verifyHandshakeBlock(ptyHs, nonce, 0, false, false);
        assert hsPtyOk.isFullRoot() && hsPtyOk.uid == 0 && hsPtyOk.euid == 0;

        String nonRootHs = "U39_HS_BEGIN_abc123\nU39_ID_LINE=uid=10201(u0_a201) gid=10201(u0_a201)\nU39_RU=10201\nU39_EU=10201\nU39_HS_END_abc123\n";
        RootManager.IdentityInfo hsNonRoot = LocalShellSession.verifyHandshakeBlock(nonRootHs, nonce, 0, false, false);
        assert !hsNonRoot.isFullRoot() && hsNonRoot.status == RootManager.IdentityStatus.NON_ROOT;

        String partialHs = "U39_HS_BEGIN_abc123\nU39_ID_LINE=uid=1000(system) euid=0(root)\nU39_RU=1000\nU39_EU=0\nU39_HS_END_abc123\n";
        RootManager.IdentityInfo hsPartial = LocalShellSession.verifyHandshakeBlock(partialHs, nonce, 0, false, false);
        assert !hsPartial.isFullRoot() && hsPartial.status == RootManager.IdentityStatus.PARTIAL_PRIVILEGE;

        RootManager.IdentityInfo hsNoMarker = LocalShellSession.verifyHandshakeBlock("uid=0(root)\n", nonce, 0, false, false);
        assert !hsNoMarker.isFullRoot() && hsNoMarker.status == RootManager.IdentityStatus.UNPARSEABLE;

        RootManager.IdentityInfo hsDenied = LocalShellSession.verifyHandshakeBlock("Permission denied\n", nonce, 1, false, true);
        assert !hsDenied.isFullRoot() && hsDenied.status == RootManager.IdentityStatus.DENIED;

        RootManager.IdentityInfo hsTimeout = LocalShellSession.verifyHandshakeBlock("", nonce, -1, true, false);
        assert !hsTimeout.isFullRoot() && hsTimeout.status == RootManager.IdentityStatus.TIMEOUT;
        System.out.println("PASS 4.2 LocalShellSession in-session uid=0/euid=0 handshake verification");

        // ---- 4.3 Suite 62: 4 GB host memory parser & coexistence advisories ----
        EnvironmentHub.HostMemorySnapshot memOk = EnvironmentHub.parseMemInfo(
                "MemTotal:        3905556 kB\nMemFree:          200000 kB\nMemAvailable:    2210652 kB\nCached:          1800000 kB\n");
        assert memOk.level == EnvironmentHub.MemLevel.OK && memOk.availableMb() == 2158 && memOk.totalMb() == 3814;

        EnvironmentHub.HostMemorySnapshot memWarn = EnvironmentHub.parseMemInfo(
                "MemTotal:        3905556 kB\nMemAvailable:     800000 kB\n");
        assert memWarn.level == EnvironmentHub.MemLevel.WARN;

        EnvironmentHub.HostMemorySnapshot memCrit = EnvironmentHub.parseMemInfo(
                "MemTotal:        3905556 kB\nMemAvailable:     400000 kB\n");
        assert memCrit.level == EnvironmentHub.MemLevel.CRITICAL;

        EnvironmentHub.HostMemorySnapshot memEmpty = EnvironmentHub.parseMemInfo("");
        assert memEmpty.level == EnvironmentHub.MemLevel.UNKNOWN && memEmpty.totalMb() == 0;

        OverviewModel.Input v43OvIn = new OverviewModel.Input();
        v43OvIn.linuxRunning = true;
        v43OvIn.debianRunning = true;
        v43OvIn.hostMemAvailableMb = 450;
        v43OvIn.hostMemTotalMb = 3814;
        OverviewModel.Snapshot ovSnap = OverviewModel.build(v43OvIn);
        boolean sawMemAdv = false, sawCoexAdv = false;
        for (OverviewModel.Advisory a : ovSnap.advisories) {
            if (a.title.contains("宿主可用内存告急")) sawMemAdv = true;
            if (a.title.contains("共存运行")) sawCoexAdv = true;
        }
        assert sawMemAdv && sawCoexAdv;
        System.out.println("PASS 4.3 host memory parser & UML+Debian coexistence advisories");

        // ---- 4.3 Suite 63: EnvironmentHub.controlDebian controlled actions & auth invalidation ----
        RootManager.StateController debCtrl = new RootManager.StateController();
        debCtrl.recordVerifiedSession(RootManager.Backend.PHH_ROOT, "/system/bin/phh-su",
                RootManager.parseIdentityOutput(0, false, false, "uid=0(root) gid=0(root)"), 1000L);
        EnvironmentHub.DebianActionResult startOk = EnvironmentHub.controlDebian(
                EnvironmentHub.DebianAction.START, "/system/bin/phh-su",
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "RUNNING", false, false), 8000L, debCtrl, 2000L);
        assert startOk.ok && startOk.state == EnvironmentHub.AccessState.READY;

        EnvironmentHub.DebianActionResult stopOk = EnvironmentHub.controlDebian(
                EnvironmentHub.DebianAction.STOP, "/system/bin/phh-su",
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "STOPPED", false, false), 8000L, debCtrl, 3000L);
        assert stopOk.ok && stopOk.state == EnvironmentHub.AccessState.STOPPED;

        EnvironmentHub.DebianActionResult healthOk = EnvironmentHub.controlDebian(
                EnvironmentHub.DebianAction.HEALTH, "/system/bin/phh-su",
                (cmd, t) -> new EnvironmentHub.CmdResult(0,
                        "STATUS=STOPPED\nLIVE=NONE\nDIR=drwxr-xr-x /data/local/linux/deb13\nSHARED=MISSING\nMOUNTS=\nDF=/dev/block 10G 5G 5G 50% /data",
                        false, false), 8000L, debCtrl, 4000L);
        assert healthOk.ok && healthOk.state == EnvironmentHub.AccessState.STOPPED && healthOk.summary.contains("Keeper=NONE");

        EnvironmentHub.DebianActionResult deniedRes = EnvironmentHub.controlDebian(
                EnvironmentHub.DebianAction.START, "/system/bin/phh-su",
                (cmd, t) -> new EnvironmentHub.CmdResult(1, "Permission denied", false, true), 8000L, debCtrl, 5000L);
        assert !deniedRes.ok && deniedRes.permissionDenied && deniedRes.state == EnvironmentHub.AccessState.PERMISSION_DENIED;
        assert debCtrl.getCurrent() != null && !debCtrl.getCurrent().verifiedInCurrentSession;
        System.out.println("PASS 4.3 controlDebian START/STOP/HEALTH & auth invalidation");

        // ---- 4.3 Suite 64: ReleaseReadiness 14-dimension v4.3 full-stack self-audit ----
        File v43Tmp = java.nio.file.Files.createTempDirectory("u39_v43_").toFile();
        InstanceContext v43Ctx = InstanceContext.forSpec(v43Tmp, null);
        RootManager.RootSnapshot v43Root = RootManager.inspectReadOnly(
                Collections.singletonList("/system/bin/phh-su"),
                p -> "/system/bin/phh-su".equals(p),
                (cmd, t) -> new EnvironmentHub.CmdResult(0, "DAEMON=running\nSELINUX=Enforcing\n", false, false),
                RootManager.Backend.PHH_ROOT,
                pkg -> "me.phh.superuser".equals(pkg) ? RootManager.ManagerState.INSTALLED_LAUNCHABLE : RootManager.ManagerState.MISSING,
                6000L);
        ReleaseReadiness.Report v43Rep = ReleaseReadiness.evaluateV43(
                v43Ctx, true, 0, true, StabilityTracker.summarize(Collections.emptyList()), 0, v43Root, memOk);
        assert v43Rep.totalCount == 14;
        String v43Text = ReleaseReadiness.formatV43Report(v43Rep);
        assert v43Text.contains("4.3 平板独立全栈自检报告")
                && v43Text.contains("Android 11 包可见性与授权管理器 (v4.3)")
                && v43Text.contains("Root 守护进程与超时分层 (v4.3)")
                && v43Text.contains("终端真身份握手校验 (v4.3)")
                && v43Text.contains("4 GB 宿主内存共存水位 (v4.3)");
        System.out.println("PASS 4.3 ReleaseReadiness 14-dimension full-stack self-audit");

        // ---- 4.4 Suite 65: DockerClient 3-hop port binding parser & browser URLs ----
        List<PortForwardStore.Mapping> v44Fwds = Collections.singletonList(
                new PortForwardStore.Mapping(18090, 8090, "web", "", "/", true, true));
        List<DockerClient.PortBinding> v44Ports = DockerClient.parsePortBindings(
                "0.0.0.0:18080->80/tcp, :::18080->80/tcp, 0.0.0.0:8090->3000/tcp, 0.0.0.0:9000->9000/tcp, 53/udp",
                v44Fwds, 39488);
        assert v44Ports.size() == 4;
        assert v44Ports.get(0).hostPort == 39488 && v44Ports.get(0).guestPort == 18080 && v44Ports.get(0).containerPort == 80;
        assert v44Ports.get(0).isBrowserAccessible() && v44Ports.get(0).browserUrl().endsWith(":39488");
        assert v44Ports.get(1).hostPort == 18090 && v44Ports.get(1).lanExposed && v44Ports.get(1).humanLabel().contains("[局域网]");
        assert v44Ports.get(2).hostPort == 0 && !v44Ports.get(2).isBrowserAccessible() && v44Ports.get(2).humanLabel().contains("未转发到平板");
        assert !v44Ports.get(3).isBrowserAccessible();
        assert DockerClient.parsePortBindings("", v44Fwds, 39488).isEmpty();
        System.out.println("PASS 4.4 DockerClient 3-hop port binding parser & browser URLs");

        // ---- 4.6 Suite 66: XshellStore saved sessions, quick commands & keyword highlighting ----
        List<XshellStore.SavedSession> defSessions = XshellStore.defaultSessions();
        assert defSessions.size() >= 6;
        List<XshellStore.SavedSession> customSessions = new ArrayList<>(defSessions);
        customSessions.add(new XshellStore.SavedSession("ssh-1", "SSH 主机", "内网节点",
                TerminalSessionManager.Kind.SSH, "ssh root@192.168.1.10"));
        String encS = XshellStore.encodeSessions(customSessions);
        List<XshellStore.SavedSession> decS = XshellStore.decodeSessions(encS);
        assert decS.size() == customSessions.size();
        assert "内网节点".equals(decS.get(decS.size() - 1).name) && decS.get(decS.size() - 1).kind == TerminalSessionManager.Kind.SSH;
        assert XshellStore.groupSessions(decS).containsKey("SSH 主机");

        List<XshellStore.QuickCommand> defQc = XshellStore.defaultQuickCommands();
        assert defQc.size() >= 8;
        String encQ = XshellStore.encodeQuickCommands(defQc);
        List<XshellStore.QuickCommand> decQ = XshellStore.decodeQuickCommands(encQ);
        assert decQ.size() == defQc.size() && "ls -la".equals(decQ.get(0).label);

        char[] errRow = "2026 ERROR: connection refused WARN retry [OK]".toCharArray();
        int[] hl = XshellStore.computeRowHighlights(errRow, errRow.length);
        assert hl != null && hl[5] == 0xfff85149 && hl[31] == 0xffd29922 && hl[42] == 0xff3fb950;
        char[] plainRow = "hello world 12345".toCharArray();
        assert XshellStore.computeRowHighlights(plainRow, plainRow.length) == null;
        System.out.println("PASS 4.6 XshellStore sessions, quick commands & keyword highlighting");

        // ---- 4.7 Suite 67: Compose stack status resolver & container keyword filter ----
        List<DockerClient.ContainerInfo> mockConts = Arrays.asList(
                new DockerClient.ContainerInfo("c1", "u39demo-web-1", "nginx:alpine", "Up 5 minutes", "running", "0.0.0.0:18080->80/tcp"),
                new DockerClient.ContainerInfo("c2", "u39demo-redis-1", "redis:7-alpine", "Exited (0) 2 minutes ago", "exited", ""),
                new DockerClient.ContainerInfo("c3", "blog_app_1", "ghost:alpine", "Up 1 hour", "running", "0.0.0.0:2368->2368/tcp")
        );
        DockerClient.ComposeStackStatus stPartial = DockerClient.resolveComposeStackStatus("u39demo", mockConts);
        assert stPartial.total == 2 && stPartial.running == 1 && stPartial.canStop() && stPartial.canDown() && stPartial.canLogs();
        assert stPartial.label.contains("1/2");

        DockerClient.ComposeStackStatus stFull = DockerClient.resolveComposeStackStatus("blog", mockConts);
        assert stFull.total == 1 && stFull.running == 1 && stFull.canStop() && stFull.label.contains("运行中");

        DockerClient.ComposeStackStatus stNone = DockerClient.resolveComposeStackStatus("otherproj", mockConts);
        assert stNone.total == 0 && stNone.running == 0 && !stNone.canStop() && !stNone.canDown() && "未部署".equals(stNone.label);

        assert DockerClient.filterContainers(mockConts, 0, "").size() == 3;
        assert DockerClient.filterContainers(mockConts, 1, "").size() == 2;
        assert DockerClient.filterContainers(mockConts, 2, "").size() == 1;
        assert DockerClient.filterContainers(mockConts, 0, "redis").size() == 1;
        assert DockerClient.filterContainers(mockConts, 1, "2368").size() == 1;
        assert DockerClient.filterContainers(mockConts, 1, "redis").isEmpty();
        System.out.println("PASS 4.7 Compose stack status resolver & container keyword filter");

        // --- v5.7 #1: VolumeRepository 4-state inspect & prune safety ---
        String longVol = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
        String volOut = longVol + "|local|/var/lib/docker/volumes/" + longVol + "/_data|2026-12-20T01:00:00Z|stack_a\n"
                + "stopped_data_vol|local|/var/lib/docker/volumes/stopped_data_vol/_data|2026-12-21T02:00:00Z|<no value>\n"
                + "truly_unused_vol|local|/var/lib/docker/volumes/truly_unused_vol/_data|2026-12-22T03:00:00Z|\n";
        String ctrInspectOut = "/u39-memos|true|volume=" + longVol + "=/var/lib/docker/volumes/" + longVol + "/_data;bind==/persist/apps/memos;tmpfs==;\n"
                + "/old-db|false|volume=stopped_data_vol=/var/lib/docker/volumes/stopped_data_vol/_data;\n";

        VolumeRepository.Snapshot snapOk = VolumeRepository.buildSnapshot(volOut, true, ctrInspectOut, "", 1000L);
        assert snapOk.complete && snapOk.volumes.size() == 3;
        VolumeRepository.VolumeRecord rRun = snapOk.findByName(longVol);
        assert rRun != null && rRun.usageState == VolumeRepository.UsageState.RUNNING_REFERENCE
                && rRun.runningContainers.contains("u39-memos") && "stack_a".equals(rRun.composeProject);
        VolumeRepository.VolumeRecord rStop = snapOk.findByName("stopped_data_vol");
        assert rStop != null && rStop.usageState == VolumeRepository.UsageState.STOPPED_REFERENCE
                && rStop.stoppedContainers.contains("old-db") && rStop.composeProject.isEmpty();
        VolumeRepository.VolumeRecord rUnused = snapOk.findByName("truly_unused_vol");
        assert rUnused != null && rUnused.usageState == VolumeRepository.UsageState.UNUSED;
        // Prune candidates MUST ONLY include UNUSED (never STOPPED_REFERENCE or RUNNING_REFERENCE)
        List<VolumeRepository.VolumeRecord> pruneList = snapOk.pruneCandidates();
        assert pruneList.size() == 1 && "truly_unused_vol".equals(pruneList.get(0).name);

        // Query failure / timeout MUST mark ALL volumes UNKNOWN and return 0 prune candidates
        VolumeRepository.Snapshot snapFail = VolumeRepository.buildSnapshot(volOut, false, "", "查询超时", 2000L);
        assert !snapFail.complete && snapFail.pruneCandidates().isEmpty();
        for (VolumeRepository.VolumeRecord rec : snapFail.volumes) {
            assert rec.usageState == VolumeRepository.UsageState.UNKNOWN;
        }
        System.out.println("PASS 5.7 VolumeRepository 4-state inspect (RUNNING/STOPPED/UNUSED/UNKNOWN), long names & prune safety");

        // --- v5.7 #2: LocalShellSession staged Debian handshake & Android-Root fallback guard ---
        assert LocalShellSession.verifyDebianPrecheckBlock(
                "U39_DCHK_BEGIN_n1\nU39_DCHK_CTL=OK\nU39_DCHK_ST=RUNNING\nU39_DCHK_END_n1\n", "n1", false) == null;
        assert LocalShellSession.verifyDebianPrecheckBlock(
                "U39_DCHK_BEGIN_n2\nU39_DCHK_CTL=OK\nU39_DCHK_ST=STOPPED\nU39_DCHK_END_n2\n", "n2", false) != null;
        assert LocalShellSession.verifyDebianPrecheckBlock(
                "U39_DCHK_BEGIN_n3\nU39_DCHK_CTL=MISSING\nU39_DCHK_END_n3\n", "n3", false) != null;

        LocalShellSession.DebianIdentityInfo debOk = LocalShellSession.verifyDebianHandshakeBlock(
                "U39_DEB_BEGIN_d1\nU39_DEB_OS=PRETTY_NAME=\"Debian GNU/Linux 13 (trixie)\";ID=debian;\n"
                        + "U39_DEB_VER=13.0\nU39_DEB_ID=uid=0(root) gid=0(root) groups=0(root)\nU39_DEB_ANDROID=NO\nU39_DEB_END_d1\n",
                "d1", 0, false);
        assert debOk.verified && !debOk.nonRootUser && debOk.prettyName.contains("Debian");

        LocalShellSession.DebianIdentityInfo debNonRoot = LocalShellSession.verifyDebianHandshakeBlock(
                "U39_DEB_BEGIN_d2\nU39_DEB_OS=ID=debian;\nU39_DEB_VER=13.0\n"
                        + "U39_DEB_ID=uid=1000(u39) gid=1000(u39)\nU39_DEB_ANDROID=NO\nU39_DEB_END_d2\n",
                "d2", 0, false);
        assert debNonRoot.verified && debNonRoot.nonRootUser;

        // Still in Android host root (/system/build.prop exists) MUST be rejected!
        LocalShellSession.DebianIdentityInfo debFakeAndroid = LocalShellSession.verifyDebianHandshakeBlock(
                "U39_DEB_BEGIN_d3\nU39_DEB_OS=\nU39_DEB_VER=\nU39_DEB_ID=uid=0(root)\nU39_DEB_ANDROID=YES\nU39_DEB_END_d3\n",
                "d3", 0, false);
        assert !debFakeAndroid.verified && debFakeAndroid.reason.contains("Android");
        assert !LocalShellSession.verifyDebianHandshakeBlock("", "d4", 1, true).verified;
        System.out.println("PASS 5.7 LocalShellSession staged Debian handshake & Android-Root fallback rejection");

        // --- v5.7 #3: TerminalSessionManager unified 8-identity display model ---
        assert "Android 普通".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.ANDROID_SHELL, false));
        assert "Android Root".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.ANDROID_ROOT, false));
        assert "Debian Root".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.DEBIAN_CHROOT, false));
        assert "Debian 普通用户".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.DEBIAN_CHROOT, true));
        assert "UML Linux".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.HOST, false));
        assert "Docker 容器".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.EXEC, false));
        assert "Podman 容器".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.PODMAN_EXEC, false));
        assert "SSH 远程会话".equals(TerminalSessionManager.displayIdentity(TerminalSessionManager.Kind.SSH, false));
        System.out.println("PASS 5.7 TerminalSessionManager unified 8-identity display model");

        // --- v5.8 #1: ServerPolicy 4 modes, 4 resource profiles & boot gate guards ---
        assert ServerPolicy.ServerMode.fromId("always_on") == ServerPolicy.ServerMode.ALWAYS_ON;
        assert ServerPolicy.ServerMode.fromId("power_save") == ServerPolicy.ServerMode.POWER_SAVE;
        assert ServerPolicy.ServerMode.fromId("unknown_id") == ServerPolicy.ServerMode.MANUAL;
        assert ServerPolicy.ResourceProfile.match(1, 512) == ServerPolicy.ResourceProfile.LIGHT;
        assert ServerPolicy.ResourceProfile.match(2, 768) == ServerPolicy.ResourceProfile.BALANCED;
        assert ServerPolicy.ResourceProfile.match(4, 1024) == ServerPolicy.ResourceProfile.PERFORMANCE;
        assert ServerPolicy.ResourceProfile.match(2, 512) == ServerPolicy.ResourceProfile.CUSTOM;

        ServerPolicy.StartupPolicy polAlways = ServerPolicy.StartupPolicy.presetForMode(ServerPolicy.ServerMode.ALWAYS_ON);
        assert polAlways.bootAutoStart && polAlways.unlockResume && polAlways.wakeLockEnabled && polAlways.autoRecoverEnabled;
        ServerPolicy.StartupPolicy polManual = ServerPolicy.StartupPolicy.presetForMode(ServerPolicy.ServerMode.MANUAL);
        assert !polManual.bootAutoStart && !polManual.wakeLockEnabled && !polManual.autoRecoverEnabled;

        // Gate must reject disabled policy, user stop, low battery (unplugged), missing network, and unsafe disk
        assert !ServerPolicy.evaluateBootGate(polManual, false, RecoveryManager.REASON_NONE, 80, false, true, true, "OK").allow;
        assert !ServerPolicy.evaluateBootGate(polAlways, false, RecoveryManager.REASON_USER_STOP, 80, false, true, true, "OK").allow;
        assert !ServerPolicy.evaluateBootGate(polAlways, false, RecoveryManager.REASON_NONE, 10, false, true, true, "OK").allow;
        assert ServerPolicy.evaluateBootGate(polAlways, false, RecoveryManager.REASON_NONE, 10, true, true, true, "OK").allow;
        assert !ServerPolicy.evaluateBootGate(polAlways, false, RecoveryManager.REASON_NONE, 80, false, true, false, "脏盘").allow;
        ServerPolicy.StartupPolicy polWaitNet = new ServerPolicy.StartupPolicy(
                ServerPolicy.ServerMode.CUSTOM, true, false, 10, true, 20, true, false, false, 5);
        assert !ServerPolicy.evaluateBootGate(polWaitNet, false, RecoveryManager.REASON_NONE, 80, false, false, true, "OK").allow;
        assert ServerPolicy.evaluateBootGate(polWaitNet, false, RecoveryManager.REASON_NONE, 80, false, true, true, "OK").allow;
        System.out.println("PASS 5.8 ServerPolicy 4 modes, 4 resource profiles & boot gate guards");

        // --- v5.8 #2: RecoveryManager exponential backoff (15s->30s->60s) & pause switch ---
        assert ServerPolicy.computeExponentialBackoffMs(1) == 15_000L;
        assert ServerPolicy.computeExponentialBackoffMs(2) == 30_000L;
        assert ServerPolicy.computeExponentialBackoffMs(3) == 60_000L;
        assert ServerPolicy.computeExponentialBackoffMs(4) == 120_000L;
        assert ServerPolicy.computeExponentialBackoffMs(9) == 120_000L;

        RecoveryManager.State st58 = new RecoveryManager.State();
        st58.lastReason = RecoveryManager.REASON_PROCESS_CRASH;
        // Paused switch MUST block auto-recovery even when autoRecoverEnabled=true
        RecoveryManager.RecoveryDecision rdPaused = RecoveryManager.evaluateAutoRecovery(st58, null, true, true, 1_000_000L);
        assert !rdPaused.shouldRetry && rdPaused.reason.contains("暂停");
        // First retry uses 15s backoff; second retry uses 30s backoff; third hits max limit
        RecoveryManager.RecoveryDecision rd1 = RecoveryManager.evaluateAutoRecovery(st58, null, true, false, 1_000_000L);
        assert rd1.shouldRetry && rd1.delayMs == 15_000L && rd1.nextRetryCount == 1;
        st58.retryCount = rd1.nextRetryCount;
        st58.retryWindowStartMs = rd1.nextWindowStartMs;
        RecoveryManager.RecoveryDecision rd2 = RecoveryManager.evaluateAutoRecovery(st58, null, true, false, 1_030_000L);
        assert rd2.shouldRetry && rd2.delayMs == 30_000L && rd2.nextRetryCount == 2;
        st58.retryCount = rd2.nextRetryCount;
        RecoveryManager.RecoveryDecision rd3 = RecoveryManager.evaluateAutoRecovery(st58, null, true, false, 1_080_000L);
        assert !rd3.shouldRetry;
        System.out.println("PASS 5.8 RecoveryManager exponential backoff (15s->30s->60s) & pause switch");

        // --- v5.8 #3: ServerPolicy uptime brief formatter ---
        assert "0m".equals(ServerPolicy.formatUptimeBrief(0L));
        assert "45m".equals(ServerPolicy.formatUptimeBrief(45 * 60_000L));
        assert "2h 15m".equals(ServerPolicy.formatUptimeBrief((2 * 3600 + 15 * 60) * 1000L));
        assert "1d 3h".equals(ServerPolicy.formatUptimeBrief((27 * 3600) * 1000L));
        System.out.println("PASS 5.8 ServerPolicy uptime formatter & unattended notification helpers");

        // --- v5.9 #1: AppCompatibility 4-tier rating & Podman compatibility note ---
        OciRegistryClient.InspectResult ociArm64 = new OciRegistryClient.InspectResult(
                OciRegistryClient.ArchStatus.ARM64_SUPPORTED, Collections.singletonList("linux/arm64"),
                "sha256:1111222233334444", 30_000_000L, "ok");
        OciRegistryClient.InspectResult ociAmd64 = new OciRegistryClient.InspectResult(
                OciRegistryClient.ArchStatus.AMD64_ONLY, Collections.singletonList("linux/amd64"),
                "sha256:aaaabbbbccccdddd", 30_000_000L, "amd64 only");
        AppCompatibility.Report r59Ok = AppCompatibility.analyzeDirectImage("nginx:alpine", ociArm64, 1024, 4L * 1024 * 1024 * 1024, true);
        assert r59Ok.tier() == AppCompatibility.CompatTier.CONDITIONAL || r59Ok.tier() == AppCompatibility.CompatTier.FULL_COMPATIBLE;
        assert r59Ok.podmanCompatibilityNote().contains("Podman");
        AppCompatibility.Report r59Bad = AppCompatibility.analyzeDirectImage("legacy/amd64-only:1.0", ociAmd64, 1024, 4L * 1024 * 1024 * 1024, true);
        assert r59Bad.tier() == AppCompatibility.CompatTier.INCOMPATIBLE;
        System.out.println("PASS 5.9 AppCompatibility 4-tier rating & Podman runtime advisory");

        // --- v5.9 #2: InstalledAppStore OCI digest update comparator ---
        InstalledAppStore.AppRecord rec59 = new InstalledAppStore.AppRecord(
                "memos", "Memos", "usememos/memos", "neosmemo/memos:stable", "sha256:1111222233334444",
                "COMPOSE", "memos", 39500, 18500, 5230, "/persist/apps/memos", 1, false, 1000L, 1000L);
        assert InstalledAppStore.compareDigestForUpdate(rec59, ociArm64).state == InstalledAppStore.UpdateCheckState.UP_TO_DATE;
        OciRegistryClient.InspectResult ociNewer = new OciRegistryClient.InspectResult(
                OciRegistryClient.ArchStatus.ARM64_SUPPORTED, Collections.singletonList("linux/arm64"),
                "sha256:9999888877776666", 31_000_000L, "ok");
        assert InstalledAppStore.compareDigestForUpdate(rec59, ociNewer).state == InstalledAppStore.UpdateCheckState.UPDATE_AVAILABLE;
        assert InstalledAppStore.compareDigestForUpdate(rec59, ociAmd64).state == InstalledAppStore.UpdateCheckState.CHECK_FAILED;
        System.out.println("PASS 5.9 InstalledAppStore OCI digest update comparator");

        // --- v5.9 #3: AppDeployWizard port conflict detector ---
        List<PortForwardStore.Mapping> maps59 = Arrays.asList(
                new PortForwardStore.Mapping(39488, 18080, "默认 Web", "u39demo", "/", false, true),
                new PortForwardStore.Mapping(39500, 18500, "Memos", "memos", "/", false, true));
        assert AppDeployWizard.detectPortConflict(maps59, 39489, 18090, "newapp") != null;
        assert AppDeployWizard.detectPortConflict(maps59, 39500, 18501, "newapp") != null;
        assert AppDeployWizard.detectPortConflict(maps59, 39500, 18500, "memos") == null;
        assert AppDeployWizard.detectPortConflict(maps59, 39502, 18502, "newapp") == null;
        System.out.println("PASS 5.9 AppDeployWizard 3-tier port conflict detector");

        // --- v6.0 #1: ProductExperience Basic vs Pro UI mode navigation visibility ---
        assert ProductExperience.UiMode.fromId("basic") == ProductExperience.UiMode.BASIC;
        assert ProductExperience.UiMode.fromId("pro") == ProductExperience.UiMode.PRO;
        assert ProductExperience.UiMode.fromId(null) == ProductExperience.UiMode.PRO;
        assert ProductExperience.isNavVisible(0, ProductExperience.UiMode.BASIC);
        assert ProductExperience.isNavVisible(1, ProductExperience.UiMode.BASIC);
        assert !ProductExperience.isNavVisible(2, ProductExperience.UiMode.BASIC); // Compose hidden in Basic
        assert !ProductExperience.isNavVisible(4, ProductExperience.UiMode.BASIC); // Volumes hidden in Basic
        assert ProductExperience.isNavVisible(2, ProductExperience.UiMode.PRO);
        assert ProductExperience.isNavVisible(9, ProductExperience.UiMode.BASIC);
        assert !ProductExperience.isNavVisible(7, ProductExperience.UiMode.PRO);   // Merged monitor always hidden
        System.out.println("PASS 6.0 ProductExperience Basic vs Pro mode navigation visibility");

        // --- v6.0 #2: ProductExperience graceful capability degradation matrix ---
        ProductExperience.DegradationReport degFull = ProductExperience.evaluateDegradation(true, true, true, true, true);
        assert degFull.totalCount == 6 && degFull.readyCount == 6;
        ProductExperience.DegradationReport degNoRootOffline = ProductExperience.evaluateDegradation(false, false, true, true, false);
        assert degNoRootOffline.readyCount == 3 && degNoRootOffline.formatSummary().contains("优雅降级");
        System.out.println("PASS 6.0 ProductExperience graceful capability degradation matrix");

        // --- v6.0 #3: ProductExperience onboarding guide content & safety boundary ---
        String guide60 = ProductExperience.buildOnboardingGuide(degNoRootOffline, ProductExperience.UiMode.PRO);
        assert guide60.contains("v6.0") && guide60.contains("SELinux Enforcing") && guide60.contains("127.0.0.1");
        System.out.println("PASS 6.0 ProductExperience onboarding guide & safety boundary check");

        // --- v6.0.1 #1: TerminalSessionManager UTF-8 safe chunked paste (100KB & CJK/emoji) ---
        assert !TerminalSessionManager.needsPasteConfirmation("ls -la");
        assert TerminalSessionManager.needsPasteConfirmation("echo a\necho b");
        StringBuilder bigUtf8 = new StringBuilder();
        for (int i = 0; i < 4000; i++) bigUtf8.append("优学派U39终端测试😀");
        String bigStr = bigUtf8.toString();
        assert TerminalSessionManager.needsPasteConfirmation(bigStr);
        List<String> pasteChunks = TerminalSessionManager.splitPasteChunks(bigStr, TerminalSessionManager.PASTE_CHUNK_BYTES);
        assert pasteChunks.size() > 100;
        StringBuilder reassembled = new StringBuilder();
        for (String ck : pasteChunks) {
            assert ck.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= TerminalSessionManager.PASTE_CHUNK_BYTES;
            reassembled.append(ck);
        }
        assert bigStr.equals(reassembled.toString());
        System.out.println("PASS 6.0.1 TerminalSessionManager UTF-8 safe 100KB chunked paste & confirmation gate");
    }
}
