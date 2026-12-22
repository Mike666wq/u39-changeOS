package local.u39.containers;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;

final class GuestFiles {
    static final long DEFAULT_SIZE = 2L << 30;
    static final long SIZE = DEFAULT_SIZE;
    static final long MIN_DISK_SIZE = 2L << 30;
    static final long MAX_DISK_SIZE = 16L << 30;
    static final long DISK_ALIGN = 1L << 20;
    static final int LIMIT = 128 * 1024;
    private static final long IMAGE_LIMIT = 1L << 30;
    private static final int PROXY_SIZE = 512;
    final File home, libs, images;
    volatile File instanceDir, project;
    volatile File projectsDir, projectsList, activeFile, composeMapFile, defaultBootFile;

    static final class ProjectEntry {
        final String id;
        final String name;
        ProjectEntry(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    GuestFiles(File home, File libs) {
        this(home, libs, home);
    }

    GuestFiles(File home, File libs, File instanceDir) {
        this.home = home;
        this.libs = libs;
        this.images = new File(home, "images.tar");
        bindInstanceDir(instanceDir);
    }

    synchronized void bindInstanceDir(File dir) {
        this.instanceDir = dir != null ? dir : home;
        this.project = new File(this.instanceDir, "project.img");
        this.projectsDir = new File(this.instanceDir, "projects");
        this.projectsList = new File(this.projectsDir, "list.tsv");
        this.activeFile = new File(this.projectsDir, "active");
        this.composeMapFile = new File(this.projectsDir, "compose_map.tsv");
        this.defaultBootFile = new File(this.projectsDir, "default_boot");
    }

    static GuestFiles forActiveInstance(File home, File libs, int defaultCpus, int defaultMemMb) {
        InstanceContext ctx = InstanceContext.resolveActive(home, defaultCpus, defaultMemMb);
        return new GuestFiles(home, libs, ctx.instanceDir);
    }

    private static long octal(byte[] header, int offset, int length) throws IOException {
        long value = 0;
        boolean digits = false, end = false;
        for (int i = offset; i < offset + length; i++) {
            int c = header[i];
            if (c == 0 || c == ' ') {
                if (digits) end = true;
            } else {
                if (end || c < '0' || c > '7') throw new IOException();
                value = value * 8 + c - '0';
                digits = true;
            }
        }
        if (!digits) throw new IOException();
        return value;
    }

    private static void copyTar(InputStream input, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        byte[] zero = new byte[512], header = new byte[512];
        DataInputStream in = new DataInputStream(new BufferedInputStream(input, buf.length));
        long total = 0;
        int zeros = 0;
        boolean manifest = false;
        while (true) {
            int first = in.read();
            if (first == -1) break;
            if (total >= IMAGE_LIMIT) throw new IOException();
            header[0] = (byte) first;
            in.readFully(header, 1, 511);
            total += 512;
            out.write(header);
            if (Arrays.equals(header, zero)) { zeros++; continue; }
            if (zeros != 0 || !new String(header, 257, 5, StandardCharsets.US_ASCII).equals("ustar"))
                throw new IOException();
            int sum = 0;
            for (int i = 0; i < 512; i++) sum += i >= 148 && i < 156 ? 32 : (header[i] & 255);
            if (sum != octal(header, 148, 8)) throw new IOException();
            long size = octal(header, 124, 12);
            String name = new String(header, 0, 100, StandardCharsets.US_ASCII).trim();
            if ((name.equals("manifest.json") || name.equals("./manifest.json")) && size > 0
                    && (header[156] == 0 || header[156] == '0') && header[345] == 0) manifest = true;
            long remaining = (size + 511) & ~511L;
            total += remaining;
            if (total > IMAGE_LIMIT) throw new IOException();
            while (remaining > 0) {
                int n = (int) Math.min(remaining, buf.length);
                in.readFully(buf, 0, n);
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
        if (!manifest || zeros < 2) throw new IOException();
    }

    void importImages(InputStream in) throws IOException { replace(images, in, true); }

    static void replace(File dest, InputStream input) throws IOException { replace(dest, input, false); }

    private static void replace(File dest, InputStream input, boolean checkTar) throws IOException {
        File tmp = File.createTempFile("u39", ".tmp", dest.getParentFile());
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                if (checkTar) {
                    BufferedOutputStream buffered = new BufferedOutputStream(out, 65536);
                    copyTar(input, buffered);
                    buffered.flush();
                } else {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = input.read(buf)) != -1) out.write(buf, 0, n);
                }
                out.getFD().sync();
            }
            if (tmp.length() == 0) throw new IOException();
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    static String sanitizeProjectName(String raw) {
        if (raw == null) return "Compose 项目";
        String cleaned = raw.trim();
        if (!cleaned.matches("[A-Za-z0-9\\u4e00-\\u9fff _-]{1,32}")) return "Compose 项目";
        return cleaned;
    }

    static boolean validProjectName(String raw) {
        return raw != null && raw.matches("[A-Za-z0-9\\u4e00-\\u9fff _-]{1,32}");
    }

    private static String projectNameId(String name) throws IOException {
        return projectId(name.getBytes(StandardCharsets.UTF_8), name.getBytes(StandardCharsets.UTF_8).length);
    }

    private static String projectId(byte[] bytes, int length) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes, 0, length);
            byte[] sum = digest.digest();
            StringBuilder hex = new StringBuilder(14);
            hex.append("p_");
            for (int i = 0; i < 6; i++) {
                int v = sum[i] & 255;
                hex.append(Character.forDigit(v >>> 4, 16));
                hex.append(Character.forDigit(v & 15, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private void ensureProjectsDir() throws IOException {
        if (!projectsDir.mkdirs() && !projectsDir.isDirectory()) throw new IOException();
    }

    private void writeTextAtomic(File dest, String text) throws IOException {
        ensureProjectsDir();
        replace(dest, new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), false);
    }

    private void saveProjectsList(List<ProjectEntry> entries) throws IOException {
        ensureProjectsDir();
        StringBuilder sb = new StringBuilder();
        for (ProjectEntry e : entries) {
            sb.append(e.id).append('\t').append(sanitizeProjectName(e.name)).append('\n');
        }
        File tmp = File.createTempFile("u39", ".tmp", projectsDir);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), projectsList.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    private File projectDir(String id) {
        return new File(projectsDir, id);
    }

    private File projectFile(String id) {
        return new File(projectDir(id), "compose.yml");
    }

    private File legacyProjectFile(String id) {
        return new File(projectsDir, id + ".img");
    }

    private static boolean validId(String id) {
        return id != null && id.matches("p_[a-f0-9]{12}");
    }

    private void migrateLegacyProjectIfNeeded() throws IOException {
        if (projectsList.exists() || !project.isFile() || project.length() == 0 || project.length() > LIMIT + 512) return;
        byte[] bytes = Files.readAllBytes(project.toPath());
        String id = projectId(bytes, bytes.length);
        ensureProjectsDir();
        if (!projectDir(id).mkdirs() && !projectDir(id).isDirectory()) throw new IOException();
        replace(projectFile(id), new ByteArrayInputStream(bytes), false);
        replace(legacyProjectFile(id), new ByteArrayInputStream(bytes), false);
        saveProjectsList(Collections.singletonList(new ProjectEntry(id, "默认项目")));
        writeTextAtomic(activeFile, id);
    }

    synchronized List<ProjectEntry> listProjects() throws IOException {
        migrateLegacyProjectIfNeeded();
        List<ProjectEntry> entries = new ArrayList<>();
        if (!projectsList.isFile()) return entries;
        for (String line : Files.readAllLines(projectsList.toPath(), StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            String id = line.substring(0, tab);
            String name = sanitizeProjectName(line.substring(tab + 1));
            if (!validId(id)) continue;
            if (!projectFile(id).isFile() && legacyProjectFile(id).isFile()) {
                if (!projectDir(id).mkdirs() && !projectDir(id).isDirectory()) continue;
                try (InputStream in = new FileInputStream(legacyProjectFile(id))) { replace(projectFile(id), in, false); }
            }
            if (projectFile(id).isFile()) entries.add(new ProjectEntry(id, name));
        }
        return entries;
    }

    synchronized String activeProjectId() throws IOException {
        migrateLegacyProjectIfNeeded();
        if (!project.isFile()) return null;
        if (activeFile.isFile()) {
            String id = new String(Files.readAllBytes(activeFile.toPath()), StandardCharsets.UTF_8).trim();
            if (validId(id) && projectFile(id).isFile()) return id;
        }
        return null;
    }

    synchronized String activeProjectName() {
        try {
            if (!project.isFile()) return "持久 Nginx 示例";
            String id = activeProjectId();
            if (id == null) return "Compose 项目";
            for (ProjectEntry e : listProjects()) {
                if (e.id.equals(id)) return e.name;
            }
            return "Compose 项目";
        } catch (IOException e) {
            return project.isFile() ? "Compose 项目" : "持久 Nginx 示例";
        }
    }

    void importYaml(InputStream in) throws IOException {
        importYaml(in, "Compose 项目");
    }

    static byte[] stripLegacyPaddingChecked(byte[] raw) throws IOException {
        if (raw == null || raw.length == 0) throw new IOException("empty_yaml");
        int end = raw.length;
        // Strip legacy 512-byte trailing NUL padding only
        while (end > 0 && raw[end - 1] == 0) end--;
        if (end == 0 || end > LIMIT) throw new IOException("invalid_yaml_size");
        for (int i = 0; i < end; i++) {
            if (raw[i] == 0) throw new IOException("interior_nul");
        }
        try {
            String decoded = FileGuard.decodeStrictUtf8(Arrays.copyOf(raw, end));
            if (decoded.trim().isEmpty()) throw new IOException("blank_yaml");
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid_utf8", e);
        }
        return Arrays.copyOf(raw, end);
    }

    static String legacyComposeName(byte[] cleanYamlBytes) {
        String hex = FileGuard.sha256Hex(cleanYamlBytes);
        return "u39" + hex.substring(0, 12);
    }

    static boolean isSafeComposeProjectName(String name) {
        return name != null && name.matches("[a-z0-9][a-z0-9_-]{0,47}");
    }

    private Map<String, String> loadComposeMap() throws IOException {
        Map<String, String> map = new LinkedHashMap<>();
        if (!composeMapFile.isFile()) return map;
        for (String line : Files.readAllLines(composeMapFile.toPath(), StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            String id = line.substring(0, tab).trim();
            String cname = line.substring(tab + 1).trim();
            if (validId(id) && isSafeComposeProjectName(cname)) map.put(id, cname);
        }
        return map;
    }

    private void saveComposeMap(Map<String, String> map) throws IOException {
        ensureProjectsDir();
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        File tmp = File.createTempFile("u39map", ".tmp", projectsDir);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), composeMapFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    /**
     * Returns the stable Docker Compose --project-name for a saved project ID.
     * Existing projects without a mapping record their legacy hash-based name once so
     * subsequent YAML edits never orphan existing named volumes.
     */
    synchronized String composeProjectName(String id) throws IOException {
        if (id == null || id.isEmpty()) return "u39demo";
        if (!validId(id)) throw new IOException("invalid_id");
        Map<String, String> map = loadComposeMap();
        String existing = map.get(id);
        if (existing != null) return existing;
        String assigned;
        if (projectFile(id).isFile()) {
            byte[] clean = stripLegacyPaddingChecked(Files.readAllBytes(projectFile(id).toPath()));
            assigned = legacyComposeName(clean);
        } else {
            assigned = "u39_" + id;
        }
        map.put(id, assigned);
        saveComposeMap(map);
        return assigned;
    }

    synchronized String defaultBootProjectId() throws IOException {
        if (!defaultBootFile.isFile()) return activeProjectId();
        String id = new String(Files.readAllBytes(defaultBootFile.toPath()), StandardCharsets.UTF_8).trim();
        if (id.isEmpty()) return null;
        return (validId(id) && projectFile(id).isFile()) ? id : null;
    }

    synchronized void setDefaultBootProjectId(String id) throws IOException {
        if (id == null || id.isEmpty()) {
            Files.deleteIfExists(defaultBootFile.toPath());
            return;
        }
        if (!validId(id) || !projectFile(id).isFile()) throw new IOException("missing");
        writeTextAtomic(defaultBootFile, id);
    }

    synchronized ProjectEntry importYaml(InputStream in, String displayName) throws IOException {
        byte[] bytes = new byte[LIMIT + 1];
        int n = 0, count;
        while (n <= LIMIT && (count = in.read(bytes, n, bytes.length - n)) > 0) n += count;
        if (n > LIMIT || n == 0) throw new IOException();
        byte[] clean = stripLegacyPaddingChecked(Arrays.copyOf(bytes, n));
        int padded = (clean.length + 511) & ~511;
        byte[] paddedBytes = Arrays.copyOf(clean, padded);
        String name = sanitizeProjectName(displayName);
        if (!validProjectName(name)) throw new IOException("invalid_name");
        ensureProjectsDir();
        List<ProjectEntry> entries = listProjects();
        ProjectEntry sameName = null;
        for (ProjectEntry e : entries) if (e.name.equals(name)) { sameName = e; break; }
        String id = sameName == null ? projectNameId(name) : sameName.id;
        if (!validId(id)) throw new IOException("invalid_id");
        // Preserve existing Compose project name before overwriting YAML so volumes never reset
        Map<String, String> cmap = loadComposeMap();
        if (!cmap.containsKey(id)) {
            if (sameName != null && projectFile(id).isFile()) {
                byte[] oldClean = stripLegacyPaddingChecked(Files.readAllBytes(projectFile(id).toPath()));
                cmap.put(id, legacyComposeName(oldClean));
            } else {
                cmap.put(id, "u39_" + id);
            }
            saveComposeMap(cmap);
        }
        if (!projectDir(id).mkdirs() && !projectDir(id).isDirectory()) throw new IOException();
        // Store unpadded clean UTF-8 YAML as canonical source of truth
        replace(projectFile(id), new ByteArrayInputStream(clean), false);
        replace(legacyProjectFile(id), new ByteArrayInputStream(paddedBytes), false);
        boolean updated = false;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id.equals(id)) {
                entries.set(i, new ProjectEntry(id, name));
                updated = true;
                break;
            }
        }
        if (!updated) entries.add(new ProjectEntry(id, name));
        saveProjectsList(entries);
        replace(project, new ByteArrayInputStream(paddedBytes), false);
        writeTextAtomic(activeFile, id);
        return new ProjectEntry(id, name);
    }

    synchronized void selectProject(String id) throws IOException {
        if (id == null || id.isEmpty()) {
            Files.deleteIfExists(project.toPath());
            Files.deleteIfExists(activeFile.toPath());
            return;
        }
        if (!validId(id)) throw new IOException("invalid_id");
        File saved = projectFile(id);
        if (!saved.isFile()) throw new IOException("missing");
        byte[] clean = stripLegacyPaddingChecked(Files.readAllBytes(saved.toPath()));
        int padded = (clean.length + 511) & ~511;
        replace(project, new ByteArrayInputStream(Arrays.copyOf(clean, padded)), false);
        writeTextAtomic(activeFile, id);
    }

    synchronized void deleteProject(String id) throws IOException {
        if (!validId(id)) throw new IOException("invalid_id");
        boolean wasActive = id.equals(activeProjectId());
        List<ProjectEntry> entries = listProjects();
        List<ProjectEntry> kept = new ArrayList<>();
        for (ProjectEntry e : entries) {
            if (!e.id.equals(id)) kept.add(e);
        }
        saveProjectsList(kept);
        Map<String, String> cmap = loadComposeMap();
        if (cmap.remove(id) != null) saveComposeMap(cmap);
        if (id.equals(defaultBootProjectId())) Files.deleteIfExists(defaultBootFile.toPath());
        Files.deleteIfExists(projectFile(id).toPath());
        Files.deleteIfExists(legacyProjectFile(id).toPath());
        Files.deleteIfExists(projectDir(id).toPath());
        if (wasActive) selectProject(null);
    }

    synchronized void renameProject(String id, String displayName) throws IOException {
        if (!validId(id) || !validProjectName(displayName)) throw new IOException("invalid_name");
        List<ProjectEntry> entries = listProjects();
        for (ProjectEntry e : entries) if (e.name.equals(displayName) && !e.id.equals(id)) throw new IOException("duplicate_name");
        boolean found = false;
        for (int i = 0; i < entries.size(); i++) if (entries.get(i).id.equals(id)) {
            entries.set(i, new ProjectEntry(id, displayName)); found = true; break;
        }
        if (!found) throw new IOException("missing");
        saveProjectsList(entries);
    }

    synchronized long projectSize(String id) throws IOException {
        if (!validId(id) || !projectFile(id).isFile()) throw new IOException("missing");
        return projectFile(id).length();
    }

    synchronized long projectModified(String id) throws IOException {
        if (!validId(id) || !projectFile(id).isFile()) throw new IOException("missing");
        return projectFile(id).lastModified();
    }

    File disk() { return new File(instanceDir, "data.img"); }
    File undo() { return new File(instanceDir, "data.img.undo"); }
    File snapshotFile() { return new File(instanceDir, "data.img.snapshot"); }

    static boolean isValidDiskSize(long bytes) {
        return bytes >= MIN_DISK_SIZE && bytes <= MAX_DISK_SIZE && (bytes % DISK_ALIGN) == 0;
    }

    static String formatDiskSize(long bytes) {
        if (bytes <= 0) return "未知";
        if ((bytes % (1L << 30)) == 0) return (bytes >>> 30) + " GiB";
        return String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0);
    }

    long diskSize() {
        File d = disk();
        return d.isFile() && isValidDiskSize(d.length()) ? d.length() : DEFAULT_SIZE;
    }

    long snapshotDiskSize() {
        File s = snapshotFile();
        if (!s.isFile()) return 0;
        long payload = s.length() - 32;
        return isValidDiskSize(payload) ? payload : 0;
    }

    long undoDiskSize() {
        File u = undo();
        return u.isFile() && isValidDiskSize(u.length()) ? u.length() : 0;
    }

    boolean hasSnapshot() { return snapshotDiskSize() > 0; }
    boolean hasUndo() { return undoDiskSize() > 0; }
    boolean validDisk() { return disk().isFile() && isValidDiskSize(disk().length()); }

    // Keep the SHA-256 trailer and payload in one atomic publication.
    private static byte[] transfer(File source, OutputStream out, boolean trailer, long payloadSize) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
        try (DataInputStream in = new DataInputStream(new FileInputStream(source))) {
            byte[] buf = new byte[1024 * 1024];
            for (long left = payloadSize; left > 0;) {
                int n = (int)Math.min(left, buf.length);
                in.readFully(buf, 0, n);
                digest.update(buf, 0, n);
                if (out != null) out.write(buf, 0, n);
                left -= n;
            }
            byte[] sum = digest.digest();
            if (trailer) {
                byte[] expected = new byte[32];
                in.readFully(expected);
                if (!MessageDigest.isEqual(sum, expected)) throw new IOException("checksum");
            }
            if (in.read() != -1) throw new IOException();
            return sum;
        }
    }

