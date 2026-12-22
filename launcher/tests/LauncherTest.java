package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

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
    public static void main(String[] args) throws Exception {
        if (!LauncherTest.class.desiredAssertionStatus()) throw new AssertionError("use -ea");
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
    }
}
