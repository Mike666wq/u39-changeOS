package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v6.3.1 Regression Suite:
 * 1. Global multi-instance backup export & atomic restore (importGlobal) with rollback protection.
 * 2. Instance-isolated PortForwardStore + GuestService.appendInstanceWebPortIfNeeded dedup & cap.
 * 3. BackupManager.isAllowedGlobalEntry path whitelist security.
 */
public final class V631RegressionTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void pass(String name) {
        passed++;
        System.out.println("PASS 6.3.1 " + name);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteRec(c);
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("u39_v631_test_").toFile();
        try {
            testGlobalBackupAndAtomicRestore(tmp);
            testGlobalEntryPathWhitelist();
            testInstancePortIsolationAndDedup(tmp);
            System.out.println("V631RegressionTest: ALL " + passed + " SUITES PASS");
        } finally {
            deleteRec(tmp);
        }
    }

    private static void testGlobalBackupAndAtomicRestore(File tmp) throws Exception {
        File home = new File(tmp, "home");
        home.mkdirs();
        long minDisk = 4096L;
        long maxDisk = 16L << 20;
        long align = 4096L;

        // Default instance data
        File defDisk = new File(home, "data.img");
        byte[] defDiskBytes = new byte[4096];
        defDiskBytes[0] = 0x55;
        defDiskBytes[4095] = 0x39;
        Files.write(defDisk.toPath(), defDiskBytes);
        File defProj = new File(home, "projects/demo/compose.yml");
        defProj.getParentFile().mkdirs();
        Files.write(defProj.toPath(), "services:\n  web:\n    image: nginx:alpine\n".getBytes(StandardCharsets.UTF_8));
        PortForwardStore defPf = new PortForwardStore(home);
        check(defPf.addOrUpdate(39505, 18085, "memos", "demo", "/", true) == null, "add defPf");

        // Second instance data via InstanceStore
        InstanceStore store = new InstanceStore(home);
        InstanceStore.InstanceSpec inst2 = store.createInstance("dev-node", DistroStore.BUILTIN_ALPINE_ID, 2, 512, 2, 512);
        File inst2Dir = store.instanceDir(inst2.id);
        byte[] inst2DiskBytes = new byte[4096];
        inst2DiskBytes[0] = 0x7A;
        inst2DiskBytes[4095] = 0x1B;
        Files.write(new File(inst2Dir, "data.img").toPath(), inst2DiskBytes);
        File inst2Proj = new File(inst2Dir, "projects/app2/compose.yml");
        inst2Proj.getParentFile().mkdirs();
        Files.write(inst2Proj.toPath(), "services:\n  api:\n    image: busybox\n".getBytes(StandardCharsets.UTF_8));
        PortForwardStore inst2Pf = new PortForwardStore(inst2Dir);
        check(inst2Pf.addOrUpdate(39510, 18090, "api", "app2", "/", false) == null, "add inst2Pf");
        store.setActiveInstance(inst2.id, false, 2, 512);

        // Export GLOBAL
        BackupManager bm = new BackupManager(home, home, minDisk, maxDisk, align);
        File globalZip = new File(tmp, "global.zip");
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("vm_cpus", "4");
        settings.put("vm_mem_mb", "1024");
        BackupManager.ExportResult er = bm.exportScoped(globalZip, BackupManager.BackupScope.GLOBAL, null, settings, "6.3.1", 65);
        check(er.archiveFile.length() > 0 && er.verifiedReadback, "global export zip non-empty and verified");

        BackupManager.BackupPreview preview = bm.inspectArchive(globalZip);
        check(preview.scope == BackupManager.BackupScope.GLOBAL, "preview scope GLOBAL");

        // Mutate/corrupt current home after backup
        Files.write(defDisk.toPath(), new byte[4096]); // wiped to zeros
        deleteRec(new File(home, "projects"));
        deleteRec(inst2Dir);
        store.setActiveInstance(InstanceStore.DEFAULT_ID, false, 2, 512);

        // Restore GLOBAL
        BackupManager.ImportResult ir = bm.importGlobal(globalZip, false);
        check(ir.restoredProjects == 2, "restored 2 projects across instances, got " + ir.restoredProjects);
        check(ir.createdUndo, "created global_backup.undo");
        check(new File(home, "global_backup.undo").isDirectory(), "undo dir exists");
        check("4".equals(ir.settings.get("vm_cpus")), "restored settings");

        // Verify default + second instance + active pointer + per-instance port forwards
        byte[] restoredDef = Files.readAllBytes(new File(home, "data.img").toPath());
        check(restoredDef[0] == 0x55 && restoredDef[4095] == 0x39, "default data.img restored");
        byte[] restored2 = Files.readAllBytes(new File(inst2Dir, "data.img").toPath());
        check(restored2[0] == 0x7A && restored2[4095] == 0x1B, "instance 2 data.img restored");
        check(new File(home, "projects/demo/compose.yml").isFile(), "default compose restored");
        check(new File(inst2Dir, "projects/app2/compose.yml").isFile(), "instance 2 compose restored");
        check(inst2.id.equals(new InstanceStore(home).activeInstanceId()), "active instance id restored");
        check(new PortForwardStore(inst2Dir).list().stream().anyMatch(m -> m.hostPort == 39510), "instance 2 port forward restored");

        // Second import without allowOverwriteUndo must refuse when undo exists
        boolean blocked = false;
        try {
            bm.importGlobal(globalZip, false);
        } catch (Exception expected) {
            blocked = expected.getMessage().contains("global_backup.undo");
        }
        check(blocked, "must refuse overwrite when global_backup.undo exists");

        // Corrupted archive (bad ZIP magic & truncated central directory) must fail without modifying home
        File badZip = new File(tmp, "bad.zip");
        byte[] raw = Files.readAllBytes(globalZip.toPath());
        raw[0] ^= 0x55;
        Files.write(badZip.toPath(), raw);
        boolean rejected = false;
        try {
            bm.importGlobal(badZip, true);
        } catch (Exception expected) {
            rejected = true;
        }
        check(rejected, "corrupted global zip header rejected");

        File truncZip = new File(tmp, "trunc.zip");
        byte[] raw2 = Files.readAllBytes(globalZip.toPath());
        byte[] cut = new byte[Math.max(1, raw2.length - 16)];
        System.arraycopy(raw2, 0, cut, 0, cut.length);
        Files.write(truncZip.toPath(), cut);
        boolean truncRejected = false;
        try {
            bm.importGlobal(truncZip, true);
        } catch (Exception expected) {
            truncRejected = true;
        }
        check(truncRejected, "truncated global zip rejected");
        check(Files.readAllBytes(new File(home, "data.img").toPath())[0] == 0x55, "home untouched on corrupt zip");

        pass("Global multi-instance export, atomic importGlobal, undo guard & corruption rejection");
    }

    private static void testGlobalEntryPathWhitelist() {
        check(BackupManager.isAllowedGlobalEntry("settings.tsv"), "allow settings.tsv");
        check(BackupManager.isAllowedGlobalEntry("port_forwards.tsv"), "allow port_forwards.tsv");
        check(BackupManager.isAllowedGlobalEntry("data.img"), "allow data.img");
        check(BackupManager.isAllowedGlobalEntry("instances/registry.tsv"), "allow registry.tsv");
        check(BackupManager.isAllowedGlobalEntry("instances/active"), "allow active");
        check(BackupManager.isAllowedGlobalEntry("projects/p1/compose.yml"), "allow default project");
        check(BackupManager.isAllowedGlobalEntry("instances/inst_1234abcd/data.img"), "allow sub data.img");
        check(BackupManager.isAllowedGlobalEntry("instances/inst_1234abcd/ports.tsv"), "allow sub ports.tsv");
        check(BackupManager.isAllowedGlobalEntry("instances/inst_1234abcd/projects/a/compose.yml"), "allow sub project");

        check(!BackupManager.isAllowedGlobalEntry("u39_tok"), "reject session token");
        check(!BackupManager.isAllowedGlobalEntry("instances/../evil"), "reject traversal");
        check(!BackupManager.isAllowedGlobalEntry("instances/inst_1234abcd/evil.sh"), "reject arbitrary script");
        check(!BackupManager.isAllowedGlobalEntry("random.bin"), "reject unknown root file");
        pass("BackupManager.isAllowedGlobalEntry path whitelist enforcement");
    }

    private static void testInstancePortIsolationAndDedup(File tmp) throws Exception {
        File home = new File(tmp, "pf_home");
        File instA = new File(home, "instances/alpha");
        File instB = new File(home, "instances/beta");
        instA.mkdirs();
        instB.mkdirs();

        PortForwardStore pfA = new PortForwardStore(instA);
        PortForwardStore pfB = new PortForwardStore(instB);
        check(pfA.addOrUpdate(39520, 18081, "alpha-web", "alpha", "/", false) == null, "add pfA");
        check(pfA.list().stream().anyMatch(m -> m.hostPort == 39520), "instA has 39520");
        check(pfB.list().stream().noneMatch(m -> m.hostPort == 39520), "instB isolated from instA");

        String base = "127.0.0.1:39488-:18080,127.0.0.1:39501-:18090";
        String appended = PortForwardStore.appendInstanceWebPortIfNeeded(base, false, 39502);
        check(appended.endsWith(",127.0.0.1:39502-:18080"), "appends non-default webPort");

        String deduped = PortForwardStore.appendInstanceWebPortIfNeeded(base, false, 39501);
        check(deduped.equals(base), "deduplicates already-bound hostPort");

        String defSkip = PortForwardStore.appendInstanceWebPortIfNeeded(base, true, 39502);
        check(defSkip.equals(base), "skips append for default instance");

        StringBuilder full16 = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            if (i > 0) full16.append(',');
            full16.append("127.0.0.1:").append(39600 + i).append("-:").append(18100 + i);
        }
        String capped = PortForwardStore.appendInstanceWebPortIfNeeded(full16.toString(), false, 39700);
        check(capped.equals(full16.toString()), "respects 16-rule cap");

        pass("Instance-isolated PortForwardStore & GuestService webPort dedup/cap");
    }
}