    void snapshot() throws IOException { copyDisk(false); }
    void restoreSnapshot() throws IOException { copyDisk(true); }

    private void copyDisk(boolean restore) throws IOException {
        if (!validDisk() || (restore && (!hasSnapshot() || undo().exists()))) throw new IOException();
        long payloadSize = restore ? snapshotDiskSize() : disk().length();
        if (!isValidDiskSize(payloadSize)) throw new IOException();
        if (!instanceDir.isDirectory() && !instanceDir.mkdirs()) throw new IOException();
        File tmp = new File(instanceDir, "data.img.partial");
        Files.deleteIfExists(tmp.toPath()); // Interrupted copy, never a published disk.
        if (instanceDir.getUsableSpace() < payloadSize + (8L << 20)) throw new IOException("space");
        if (!tmp.createNewFile()) throw new IOException();
        try {
            byte[] sum;
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                sum = transfer(restore ? snapshotFile() : disk(), out, restore, payloadSize);
                if (!restore) out.write(sum);
                out.getFD().sync();
            }
            if (!MessageDigest.isEqual(sum, transfer(tmp, null, !restore, payloadSize))) throw new IOException("checksum");
            // Link fails if undo already exists. data.img stays live until the single rename.
            if (restore) Files.createLink(undo().toPath(), disk().toPath());
            Files.move(tmp.toPath(), (restore ? disk() : snapshotFile()).toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    synchronized String readProjectYaml(String id) throws IOException {
        if (id == null || id.isEmpty()) {
            return "services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports: [\"18080:80\"]\n    volumes: [\"site:/usr/share/nginx/html\"]\nvolumes:\n  site: {}\n";
        }
        if (!validId(id)) throw new IOException("invalid_id");
        File f = projectFile(id);
        if (!f.isFile()) throw new IOException("missing");
        byte[] clean = stripLegacyPaddingChecked(Files.readAllBytes(f.toPath()));
        return new String(clean, StandardCharsets.UTF_8);
    }

    synchronized byte[] readProjectYamlBytes(String id) throws IOException {
        return readProjectYaml(id).getBytes(StandardCharsets.UTF_8);
    }

    ProcessBuilder prepare(boolean online, String proxy, String sessionToken) throws IOException {
        return prepare(online, proxy, sessionToken, null);
    }

    ProcessBuilder prepare(boolean online, String proxy, String sessionToken, String registryMirror) throws IOException {
        return prepare(online, proxy, sessionToken, registryMirror, 512, 2, true);
    }

    static int sanitizeMemMb(int memMb) {
        if (memMb == 768 || memMb == 1024) return memMb;
        return 512;
    }

    static int sanitizeCpus(int cpus) {
        if (cpus == 1 || cpus == 4) return cpus;
        return 2;
    }

    ProcessBuilder prepare(boolean online, String proxy, String sessionToken, String registryMirror,
                           int memMb, int cpus, boolean autoCompose) throws IOException {
        return prepare(online, proxy, sessionToken, registryMirror, memMb, cpus, autoCompose,
                disk(), new File(home, "system.sq"));
    }

    ProcessBuilder prepare(boolean online, String proxy, String sessionToken, String registryMirror,
                           int memMb, int cpus, boolean autoCompose,
                           File customDisk, File customRootfs) throws IOException {
        int safeMem = sanitizeMemMb(memMb);
        int safeCpus = sanitizeCpus(cpus);
        clearProxy();
        if (online && proxy != null) {
            File tmp = new File(home, "proxy.partial");
            try {
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(Arrays.copyOf(proxy.getBytes(StandardCharsets.US_ASCII), PROXY_SIZE));
                    out.getFD().sync();
                }
                Files.move(tmp.toPath(), new File(home, "proxy.img").toPath(), StandardCopyOption.ATOMIC_MOVE);
            } finally { tmp.delete(); }
        }
        File empty = new File(home, "empty");
        if (!empty.mkdir() && !empty.isDirectory()) throw new IOException();
        File disk = customDisk != null ? customDisk : disk();
        File diskParent = disk.getParentFile();
        if (diskParent != null && !diskParent.mkdirs() && !diskParent.isDirectory()) throw new IOException();
        File rootfs = (customRootfs != null && customRootfs.isFile() && customRootfs.length() >= 4096)
                ? customRootfs : new File(home, "system.sq");
        List<String> args = new ArrayList<>(Arrays.asList(
            new File(libs, "librouter.so").getAbsolutePath(), new File(libs, "libuml-4k.so").getAbsolutePath(),
            "mem=" + safeMem + "M", "ncpus=" + safeCpus, "seccomp=on", "stub_exe=" + new File(libs, "libumlstub-4k.so"),
            "initrd=" + new File(home, "check.gz"), "ubd0=" + disk, "ubd1r=" + rootfs,
            "ubd2r=" + new File(home, "nginx.tar"), "hostfs=" + empty, "con=null", "con0=fd:0,fd:1",
            "ssl=null", "rdinit=/u39check", "panic=1", "loglevel=8"));
        File inbox = new File(home, "inbox");
        try (RandomAccessFile f = new RandomAccessFile(inbox, "rw")) { f.setLength(0); f.setLength(4194304); }
        args.add("ubd4r=" + inbox);
        if (project.isFile()) {
            args.add("ubd3r=" + project);
            String bootId = defaultBootProjectId();
            if (bootId != null) {
                String cname = composeProjectName(bootId);
                if (isSafeComposeProjectName(cname)) args.add("u39_proj=" + cname);
            }
        }
        if (images.isFile()) args.add("ubd5r=" + images.getAbsolutePath());
        if (online && proxy != null) args.add("ubd6r=" + new File(home, "proxy.img").getAbsolutePath());
        if (online) args.add("u39_online=1");
        if (!autoCompose) args.add("u39_nocompose=1");
        if (sessionToken != null && sessionToken.matches("[a-f0-9]{16,64}")) args.add("u39_tok=" + sessionToken);
        if (online && registryMirror != null && registryMirror.matches("https?://[A-Za-z0-9.:-]+/?")) args.add("u39_mirror=" + registryMirror);
        boolean matchesContextDisk = disk.getAbsolutePath().equals(disk().getAbsolutePath());
        if (matchesContextDisk) {
            if (!disk.exists() && (undo().exists() || snapshotFile().exists() || new File(instanceDir, "data.img.partial").exists()))
                throw new IOException();
            // Interrupted before rename: both names still refer to the original disk.
            if (undo().exists() && Files.isSameFile(disk.toPath(), undo().toPath())) Files.delete(undo().toPath());
        }
        if (disk.createNewFile()) {
            try (RandomAccessFile file = new RandomAccessFile(disk, "rw")) { file.setLength(DEFAULT_SIZE); }
            args.add("u39_new=1");
        } else if (!disk.isFile() || !isValidDiskSize(disk.length())) throw new IOException();
        ProcessBuilder pb = new ProcessBuilder(args).directory(home).redirectErrorStream(true);
        pb.environment().put("HOME", home.getAbsolutePath());
        pb.environment().put("TMPDIR", home.getAbsolutePath());
        pb.environment().put("LD_LIBRARY_PATH", libs.getAbsolutePath());
        pb.environment().put("U39_LIB", libs.getAbsolutePath());
        for (String key : new ArrayList<>(pb.environment().keySet())) {
            if (key.toLowerCase(Locale.ROOT).endsWith("_proxy") || key.equals("U39_ONLINE")) pb.environment().remove(key);
        }
        if (online) pb.environment().put("U39_ONLINE", "1");
        return pb;
    }

    ProcessBuilder prepare(boolean online, String proxy) throws IOException {
        return prepare(online, proxy, null);
    }

    void clearProxy() throws IOException {
        Files.deleteIfExists(new File(home, "proxy.img").toPath());
        Files.deleteIfExists(new File(home, "proxy.partial").toPath());
    }
}
