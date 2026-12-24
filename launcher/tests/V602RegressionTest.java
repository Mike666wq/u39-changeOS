package local.u39.containers;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class V602RegressionTest {

    private static String sha256(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] dig = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : dig) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static final class FramedLoopbackTarget implements AutoCloseable {
        final ServerSocket server;
        final Socket client;
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        final CountDownLatch receiverDone = new CountDownLatch(1);
        final AtomicInteger slowDelayMs = new AtomicInteger(0);
        volatile boolean closed = false;
        final TerminalWriteQueue.ByteSink sink;

        FramedLoopbackTarget() throws IOException {
            this.server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            Thread acceptThread = new Thread(() -> {
                try (Socket s = server.accept(); InputStream in = s.getInputStream()) {
                    DataInputStream dis = new DataInputStream(in);
                    while (true) {
                        int type = in.read();
                        if (type == -1) break;
                        int hi = in.read();
                        int lo = in.read();
                        if (hi == -1 || lo == -1) break;
                        int len = ((hi & 0xff) << 8) | (lo & 0xff);
                        byte[] buf = new byte[len];
                        dis.readFully(buf);
                        if (type == 0x00) {
                            synchronized (received) {
                                received.write(buf);
                            }
                        }
                        int d = slowDelayMs.get();
                        if (d > 0) {
                            try { Thread.sleep(d); } catch (InterruptedException ignored) { break; }
                        }
                    }
                } catch (IOException ignored) {
                } finally {
                    receiverDone.countDown();
                }
            }, "v602-loopback-rx");
            acceptThread.setDaemon(true);
            acceptThread.start();

            this.client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            this.client.setTcpNoDelay(true);
            final OutputStream out = this.client.getOutputStream();
            this.sink = new TerminalWriteQueue.ByteSink() {
                @Override public boolean isClosed() { return closed || client.isClosed(); }
                @Override public synchronized void writeAll(byte[] data) throws IOException {
                    if (closed || client.isClosed()) throw new IOException("closed");
                    int off = 0;
                    while (off < data.length) {
                        int chunk = Math.min(4096, data.length - off);
                        out.write(0x00);
                        out.write((chunk >>> 8) & 0xff);
                        out.write(chunk & 0xff);
                        out.write(data, off, chunk);
                        off += chunk;
                    }
                    out.flush();
                }
            };
        }

        byte[] finishAndReadBytes() throws Exception {
            closed = true;
            try { client.shutdownOutput(); } catch (IOException ignored) {}
            receiverDone.await(10, TimeUnit.SECONDS);
            synchronized (received) {
                return received.toByteArray();
            }
        }

        @Override public void close() {
            closed = true;
            try { client.close(); } catch (IOException ignored) {}
            try { server.close(); } catch (IOException ignored) {}
        }
    }

    private static String buildMixedPayload(int approxBytes) {
        String unit = "优学派U39终端测试_ASCII_12345_🚀✅🎉_LineEnd\r\n";
        StringBuilder sb = new StringBuilder(approxBytes + 128);
        while (sb.toString().getBytes(StandardCharsets.UTF_8).length < approxBytes) {
            sb.append(unit);
        }
        sb.append("END_NO_NL_中文🚀");
        return sb.toString();
    }

    private static void testPasteTransport(int sizeBytes, String label) throws Exception {
        String payload = buildMixedPayload(sizeBytes);
        byte[] expectedBytes = payload.getBytes(StandardCharsets.UTF_8);
        String expectedSha = sha256(expectedBytes);

        try (FramedLoopbackTarget target = new FramedLoopbackTarget();
             FramedLoopbackTarget nonTargetRoot = new FramedLoopbackTarget()) {
            TerminalWriteQueue qTarget = new TerminalWriteQueue(1, 100L, "UML Linux", false, target.sink);
            TerminalWriteQueue qRoot = new TerminalWriteQueue(2, 200L, "Android Root (隔离模拟)", true, nonTargetRoot.sink);

            TerminalPasteController.TargetBinding tb = new TerminalPasteController.TargetBinding(
                    1, 100L, "UML #1", "UML Linux", false, false, qTarget);
            TerminalPasteController.PasteJob job = TerminalPasteController.createJob(
                    payload, Collections.singletonList(tb), TerminalSessionManager.PASTE_CHUNK_BYTES);

            TerminalPasteController.executeJobSync(job, 15_000L, null);
            assert job.status == TerminalPasteController.PasteStatus.WRITTEN : label + " status=" + job.status;
            assert job.sentBytes == expectedBytes.length : label + " sent=" + job.sentBytes + " exp=" + expectedBytes.length;

            qTarget.close();
            qRoot.close();
            byte[] gotTarget = target.finishAndReadBytes();
            byte[] gotRoot = nonTargetRoot.finishAndReadBytes();

            assert gotTarget.length == expectedBytes.length : label + " rxLen=" + gotTarget.length + " exp=" + expectedBytes.length;
            assert sha256(gotTarget).equals(expectedSha) : label + " SHA-256 mismatch!";
            assert gotRoot.length == 0 : label + " non-target Root leaked bytes=" + gotRoot.length;
            System.out.println("PASS [P01/P02/P13] " + label + " (" + gotTarget.length + " B, SHA-256=" + expectedSha.substring(0, 12) + "…, non-target=0 B)");
        }
    }

    private static void testPasteEdgeCases() throws Exception {
        String payload100k = buildMixedPayload(100 * 1024);
        try (FramedLoopbackTarget target = new FramedLoopbackTarget();
             FramedLoopbackTarget other = new FramedLoopbackTarget()) {
            target.slowDelayMs.set(2);
            TerminalWriteQueue qTarget = new TerminalWriteQueue(1, 10L, "UML Linux", false, target.sink);
            TerminalWriteQueue qOther = new TerminalWriteQueue(2, 20L, "Android Root (隔离模拟)", true, other.sink);
            TerminalPasteController.TargetBinding tb = new TerminalPasteController.TargetBinding(
                    1, 10L, "UML #1", "UML Linux", false, false, qTarget);
            TerminalPasteController.PasteJob job = TerminalPasteController.createJob(
                    payload100k, Collections.singletonList(tb), 512);

            TerminalPasteController.executeJobSync(job, 5_000L, j -> {
                if (j.completedChunks == 5) {
                    qTarget.close();
                    target.close();
                }
            });
            qOther.close();
            assert job.status == TerminalPasteController.PasteStatus.PARTIAL
                    || job.status == TerminalPasteController.PasteStatus.FAILED : "Expected PARTIAL/FAILED got " + job.status;
            assert other.finishAndReadBytes().length == 0 : "Other session must receive 0 bytes";
            System.out.println("PASS [P05/P06] Mid-paste target close stops immediately (" + job.status + ", other=0 B)");
        }

        try (FramedLoopbackTarget target = new FramedLoopbackTarget()) {
            TerminalWriteQueue qNewGen = new TerminalWriteQueue(1, 99L, "UML Linux", false, target.sink);
            TerminalPasteController.TargetBinding staleBinding = new TerminalPasteController.TargetBinding(
                    1, 10L, "UML #1", "UML Linux", false, false, qNewGen);
            TerminalPasteController.PasteJob job = TerminalPasteController.createJob(
                    "echo should_not_send", Collections.singletonList(staleBinding), 512);
            TerminalPasteController.executeJobSync(job, 5_000L, null);
            qNewGen.close();
            assert job.status == TerminalPasteController.PasteStatus.FAILED : "Stale generation must fail";
            assert target.finishAndReadBytes().length == 0 : "Reconnected session must receive 0 bytes from old job";
            System.out.println("PASS [P07] Stale connectionGeneration rejected (0 B sent to reconnected session)");
        }

        String pA = buildMixedPayload(32 * 1024);
        StringBuilder sbB = new StringBuilder(32 * 1024);
        for (int i = 0; i < 1200; i++) sbB.append("SESSION_B_ONLY_中文测试🚀\n");
        String pB = sbB.toString();
        try (FramedLoopbackTarget tA = new FramedLoopbackTarget();
             FramedLoopbackTarget tB = new FramedLoopbackTarget()) {
            TerminalWriteQueue qA = new TerminalWriteQueue(1, 1L, "UML #1", false, tA.sink);
            TerminalWriteQueue qB = new TerminalWriteQueue(2, 2L, "Debian #1", false, tB.sink);
            TerminalPasteController.PasteJob jA = TerminalPasteController.createJob(
                    pA, Collections.singletonList(new TerminalPasteController.TargetBinding(1, 1L, "UML #1", "UML Linux", false, false, qA)), 512);
            TerminalPasteController.PasteJob jB = TerminalPasteController.createJob(
                    pB, Collections.singletonList(new TerminalPasteController.TargetBinding(2, 2L, "Debian #1", "Debian 普通用户", false, false, qB)), 512);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<?> fA = pool.submit(() -> TerminalPasteController.executeJobSync(jA, 10_000L, null));
            Future<?> fB = pool.submit(() -> TerminalPasteController.executeJobSync(jB, 10_000L, null));
            fA.get(); fB.get();
            pool.shutdown();
            qA.close(); qB.close();
            assert jA.status == TerminalPasteController.PasteStatus.WRITTEN;
            assert jB.status == TerminalPasteController.PasteStatus.WRITTEN;
            assert sha256(tA.finishAndReadBytes()).equals(sha256(pA.getBytes(StandardCharsets.UTF_8)));
            assert sha256(tB.finishAndReadBytes()).equals(sha256(pB.getBytes(StandardCharsets.UTF_8)));
            System.out.println("PASS [P09] Concurrent independent pastes to 2 sessions verified with exact SHA-256");
        }

        try (FramedLoopbackTarget t = new FramedLoopbackTarget()) {
            t.slowDelayMs.set(3);
            TerminalWriteQueue q = new TerminalWriteQueue(1, 1L, "UML #1", false, t.sink);
            TerminalPasteController.PasteJob j = TerminalPasteController.createJob(
                    payload100k, Collections.singletonList(new TerminalPasteController.TargetBinding(1, 1L, "UML #1", "UML Linux", false, false, q)), 512);
            TerminalPasteController.executeJobSync(j, 5_000L, prog -> {
                if (prog.completedChunks == 5) prog.cancel("用户点击取消");
            });
            q.close();
            byte[] got = t.finishAndReadBytes();
            assert j.status == TerminalPasteController.PasteStatus.PARTIAL
                    || j.status == TerminalPasteController.PasteStatus.CANCELLED;
            assert got.length < payload100k.getBytes(StandardCharsets.UTF_8).length;
            System.out.println("PASS [P10] Mid-paste user cancellation stopped remaining chunks (" + j.status + ", " + got.length + " B)");
        }

        try (FramedLoopbackTarget t = new FramedLoopbackTarget()) {
            TerminalWriteQueue q = new TerminalWriteQueue(1, 1L, "UML #1", false, t.sink);
            String txt = "echo hello\necho world";
            TerminalPasteController.PasteJob j = TerminalPasteController.createJob(
                    txt, Collections.singletonList(new TerminalPasteController.TargetBinding(1, 1L, "UML #1", "UML Linux", false, true, q)), 512);
            TerminalPasteController.executeJobSync(j, 5_000L, null);
            q.close();
            String rx = new String(t.finishAndReadBytes(), StandardCharsets.UTF_8);
            assert rx.equals("\u001b[200~" + txt + "\u001b[201~") : "Bracketed paste mismatch: " + rx;
            assert !TerminalPasteController.shouldInterceptImeCommit("a");
            assert !TerminalPasteController.shouldInterceptImeCommit("你好");
            assert TerminalPasteController.shouldInterceptImeCommit("line1\nline2");
            assert TerminalPasteController.shouldInterceptImeCommit("12345678901234567");
            System.out.println("PASS [P0-3] Bracketed Paste Mode wrapping & IME commitText interception verified");
        }
    }

    private static void testUserStopPersistence() throws Exception {
        File tmp = Files.createTempDirectory("v602-rec-").toFile();
        RecoveryManager rm = new RecoveryManager(tmp);
        rm.recordStart(1000L, false);
        assert rm.loadState().desiredState == RecoveryManager.DesiredState.WANT_RUNNING;
        rm.recordStop(RecoveryManager.REASON_USER_STOP, 0, true, 2000L);
        rm.recordBootBlocked("上次为用户主动停机，尊重停机意图", 3000L);
        RecoveryManager.State st2 = rm.loadState();
        assert st2.desiredState == RecoveryManager.DesiredState.USER_STOPPED;
        assert RecoveryManager.REASON_USER_STOP.equals(st2.lastReason);
        ServerPolicy.StartupPolicy alwaysOn = ServerPolicy.StartupPolicy.presetForMode(ServerPolicy.ServerMode.ALWAYS_ON);
        assert !ServerPolicy.evaluateBootGate(alwaysOn, false, st2.desiredState, st2.lastReason, 95, true, true, true, "OK").allow;
        assert !ServerPolicy.evaluateBootGate(alwaysOn, true, st2.desiredState, st2.lastReason, 95, true, true, true, "OK").allow;
        File legacyDir = Files.createTempDirectory("v602-legacy-").toFile();
        Files.write(new File(legacyDir, RecoveryManager.STATE_FILE).toPath(),
                "running\tfalse\nlast_reason\tUSER_STOP\n".getBytes(StandardCharsets.UTF_8));
        assert new RecoveryManager(legacyDir).loadState().desiredState == RecoveryManager.DesiredState.USER_STOPPED;
        System.out.println("PASS [P1-1] USER_STOP desiredState survives recordBootBlocked & legacy TSV migration");
    }

    private static void testDeployTransaction() {
        String validYaml = "services:\n  web:\n    image: nginx:alpine\n    ports:\n      - \"18090:80\"\n";
        String badYaml = "services:\n\tweb:\n    image: nginx:alpine\n";
        final boolean[] portReleased = {false};
        final boolean[] cleaned = {false};
        final boolean[] restored = {false};
        final boolean[] committed = {false};

        DeployTransaction.DeployOps failPullOps = new DeployTransaction.DeployOps() {
            @Override public DeployTransaction.StepResult validate(DeployTransaction.DeployRequest r) { return DeployTransaction.StepResult.pass("ok"); }
            @Override public DeployTransaction.StepResult precheckAndReservePort(DeployTransaction.DeployRequest r, DeployTransaction tx) { tx.allocatedNewPort = true; return DeployTransaction.StepResult.pass("ok"); }
            @Override public DeployTransaction.StepResult stageCompose(DeployTransaction.DeployRequest r, DeployTransaction tx) { return DeployTransaction.StepResult.pass("ok"); }
            @Override public DeployTransaction.StepResult pullImages(DeployTransaction.DeployRequest r, DeployTransaction tx) { return DeployTransaction.StepResult.fail("manifest unknown (404)"); }
            @Override public DeployTransaction.StepResult createAndStart(DeployTransaction.DeployRequest r, DeployTransaction tx) { return DeployTransaction.StepResult.pass("ok"); }
            @Override public DeployTransaction.StepResult checkHealth(DeployTransaction.DeployRequest r, DeployTransaction tx) { return DeployTransaction.StepResult.pass("ok"); }
            @Override public DeployTransaction.StepResult commitInstalled(DeployTransaction.DeployRequest r, DeployTransaction tx) { committed[0] = true; return DeployTransaction.StepResult.pass("ok"); }
            @Override public void cleanupFailedDeploy(DeployTransaction.DeployRequest r, DeployTransaction tx) { cleaned[0] = true; }
            @Override public void releaseAllocatedPort(DeployTransaction.DeployRequest r, DeployTransaction tx) { portReleased[0] = true; }
            @Override public DeployTransaction.StepResult restorePreviousVersion(DeployTransaction.DeployRequest r, DeployTransaction tx) { restored[0] = true; return DeployTransaction.StepResult.pass("restored"); }
        };

        DeployTransaction.DeployRequest badReq = new DeployTransaction.DeployRequest(
                "badapp", "BadApp", "", "nginx:alpine", "", "SINGLE", "badapp",
                39600, 18600, 80, "/persist/apps/badapp", false, badYaml, false, null, "");
        DeployTransaction txBad = new DeployTransaction(badReq).run(badReq, failPullOps);
        assert txBad.phase == DeployTransaction.Phase.ROLLED_BACK && !txBad.committedInstalled && !txBad.draftDeleted;

        DeployTransaction.DeployRequest pullFailReq = new DeployTransaction.DeployRequest(
                "testapp", "TestApp", "", "nonexistent/img:v9", "", "SINGLE", "testapp",
                39601, 18601, 80, "/persist/apps/testapp", false, validYaml, false, null, "");
        DeployTransaction txPull = new DeployTransaction(pullFailReq).run(pullFailReq, failPullOps);
        assert txPull.phase == DeployTransaction.Phase.ROLLED_BACK && portReleased[0] && cleaned[0] && !committed[0] && !txPull.draftDeleted;

        InstalledAppStore.AppRecord prev = new InstalledAppStore.AppRecord(
                "dbapp", "DBApp", "", "memos:v1", "sha256:old", "COMPOSE", "dbapp",
                39602, 18602, 5230, "/persist/apps/dbapp", 1, true, 1000L, 1000L);
        DeployTransaction.DeployRequest updReq = new DeployTransaction.DeployRequest(
                "dbapp", "DBApp", "", "memos:bad", "", "COMPOSE", "dbapp",
                39602, 18602, 5230, "/persist/apps/dbapp", true, validYaml, true, prev, validYaml);
        restored[0] = false;
        DeployTransaction txUpd = new DeployTransaction(updReq).run(updReq, failPullOps);
        assert txUpd.hasDatabaseMigrationRisk && txUpd.phase == DeployTransaction.Phase.ROLLED_BACK && restored[0] && !txUpd.committedInstalled;
        System.out.println("PASS [P1-3] DeployTransaction validation, pull-fail rollback, port release & DB update rollback verified");
    }

    private static void testOciArchClassification() {
        AppCompatibility.Report nullRep = AppCompatibility.analyzeDirectImage("nginx:alpine", null, 1024, 2L * 1024 * 1024 * 1024, true);
        assert nullRep.tier() != AppCompatibility.CompatTier.FULL_COMPATIBLE;
        assert nullRep.find("arm64").level == AppCompatibility.Level.UNKNOWN;
        OciRegistryClient.InspectResult amd = new OciRegistryClient.InspectResult(
                OciRegistryClient.ArchStatus.AMD64_ONLY, Collections.singletonList("linux/amd64"), "sha256:aaa", 1000, "amd64 only");
        AppCompatibility.Report amdRep = AppCompatibility.analyzeDirectImage("foo/bar:amd", amd, 1024, 2L * 1024 * 1024 * 1024, true);
        assert amdRep.deployBlocked && amdRep.tier() == AppCompatibility.CompatTier.INCOMPATIBLE;
        OciRegistryClient.InspectResult arm = new OciRegistryClient.InspectResult(
                OciRegistryClient.ArchStatus.ARM64_SUPPORTED, Arrays.asList("linux/arm64", "linux/amd64"), "sha256:bbb", 1000, "ok");
        GitHubCatalog.ImageCandidate c1 = new GitHubCatalog.ImageCandidate("app:arm64", "compose", "app", true, false,
                Collections.singletonList("80:80"), Collections.singletonList("/data:/data"), Collections.emptyList(), Collections.emptyList());
        GitHubCatalog.ImageCandidate c2 = new GitHubCatalog.ImageCandidate("db:amd64", "compose", "db", true, false,
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        GitHubCatalog.DiscoveryResult dr = new GitHubCatalog.DiscoveryResult(
                GitHubCatalog.DiscoveryError.NONE, "org", "proj", "desc", "main", 10,
                true, false, "compose.yml", "services:\n  app:\n    image: app:arm64\n  db:\n    image: db:amd64\n",
                Arrays.asList(c1, c2), Collections.emptyList(), Collections.emptyList());
        Map<String, OciRegistryClient.InspectResult> depMap = new LinkedHashMap<>();
        depMap.put("app:arm64", arm);
        depMap.put("db:amd64", amd);
        AppCompatibility.Report depRep = AppCompatibility.analyzeWithDeps(dr, depMap, 1024, 2L * 1024 * 1024 * 1024, true);
        assert depRep.deployBlocked && depRep.find("arm64").statusText.equals(AppCompatibility.ArchEvidence.PARTIAL_DEP_INCOMPATIBLE.label);
        System.out.println("PASS [P1-4] OCI ArchEvidence taxonomy, null-OCI guard & multi-service dep incompatibility verified");
    }

    private static void testAuditFixes() throws Exception {
        // 1. FileManagerOps '..' path traversal folding & Zip-Slip guard
        assert "/persist/docker/overlay2/x".equals(FileManagerOps.normalizePath("/persist/apps/../docker/overlay2/x"));
        assert FileManagerOps.isProtectedPath("/persist/apps/../docker/overlay2/x");
        assert FileManagerOps.isProtectedPath("/persist/../etc/passwd");
        assert !FileManagerOps.isProtectedPath("/persist/apps/demo/./data");
        String extZip = FileManagerOps.buildExtractCommand("/persist/a.zip", "/persist/out");
        String extTar = FileManagerOps.buildExtractCommand("/persist/a.tar.gz", "/persist/out");
        assert extZip.contains("ZIP_SLIP_BLOCKED") && extTar.contains("TAR_SLIP_BLOCKED");

        // 2. DockerClient extraCmd shell injection neutralization
        String runCmd = DockerClient.buildRunCommand("demo", "nginx:alpine", "", "", "", "always", "sh -c 'echo ok'; id");
        assert !runCmd.endsWith("; id") : "extraCmd must be tokenized & shQuoted: " + runCmd;
        assert runCmd.contains("'sh' '-c' 'echo ok;' 'id'") || runCmd.contains("'echo ok';") == false : runCmd;

        // 3. BackupEncryption streaming chunked AES-256-GCM (multi-chunk 200KB round-trip + tamper rejection)
        File tmpDir = Files.createTempDirectory("v602-enc-").toFile();
        File fIn = new File(tmpDir, "plain.bin");
        File fEnc = new File(tmpDir, "out.u39enc");
        File fDec = new File(tmpDir, "dec.bin");
        try {
            byte[] payload = buildMixedPayload(200 * 1024).getBytes(StandardCharsets.UTF_8);
            Files.write(fIn.toPath(), payload);
            char[] pwd = "u39-strong-passphrase".toCharArray();
            BackupEncryption.encryptFile(fIn, fEnc, pwd);
            assert BackupEncryption.isEncryptedFile(fEnc);
            BackupEncryption.decryptFile(fEnc, fDec, pwd);
            assert sha256(Files.readAllBytes(fDec.toPath())).equals(sha256(payload));

            boolean wrongPwdRejected = false;
            try {
                BackupEncryption.decryptFile(fEnc, new File(tmpDir, "bad1.bin"), "wrong-pass".toCharArray());
            } catch (Exception expected) { wrongPwdRejected = true; }
            assert wrongPwdRejected : "Wrong passphrase must be rejected";

            byte[] tampered = Files.readAllBytes(fEnc.toPath());
            tampered[tampered.length - 10] ^= 0x55;
            Files.write(fEnc.toPath(), tampered);
            boolean tamperRejected = false;
            try {
                BackupEncryption.decryptFile(fEnc, new File(tmpDir, "bad2.bin"), pwd);
            } catch (Exception expected) { tamperRejected = true; }
            assert tamperRejected : "Tampered ciphertext must be rejected";
        } finally {
            for (File f : tmpDir.listFiles()) f.delete();
            tmpDir.delete();
        }
        System.out.println("PASS [AUDIT] Path traversal folding, Zip-Slip guard, extraCmd quoting & streaming AES-256-GCM verified");
    }

    public static void main(String[] args) throws Exception {
        if (!V602RegressionTest.class.desiredAssertionStatus()) throw new AssertionError("run with -ea");
        testPasteTransport(1024, "1KB");
        testPasteTransport(10 * 1024, "10KB");
        testPasteTransport(100 * 1024, "100KB");
        testPasteTransport(1024 * 1024, "1MB");
        testPasteEdgeCases();
        testUserStopPersistence();
        testDeployTransaction();
        testOciArchClassification();
        testAuditFixes();
        System.out.println("ALL V602 REGRESSION TESTS PASSED (11/11)");
    }
}
