package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Full environment backup & restore (P0 #3).
 * Exports data.img + projects/ + settings.json + manifest.json (with per-file SHA-256)
 * into a verified ZIP archive, and imports via isolated staging + undo backup + atomic commit.
 * Never exports session tokens, debug grants, temp caches, or plaintext proxy credentials.
 */
final class BackupManager {
    static final int FORMAT_VERSION = 1;
    private static final long MAX_SMALL_ENTRY = 2 * 1024 * 1024; // 2 MiB for non-disk files

    static final class ExportResult {
        final File archiveFile;
        final String archiveSha256;
        final int fileCount;
        final boolean verifiedReadback;

        ExportResult(File archiveFile, String archiveSha256, int fileCount, boolean verifiedReadback) {
            this.archiveFile = archiveFile;
            this.archiveSha256 = archiveSha256;
            this.fileCount = fileCount;
            this.verifiedReadback = verifiedReadback;
        }
    }

    static final class ImportResult {
        final Map<String, String> settings;
        final int restoredProjects;
        final String sourceAppVersion;
        final boolean createdUndo;
        final long restoredDiskBytes;

        ImportResult(Map<String, String> settings, int restoredProjects, String sourceAppVersion, boolean createdUndo, long restoredDiskBytes) {
            this.settings = settings;
            this.restoredProjects = restoredProjects;
            this.sourceAppVersion = sourceAppVersion;
            this.createdUndo = createdUndo;
            this.restoredDiskBytes = restoredDiskBytes;
        }
    }

    private final File home;
    private final long minDiskSize;
    private final long maxDiskSize;
    private final long diskAlign;

    BackupManager(File home, long minDiskSize, long maxDiskSize, long diskAlign) {
        this.home = home;
        this.minDiskSize = minDiskSize;
        this.maxDiskSize = maxDiskSize;
        this.diskAlign = diskAlign;
    }

    BackupManager(File home, long exactDiskSize) {
        this(home, exactDiskSize, exactDiskSize, 1L);
    }

    BackupManager(File home) {
        this(home, GuestFiles.MIN_DISK_SIZE, GuestFiles.MAX_DISK_SIZE, GuestFiles.DISK_ALIGN);
    }

    private boolean isAllowedDiskSize(long bytes) {
        return bytes >= minDiskSize && bytes <= maxDiskSize && (bytes % diskAlign) == 0;
    }

    static Map<String, String> sanitizeSettingsForExport(Map<String, String> raw) {
        Map<String, String> safe = new LinkedHashMap<>();
        if (raw == null) return safe;
        String[] allowed = {
                "vm_cpus", "vm_mem_mb", "auto_compose",
                "online", "proxy_mode", "proxy_host", "proxy_port", "registry_mirror",
                "theme_mode", "default_boot_project"
        };
        for (String k : allowed) {
            if (raw.containsKey(k) && raw.get(k) != null) {
                String v = raw.get(k);
                // Strip any credentials if user ever typed user:pass@host
                if ("proxy_host".equals(k) && v.contains("@")) continue;
                safe.put(k, v);
            }
        }
        return safe;
    }

    ExportResult exportToFile(File destZip, Map<String, String> rawSettings,
                              String appVersionName, int appVersionCode) throws IOException {
        File disk = new File(home, "data.img");
        long actualDiskSize = disk.isFile() ? disk.length() : -1;
        if (!isAllowedDiskSize(actualDiskSize)) {
            throw new IOException("数据盘不存在或大小异常，无法导出完整备份");
        }
        if (home.getUsableSpace() < (64L << 20)) {
            throw new IOException("剩余存储空间不足，无法生成临时备份包");
        }

        File tmpZip = new File(home, "backup.partial.zip");
        Files.deleteIfExists(tmpZip.toPath());

        Map<String, String> safeSettings = sanitizeSettingsForExport(rawSettings);
        byte[] settingsBytes = encodeKeyValueFile(safeSettings);

        Map<String, String> fileHashes = new LinkedHashMap<>();
        Map<String, Long> fileSizes = new LinkedHashMap<>();

        try {
            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(tmpZip), 256 * 1024))) {
                zos.setLevel(Deflater.BEST_SPEED);

                // 1. settings.json (flat key=value UTF-8 for zero external JSON dep)
                writeBytesEntry(zos, "settings.tsv", settingsBytes, fileHashes, fileSizes);

                // 2. projects/ directory
                File projectsDir = new File(home, "projects");
                if (projectsDir.isDirectory()) {
                    addProjectsRecursive(zos, projectsDir, "projects", fileHashes, fileSizes);
                }

                // 3. data.img (DEFLATE compresses sparse ext4 zero blocks dramatically)
                writeFileEntry(zos, "data.img", disk, fileHashes, fileSizes);

                // 4. manifest.tsv (must be written last with all file hashes)
                StringBuilder mf = new StringBuilder();
                mf.append("formatVersion\t").append(FORMAT_VERSION).append('\n');
                mf.append("appVersionName\t").append(appVersionName == null ? "unknown" : appVersionName).append('\n');
                mf.append("appVersionCode\t").append(appVersionCode).append('\n');
                mf.append("diskLogicalSize\t").append(actualDiskSize).append('\n');
                mf.append("excludedItems\tsession_token,debug_grants,temp_cache,plaintext_proxy_credentials\n");
                for (Map.Entry<String, String> e : fileHashes.entrySet()) {
                    mf.append("file\t").append(e.getKey()).append('\t')
                      .append(fileSizes.get(e.getKey())).append('\t')
                      .append(e.getValue()).append('\n');
                }
                byte[] manifestBytes = mf.toString().getBytes(StandardCharsets.UTF_8);
                ZipEntry me = new ZipEntry("manifest.tsv");
                zos.putNextEntry(me);
                zos.write(manifestBytes);
                zos.closeEntry();
            }

            // Read-back verification before publishing
            verifyArchiveIntegrity(tmpZip);
            String zipSha = sha256File(tmpZip);

            if (destZip.getParentFile() != null) destZip.getParentFile().mkdirs();
            try {
                Files.move(tmpZip.toPath(), destZip.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFallback) {
                Files.copy(tmpZip.toPath(), destZip.toPath(), StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(tmpZip.toPath());
            }
            return new ExportResult(destZip, zipSha, fileHashes.size(), true);
        } finally {
            Files.deleteIfExists(tmpZip.toPath());
        }
    }

    void verifyArchiveIntegrity(File zipFile) throws IOException {
        try (ZipFile zf = new ZipFile(zipFile)) {
            ZipEntry mfEntry = zf.getEntry("manifest.tsv");
            if (mfEntry == null) throw new IOException("备份包缺少 manifest.tsv");
            String mfText = readSmallEntry(zf, mfEntry);
            ParsedManifest mf = parseManifest(mfText);
            if (mf.formatVersion != FORMAT_VERSION) {
                throw new IOException("不支持的备份格式版本: " + mf.formatVersion);
            }
            if (!isAllowedDiskSize(mf.diskLogicalSize)) {
                throw new IOException("备份数据盘容量超出允许范围（备份 " + GuestFiles.formatDiskSize(mf.diskLogicalSize) + "）");
            }
            ManifestFile diskMf = mf.files.get("data.img");
            if (diskMf == null || diskMf.size != mf.diskLogicalSize) {
                throw new IOException("备份包 data.img 元数据与容量声明不一致");
            }
            Set<String> seen = new HashSet<>();
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                validateZipEntryPath(name);
                if (!seen.add(name)) throw new IOException("备份包存在重复条目: " + name);
            }
            for (Map.Entry<String, ManifestFile> req : mf.files.entrySet()) {
                ZipEntry e = zf.getEntry(req.getKey());
                if (e == null) throw new IOException("备份包缺少文件: " + req.getKey());
                long[] actualLen = new long[1];
                String actualSha = sha256Stream(zf.getInputStream(e), actualLen,
                        "data.img".equals(req.getKey()) ? mf.diskLogicalSize : MAX_SMALL_ENTRY);
                if (actualLen[0] != req.getValue().size || !req.getValue().sha256.equalsIgnoreCase(actualSha)) {
                    throw new IOException("文件校验失败（SHA-256 或大小不匹配）: " + req.getKey());
                }
            }
        }
    }

    ImportResult importFromFile(File sourceZip, boolean allowOverwriteWithoutUndo) throws IOException {
        if (!sourceZip.isFile()) throw new IOException("备份文件不存在");
        File disk = new File(home, "data.img");
        File undoDisk = new File(home, "data.img.undo");
        if (!allowOverwriteWithoutUndo && undoDisk.exists()) {
            throw new IOException("已存在未清理的撤销副本 data.img.undo，请先确认覆盖或清理");
        }

        // Phase 1: Verify entire archive before touching live files
        verifyArchiveIntegrity(sourceZip);

        File stageDir = new File(home, "backup_stage");
        deleteRecursive(stageDir);
        if (!stageDir.mkdirs()) throw new IOException("无法创建恢复暂存目录");

        try {
            ParsedManifest mf;
            Map<String, String> restoredSettings;
            int projectCount = 0;

            try (ZipFile zf = new ZipFile(sourceZip)) {
                mf = parseManifest(readSmallEntry(zf, zf.getEntry("manifest.tsv")));
                if (home.getUsableSpace() < mf.diskLogicalSize + (32L << 20)) {
                    throw new IOException("剩余存储空间不足以安全暂存并恢复 " + GuestFiles.formatDiskSize(mf.diskLogicalSize) + " 数据盘");
                }
                for (Map.Entry<String, ManifestFile> item : mf.files.entrySet()) {
                    String rel = item.getKey();
                    validateZipEntryPath(rel);
                    File target = new File(stageDir, rel);
                    if (!target.getCanonicalPath().startsWith(stageDir.getCanonicalPath() + File.separator)) {
                        throw new IOException("检测到越界路径: " + rel);
                    }
                    if (target.getParentFile() != null) target.getParentFile().mkdirs();
                    long limit = "data.img".equals(rel) ? mf.diskLogicalSize : MAX_SMALL_ENTRY;
                    String sha = copyAndHash(zf.getInputStream(zf.getEntry(rel)), target, limit);
                    if (target.length() != item.getValue().size || !item.getValue().sha256.equalsIgnoreCase(sha)) {
                        throw new IOException("暂存文件校验失败: " + rel);
                    }
                    if (rel.startsWith("projects/") && rel.endsWith("/compose.yml")) projectCount++;
                }
            }

            File stagedSettings = new File(stageDir, "settings.tsv");
            restoredSettings = stagedSettings.isFile()
                    ? decodeKeyValueFile(Files.readAllBytes(stagedSettings.toPath()))
                    : new LinkedHashMap<>();

            File stagedDisk = new File(stageDir, "data.img");
            if (!stagedDisk.isFile() || stagedDisk.length() != mf.diskLogicalSize) {
                throw new IOException("备份包缺少完整 data.img");
            }

            // Phase 2: Create undo snapshot of current environment (unless skipped)
            boolean createdUndo = false;
            File projectsDir = new File(home, "projects");
            File projectsUndo = new File(home, "projects.undo");
            if (!allowOverwriteWithoutUndo) {
                if (disk.isFile()) {
                    Files.createLink(undoDisk.toPath(), disk.toPath());
                    createdUndo = true;
                }
                deleteRecursive(projectsUndo);
                if (projectsDir.isDirectory()) {
                    copyDirectory(projectsDir, projectsUndo);
                }
            }

            // Phase 3: Atomic generation commit (disk + projects)
            Files.move(stagedDisk.toPath(), disk.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            File stagedProjects = new File(stageDir, "projects");
            deleteRecursive(projectsDir);
            if (stagedProjects.isDirectory()) {
                Files.move(stagedProjects.toPath(), projectsDir.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            // Clear stale legacy project.img so GuestFiles re-syncs from active project
            Files.deleteIfExists(new File(home, "project.img").toPath());

            return new ImportResult(restoredSettings, projectCount, mf.appVersionName, createdUndo, mf.diskLogicalSize);
        } finally {
            deleteRecursive(stageDir);
        }
    }

    private static void validateZipEntryPath(String name) throws IOException {
        if (name == null || name.isEmpty() || name.startsWith("/") || name.startsWith("\\") || name.contains("..")) {
            throw new IOException("非法归档路径: " + name);
        }
        if (name.contains(":")) throw new IOException("非法归档路径: " + name);
    }

    private static void addProjectsRecursive(ZipOutputStream zos, File dir, String prefix,
                                             Map<String, String> hashes, Map<String, Long> sizes) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File f : children) {
            if (Files.isSymbolicLink(f.toPath())) continue;
            String entryName = prefix + "/" + f.getName();
            if (f.isDirectory()) {
                addProjectsRecursive(zos, f, entryName, hashes, sizes);
            } else if (f.isFile() && !f.getName().endsWith(".tmp")) {
                writeFileEntry(zos, entryName, f, hashes, sizes);
            }
        }
    }

    private static void writeBytesEntry(ZipOutputStream zos, String name, byte[] bytes,
                                        Map<String, String> hashes, Map<String, Long> sizes) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(bytes);
        zos.closeEntry();
        hashes.put(name, FileGuard.sha256Hex(bytes));
        sizes.put(name, (long) bytes.length);
    }

    private static void writeFileEntry(ZipOutputStream zos, String name, File file,
                                       Map<String, String> hashes, Map<String, Long> sizes) throws IOException {
        MessageDigest md = sha256Digest();
        long total = 0;
        zos.putNextEntry(new ZipEntry(name));
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 256 * 1024)) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
                zos.write(buf, 0, n);
                total += n;
            }
        }
        zos.closeEntry();
        hashes.put(name, toHex(md.digest()));
        sizes.put(name, total);
    }

    private static String copyAndHash(InputStream in, File target, long maxBytes) throws IOException {
        MessageDigest md = sha256Digest();
        long total = 0;
        try (InputStream bin = new BufferedInputStream(in, 256 * 1024);
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = bin.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("归档条目超过允许大小上限");
                md.update(buf, 0, n);
                out.write(buf, 0, n);
            }
            out.getFD().sync();
        }
        return toHex(md.digest());
    }

    private static String sha256Stream(InputStream in, long[] outLen, long maxBytes) throws IOException {
        MessageDigest md = sha256Digest();
        long total = 0;
        try (InputStream bin = new BufferedInputStream(in, 256 * 1024)) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = bin.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("归档条目超过允许大小上限");
                md.update(buf, 0, n);
            }
        }
        outLen[0] = total;
        return toHex(md.digest());
    }

    private static String sha256File(File f) throws IOException {
        long[] len = new long[1];
        return sha256Stream(new FileInputStream(f), len, Long.MAX_VALUE);
    }

    private static String readSmallEntry(ZipFile zf, ZipEntry e) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (InputStream in = zf.getInputStream(e)) {
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_SMALL_ENTRY) throw new IOException("manifest 过大");
                baos.write(buf, 0, n);
            }
        }
        return baos.toString("UTF-8");
    }

    private static byte[] encodeKeyValueFile(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            String k = e.getKey().replace('\t', ' ').replace('\n', ' ');
            String v = e.getValue().replace('\t', ' ').replace('\n', ' ');
            sb.append(k).append('\t').append(v).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, String> decodeKeyValueFile(byte[] bytes) {
        Map<String, String> map = new LinkedHashMap<>();
        String text = new String(bytes, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab > 0) map.put(line.substring(0, tab).trim(), line.substring(tab + 1).trim());
        }
        return map;
    }

    private static final class ManifestFile {
        final long size;
        final String sha256;
        ManifestFile(long size, String sha256) { this.size = size; this.sha256 = sha256; }
    }

    private static final class ParsedManifest {
        int formatVersion;
        String appVersionName = "";
        long diskLogicalSize;
        final Map<String, ManifestFile> files = new LinkedHashMap<>();
    }

    private static ParsedManifest parseManifest(String text) throws IOException {
        ParsedManifest mf = new ParsedManifest();
        for (String line : text.split("\n")) {
            String[] p = line.split("\t", -1);
            if (p.length < 2) continue;
            switch (p[0]) {
                case "formatVersion": mf.formatVersion = Integer.parseInt(p[1].trim()); break;
                case "appVersionName": mf.appVersionName = p[1].trim(); break;
                case "diskLogicalSize": mf.diskLogicalSize = Long.parseLong(p[1].trim()); break;
                case "file":
                    if (p.length >= 4) mf.files.put(p[1].trim(), new ManifestFile(Long.parseLong(p[2].trim()), p[3].trim()));
                    break;
            }
        }
        if (mf.files.isEmpty()) throw new IOException("manifest 无有效文件条目");
        return mf;
    }

    private static void copyDirectory(File src, File dst) throws IOException {
        if (!dst.mkdirs() && !dst.isDirectory()) throw new IOException();
        File[] list = src.listFiles();
        if (list == null) return;
        for (File f : list) {
            File target = new File(dst, f.getName());
            if (f.isDirectory()) copyDirectory(f, target);
            else Files.copy(f.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private static MessageDigest sha256Digest() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IOException(e); }
    }

    private static String toHex(byte[] sum) {
        StringBuilder sb = new StringBuilder(64);
        for (byte b : sum) {
            int v = b & 255;
            sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }
}
