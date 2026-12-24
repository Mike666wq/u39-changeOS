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

    enum BackupScope {
        INSTANCE("实例完整备份"),
        PROJECTS_ONLY("仅项目与配置备份"),
        GLOBAL("全局多实例备份");
        final String label;
        BackupScope(String label) { this.label = label; }
        static BackupScope fromString(String s) {
            if ("PROJECTS_ONLY".equalsIgnoreCase(s)) return PROJECTS_ONLY;
            if ("GLOBAL".equalsIgnoreCase(s)) return GLOBAL;
            return INSTANCE;
        }
    }

    static final class BackupPreview {
        final int formatVersion;
        final BackupScope scope;
        final String sourceAppVersion;
        final String sourceInstanceId;
        final String sourceInstanceName;
        final long diskLogicalSize;
        final int fileCount;
        final int projectCount;
        final boolean containsBusinessData;
        final String encryptionMode;
        final String summary;

        BackupPreview(int formatVersion, BackupScope scope, String sourceAppVersion,
                      String sourceInstanceId, String sourceInstanceName,
                      long diskLogicalSize, int fileCount, int projectCount,
                      boolean containsBusinessData, String encryptionMode, String summary) {
            this.formatVersion = formatVersion;
            this.scope = scope;
            this.sourceAppVersion = sourceAppVersion;
            this.sourceInstanceId = sourceInstanceId;
            this.sourceInstanceName = sourceInstanceName;
            this.diskLogicalSize = diskLogicalSize;
            this.fileCount = fileCount;
            this.projectCount = projectCount;
            this.containsBusinessData = containsBusinessData;
            this.encryptionMode = encryptionMode;
            this.summary = summary;
        }
    }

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
        final String targetInstanceId;

        ImportResult(Map<String, String> settings, int restoredProjects, String sourceAppVersion, boolean createdUndo, long restoredDiskBytes) {
            this(settings, restoredProjects, sourceAppVersion, createdUndo, restoredDiskBytes, InstanceStore.DEFAULT_ID);
        }

        ImportResult(Map<String, String> settings, int restoredProjects, String sourceAppVersion, boolean createdUndo, long restoredDiskBytes, String targetInstanceId) {
            this.settings = settings;
            this.restoredProjects = restoredProjects;
            this.sourceAppVersion = sourceAppVersion;
            this.createdUndo = createdUndo;
            this.restoredDiskBytes = restoredDiskBytes;
            this.targetInstanceId = targetInstanceId == null ? InstanceStore.DEFAULT_ID : targetInstanceId;
        }
    }

    private final File home;
    private final File instanceDir;
    private final long minDiskSize;
    private final long maxDiskSize;
    private final long diskAlign;

    BackupManager(File home, File instanceDir, long minDiskSize, long maxDiskSize, long diskAlign) {
        this.home = home;
        this.instanceDir = instanceDir != null ? instanceDir : home;
        this.minDiskSize = minDiskSize;
        this.maxDiskSize = maxDiskSize;
        this.diskAlign = diskAlign;
    }

    BackupManager(File home, long minDiskSize, long maxDiskSize, long diskAlign) {
        this(home, home, minDiskSize, maxDiskSize, diskAlign);
    }

    BackupManager(File home, long exactDiskSize) {
        this(home, home, exactDiskSize, exactDiskSize, 1L);
    }

    BackupManager(File home) {
        this(home, home, GuestFiles.MIN_DISK_SIZE, GuestFiles.MAX_DISK_SIZE, GuestFiles.DISK_ALIGN);
    }

    static BackupManager forContext(InstanceContext ctx) {
        return new BackupManager(ctx.homeDir, ctx.instanceDir,
                GuestFiles.MIN_DISK_SIZE, GuestFiles.MAX_DISK_SIZE, GuestFiles.DISK_ALIGN);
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
        return exportScoped(destZip, BackupScope.INSTANCE, null, rawSettings, appVersionName, appVersionCode);
    }

    ExportResult exportScoped(File destZip, BackupScope scope, InstanceContext ctx,
                              Map<String, String> rawSettings,
                              String appVersionName, int appVersionCode) throws IOException {
        BackupScope safeScope = scope != null ? scope : BackupScope.INSTANCE;
        File targetInstDir = ctx != null ? ctx.instanceDir : instanceDir;
        File disk = new File(targetInstDir, "data.img");
        long actualDiskSize = 0L;
        if (safeScope == BackupScope.INSTANCE) {
            actualDiskSize = disk.isFile() ? disk.length() : -1L;
            if (!isAllowedDiskSize(actualDiskSize)) {
                throw new IOException("当前实例数据盘不存在或大小异常，无法导出实例备份");
            }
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
        boolean hasBizData = safeScope != BackupScope.PROJECTS_ONLY;

        try {
            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(tmpZip), 256 * 1024))) {
                zos.setLevel(Deflater.BEST_SPEED);

                writeBytesEntry(zos, "settings.tsv", settingsBytes, fileHashes, fileSizes);

                if (safeScope == BackupScope.GLOBAL) {
                    File pf = new File(home, "ports.tsv");
                    if (pf.isFile()) writeFileEntry(zos, "ports.tsv", pf, fileHashes, fileSizes);
                    File pfLegacy = new File(home, "port_forwards.tsv");
                    if (pfLegacy.isFile()) writeFileEntry(zos, "port_forwards.tsv", pfLegacy, fileHashes, fileSizes);
                    File instRoot = new File(home, "instances");
                    File reg = new File(instRoot, "registry.tsv");
                    if (reg.isFile()) writeFileEntry(zos, "instances/registry.tsv", reg, fileHashes, fileSizes);
                    File act = new File(instRoot, "active");
                    if (act.isFile()) writeFileEntry(zos, "instances/active", act, fileHashes, fileSizes);
                    File defProjects = new File(home, "projects");
                    if (defProjects.isDirectory()) addProjectsRecursive(zos, defProjects, "projects", fileHashes, fileSizes);
                    File defDisk = new File(home, "data.img");
                    if (defDisk.isFile() && isAllowedDiskSize(defDisk.length())) {
                        writeFileEntry(zos, "data.img", defDisk, fileHashes, fileSizes);
                        actualDiskSize += defDisk.length();
                    }
                    File[] subInsts = instRoot.listFiles();
                    if (subInsts != null) {
                        Arrays.sort(subInsts, Comparator.comparing(File::getName));
                        for (File sub : subInsts) {
                            if (!sub.isDirectory() || !InstanceStore.isValidId(sub.getName())) continue;
                            File spf = new File(sub, "ports.tsv");
                            if (spf.isFile()) writeFileEntry(zos, "instances/" + sub.getName() + "/ports.tsv", spf, fileHashes, fileSizes);
                            File sp = new File(sub, "projects");
                            if (sp.isDirectory()) addProjectsRecursive(zos, sp, "instances/" + sub.getName() + "/projects", fileHashes, fileSizes);
                            File sd = new File(sub, "data.img");
                            if (sd.isFile() && isAllowedDiskSize(sd.length())) {
                                writeFileEntry(zos, "instances/" + sub.getName() + "/data.img", sd, fileHashes, fileSizes);
                                actualDiskSize += sd.length();
                            }
                        }
                    }
                } else {
                    File projectsDir = new File(targetInstDir, "projects");
                    if (projectsDir.isDirectory()) {
                        addProjectsRecursive(zos, projectsDir, "projects", fileHashes, fileSizes);
                    }
                    if (safeScope == BackupScope.INSTANCE) {
                        writeFileEntry(zos, "data.img", disk, fileHashes, fileSizes);
                    }
                }

                String instId = ctx != null ? ctx.instanceId : (targetInstDir.equals(home) ? InstanceStore.DEFAULT_ID : targetInstDir.getName());
                String instName = ctx != null ? ctx.displayName : (InstanceStore.DEFAULT_ID.equals(instId) ? "默认实例" : instId);
                StringBuilder mf = new StringBuilder();
                mf.append("formatVersion\t").append(FORMAT_VERSION).append('\n');
                mf.append("backupScope\t").append(safeScope.name()).append('\n');
                mf.append("instanceId\t").append(instId).append('\n');
                mf.append("instanceName\t").append(instName.replace('\t', ' ').replace('\n', ' ')).append('\n');
                mf.append("containsBusinessData\t").append(hasBizData).append('\n');
                mf.append("encryption\tnone\n");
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

    BackupPreview inspectArchive(File zipFile) throws IOException {
        ParsedManifest mf = verifyArchiveIntegrityInternal(zipFile);
        int projectCount = 0;
        for (String rel : mf.files.keySet()) {
            if (rel.endsWith("/compose.yml")) projectCount++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("备份类型：").append(mf.scope.label).append('\n');
        sb.append("来源版本：").append(mf.appVersionName.isEmpty() ? "未知" : mf.appVersionName).append('\n');
        sb.append("来源实例：").append(mf.instanceName).append(" (").append(mf.instanceId).append(")\n");
        if (mf.diskLogicalSize > 0) {
            sb.append("数据盘逻辑容量：").append(GuestFiles.formatDiskSize(mf.diskLogicalSize)).append('\n');
        }
        sb.append("包含文件：").append(mf.files.size()).append(" 个（Compose 项目 ").append(projectCount).append(" 个）\n");
        sb.append("含业务数据：").append(mf.containsBusinessData ? "是（含 data.img / 业务数据）" : "否（仅配置与 YAML）").append('\n');
        sb.append("加密状态：").append("none".equalsIgnoreCase(mf.encryptionMode) ? "未加密（预留扩展接口）" : mf.encryptionMode).append('\n');
        sb.append("完整性校验：全部 SHA-256 校验通过");
        return new BackupPreview(mf.formatVersion, mf.scope, mf.appVersionName,
                mf.instanceId, mf.instanceName, mf.diskLogicalSize,
                mf.files.size(), projectCount, mf.containsBusinessData, mf.encryptionMode, sb.toString());
    }

    void verifyArchiveIntegrity(File zipFile) throws IOException {
        verifyArchiveIntegrityInternal(zipFile);
    }

    private ParsedManifest verifyArchiveIntegrityInternal(File zipFile) throws IOException {
        try (ZipFile zf = new ZipFile(zipFile)) {
            ZipEntry mfEntry = zf.getEntry("manifest.tsv");
            if (mfEntry == null) throw new IOException("备份包缺少 manifest.tsv");
            String mfText = readSmallEntry(zf, mfEntry);
            ParsedManifest mf = parseManifest(mfText);
            if (mf.formatVersion != FORMAT_VERSION) {
                throw new IOException("不支持的备份格式版本: " + mf.formatVersion);
            }
            if (mf.scope == BackupScope.INSTANCE) {
                if (!isAllowedDiskSize(mf.diskLogicalSize)) {
                    throw new IOException("备份数据盘容量超出允许范围（备份 " + GuestFiles.formatDiskSize(mf.diskLogicalSize) + "）");
                }
                ManifestFile diskMf = mf.files.get("data.img");
                if (diskMf == null || diskMf.size != mf.diskLogicalSize) {
                    throw new IOException("备份包 data.img 元数据与容量声明不一致");
                }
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
                boolean isDisk = "data.img".equals(req.getKey()) || req.getKey().endsWith("/data.img");
                long limit = isDisk ? Math.max(req.getValue().size, mf.diskLogicalSize) : MAX_SMALL_ENTRY;
                if (isDisk && !isAllowedDiskSize(req.getValue().size)) {
                    throw new IOException("备份数据盘条目大小非法: " + req.getKey());
                }
                long[] actualLen = new long[1];
                String actualSha = sha256Stream(zf.getInputStream(e), actualLen, limit);
                if (actualLen[0] != req.getValue().size || !req.getValue().sha256.equalsIgnoreCase(actualSha)) {
                    throw new IOException("文件校验失败（SHA-256 或大小不匹配）: " + req.getKey());
                }
            }
            return mf;
        }
    }

    ImportResult importAsNewInstance(File sourceZip, InstanceStore store, String newInstanceName,
                                     int defaultCpus, int defaultMemMb) throws IOException {
        BackupPreview preview = inspectArchive(sourceZip);
        if (preview.scope == BackupScope.GLOBAL) {
            throw new IOException("全局多实例备份不支持恢复为单个新实例");
        }
        String name = (newInstanceName == null || newInstanceName.trim().isEmpty())
                ? (preview.sourceInstanceName + " (恢复)") : newInstanceName.trim();
        InstanceStore.InstanceSpec created = store.createInstance(
                name, DistroStore.BUILTIN_ALPINE_ID, defaultCpus, defaultMemMb, defaultCpus, defaultMemMb);
        try {
            File newDir = store.instanceDir(created.id);
            BackupManager targetBm = new BackupManager(home, newDir, minDiskSize, maxDiskSize, diskAlign);
            ImportResult ir = targetBm.importFromFile(sourceZip, true);
            return new ImportResult(ir.settings, ir.restoredProjects, ir.sourceAppVersion, false, ir.restoredDiskBytes, created.id);
        } catch (IOException e) {
            try { store.deleteInstance(created.id, false, defaultCpus, defaultMemMb); } catch (Exception ignored) { }
            throw e;
        }
    }

    static boolean isAllowedGlobalEntry(String rel) {
        if (rel == null || rel.isEmpty()) return false;
        if ("settings.tsv".equals(rel) || "ports.tsv".equals(rel) || "port_forwards.tsv".equals(rel) || "data.img".equals(rel)
                || "instances/registry.tsv".equals(rel) || "instances/active".equals(rel)) {
            return true;
        }
        if (rel.startsWith("projects/") && rel.length() > "projects/".length()) {
            return true;
        }
        if (rel.startsWith("instances/")) {
            String rest = rel.substring("instances/".length());
            int slash = rest.indexOf('/');
            if (slash <= 0 || slash >= rest.length() - 1) return false;
            String instId = rest.substring(0, slash);
            if (!InstanceStore.isValidId(instId)) return false;
            String sub = rest.substring(slash + 1);
            return "data.img".equals(sub) || "ports.tsv".equals(sub) || "port_forwards.tsv".equals(sub)
                    || (sub.startsWith("projects/") && sub.length() > "projects/".length());
        }
        return false;
    }

    private static void moveWithFallback(File src, File dst) throws IOException {
        if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicFail) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** v6.3.1 Atomic global multi-instance restore with rollback protection (global_backup.undo). */
    ImportResult importGlobal(File sourceZip, boolean allowOverwriteUndo) throws IOException {
        if (sourceZip == null || !sourceZip.isFile()) throw new IOException("备份文件不存在");
        if (!home.isDirectory() && !home.mkdirs()) throw new IOException("无法创建主数据目录");
        File undoDir = new File(home, "global_backup.undo");
        if (!allowOverwriteUndo && undoDir.exists()) {
            throw new IOException("已存在未清理的全局撤销备份 global_backup.undo，请先清理或确认覆盖");
        }
        ParsedManifest mf = verifyArchiveIntegrityInternal(sourceZip);
        if (mf.scope != BackupScope.GLOBAL) {
            throw new IOException("该归档不是全局多实例备份（实际范围：" + mf.scope.name() + "）");
        }
        long requiredSpace = mf.diskLogicalSize > 0 ? mf.diskLogicalSize + (64L << 20) : (32L << 20);
        if (home.getUsableSpace() < requiredSpace) {
            throw new IOException("剩余存储空间不足以安全暂存并恢复全局多实例备份");
        }
        File stageDir = new File(home, "global_backup_stage");
        deleteRecursive(stageDir);
        if (!stageDir.mkdirs()) throw new IOException("无法创建全局恢复暂存目录");
        try {
            int projectCount = 0;
            try (ZipFile zf = new ZipFile(sourceZip)) {
                for (Map.Entry<String, ManifestFile> item : mf.files.entrySet()) {
                    String rel = item.getKey();
                    validateZipEntryPath(rel);
                    if (!isAllowedGlobalEntry(rel)) {
                        throw new IOException("全局备份包含不允许的路径: " + rel);
                    }
                    File target = new File(stageDir, rel);
                    if (!target.getCanonicalPath().startsWith(stageDir.getCanonicalPath() + File.separator)) {
                        throw new IOException("检测到越界路径: " + rel);
                    }
                    if (target.getParentFile() != null) target.getParentFile().mkdirs();
                    boolean isDisk = "data.img".equals(rel) || rel.endsWith("/data.img");
                    long limit = isDisk ? Math.max(item.getValue().size, mf.diskLogicalSize) : MAX_SMALL_ENTRY;
                    ZipEntry ze = zf.getEntry(rel);
                    if (ze == null) throw new IOException("备份包缺少条目: " + rel);
                    String sha = copyAndHash(zf.getInputStream(ze), target, limit);
                    if (target.length() != item.getValue().size || !item.getValue().sha256.equalsIgnoreCase(sha)) {
                        throw new IOException("暂存文件校验失败: " + rel);
                    }
                    if ((rel.startsWith("projects/") || rel.contains("/projects/")) && rel.endsWith("/compose.yml")) {
                        projectCount++;
                    }
                }
            }
            File stagedSettings = new File(stageDir, "settings.tsv");
            Map<String, String> restoredSettings = stagedSettings.isFile()
                    ? decodeKeyValueFile(Files.readAllBytes(stagedSettings.toPath()))
                    : new LinkedHashMap<>();

            deleteRecursive(undoDir);
            if (!undoDir.mkdirs()) throw new IOException("无法创建全局撤销目录");
            String[] managed = new String[]{"instances", "projects", "data.img", "ports.tsv", "port_forwards.tsv"};
            List<String> backedUp = new ArrayList<>();
            try {
                for (String name : managed) {
                    File cur = new File(home, name);
                    if (cur.exists()) {
                        moveWithFallback(cur, new File(undoDir, name));
                        backedUp.add(name);
                    }
                }
                for (String name : managed) {
                    File staged = new File(stageDir, name);
                    if (staged.exists()) {
                        moveWithFallback(staged, new File(home, name));
                    }
                }
            } catch (IOException swapErr) {
                for (String name : managed) {
                    deleteRecursive(new File(home, name));
                }
                for (String name : backedUp) {
                    File saved = new File(undoDir, name);
                    if (saved.exists()) {
                        try { moveWithFallback(saved, new File(home, name)); } catch (IOException ignored) { }
                    }
                }
                throw new IOException("全局恢复切换失败（已自动回滚原环境）: " + swapErr.getMessage(), swapErr);
            }
            boolean createdUndo = !backedUp.isEmpty();
            if (!createdUndo) deleteRecursive(undoDir);
            Files.deleteIfExists(new File(home, "project.img").toPath());
            File instRoot = new File(home, "instances");
            File[] subs = instRoot.listFiles();
            if (subs != null) {
                for (File sub : subs) {
                    if (sub.isDirectory()) Files.deleteIfExists(new File(sub, "project.img").toPath());
                }
            }
            return new ImportResult(restoredSettings, projectCount, mf.appVersionName, createdUndo, mf.diskLogicalSize, "global");
        } finally {
            deleteRecursive(stageDir);
        }
    }

    /** v6.4 Checks whether a global multi-instance undo backup exists in home/global_backup.undo. */
    static boolean hasGlobalUndo(File home) {
        if (home == null) return false;
        File undo = new File(home, "global_backup.undo");
        if (!undo.isDirectory()) return false;
        String[] ch = undo.list();
        return ch != null && ch.length > 0;
    }

    static long globalUndoSizeBytes(File home) {
        if (home == null) return 0L;
        return dirSizeRecursive(new File(home, "global_backup.undo"));
    }

    private static long dirSizeRecursive(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        long sum = 0L;
        File[] ch = f.listFiles();
        if (ch != null) {
            for (File c : ch) sum += dirSizeRecursive(c);
        }
        return sum;
    }

    static void clearGlobalUndo(File home) {
        if (home == null) return;
        deleteRecursive(new File(home, "global_backup.undo"));
    }

    /** v6.4 Restores home/global_backup.undo back to home and removes the undo folder. */
    static void rollbackGlobalUndo(File home) throws IOException {
        if (!hasGlobalUndo(home)) throw new IOException("不存在可回退的全局撤销副本 global_backup.undo");
        File undoDir = new File(home, "global_backup.undo");
        String[] managed = new String[]{"instances", "projects", "data.img", "ports.tsv", "port_forwards.tsv"};
        for (String name : managed) {
            deleteRecursive(new File(home, name));
            File saved = new File(undoDir, name);
            if (saved.exists()) {
                moveWithFallback(saved, new File(home, name));
            }
        }
        Files.deleteIfExists(new File(home, "project.img").toPath());
        deleteRecursive(undoDir);
    }

    ImportResult importFromFile(File sourceZip, boolean allowOverwriteWithoutUndo) throws IOException {
        if (!sourceZip.isFile()) throw new IOException("备份文件不存在");
        if (!instanceDir.isDirectory() && !instanceDir.mkdirs()) throw new IOException("无法创建实例目录");
        File disk = new File(instanceDir, "data.img");
        File undoDisk = new File(instanceDir, "data.img.undo");
        if (!allowOverwriteWithoutUndo && undoDisk.exists()) {
            throw new IOException("已存在未清理的撤销副本 data.img.undo，请先确认覆盖或清理");
        }

        ParsedManifest mf = verifyArchiveIntegrityInternal(sourceZip);
        if (mf.scope == BackupScope.GLOBAL) {
            throw new IOException("当前导入入口仅支持单实例/项目备份，请勿将全局多实例包覆盖到单实例");
        }

        File stageDir = new File(instanceDir, "backup_stage");
        deleteRecursive(stageDir);
        if (!stageDir.mkdirs()) throw new IOException("无法创建恢复暂存目录");

        try {
            Map<String, String> restoredSettings;
            int projectCount = 0;

            try (ZipFile zf = new ZipFile(sourceZip)) {
                if (mf.diskLogicalSize > 0 && instanceDir.getUsableSpace() < mf.diskLogicalSize + (32L << 20)) {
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
            if (mf.scope == BackupScope.INSTANCE && (!stagedDisk.isFile() || stagedDisk.length() != mf.diskLogicalSize)) {
                throw new IOException("备份包缺少完整 data.img");
            }

            boolean createdUndo = false;
            File projectsDir = new File(instanceDir, "projects");
            File projectsUndo = new File(instanceDir, "projects.undo");
            if (!allowOverwriteWithoutUndo) {
                if (mf.scope == BackupScope.INSTANCE && disk.isFile()) {
                    try {
                        Files.createLink(undoDisk.toPath(), disk.toPath());
                        createdUndo = true;
                    } catch (IOException | UnsupportedOperationException | SecurityException linkFallback) {
                        Files.move(disk.toPath(), undoDisk.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                        createdUndo = true;
                    }
                }
                deleteRecursive(projectsUndo);
                if (projectsDir.isDirectory()) {
                    copyDirectory(projectsDir, projectsUndo);
                }
            }

            if (mf.scope == BackupScope.INSTANCE) {
                try {
                    Files.move(stagedDisk.toPath(), disk.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException moveErr) {
                    if (createdUndo && !disk.exists() && undoDisk.exists()) {
                        try { Files.move(undoDisk.toPath(), disk.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); } catch (IOException ignored) { }
                    }
                    throw moveErr;
                }
            }
            File stagedProjects = new File(stageDir, "projects");
            deleteRecursive(projectsDir);
            if (stagedProjects.isDirectory()) {
                Files.move(stagedProjects.toPath(), projectsDir.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.deleteIfExists(new File(instanceDir, "project.img").toPath());

            String targetId = instanceDir.equals(home) ? InstanceStore.DEFAULT_ID : instanceDir.getName();
            return new ImportResult(restoredSettings, projectCount, mf.appVersionName, createdUndo, mf.diskLogicalSize, targetId);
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
        BackupScope scope = BackupScope.INSTANCE;
        String instanceId = InstanceStore.DEFAULT_ID;
        String instanceName = "默认实例";
        boolean containsBusinessData = true;
        String encryptionMode = "none";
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
                case "backupScope": mf.scope = BackupScope.fromString(p[1].trim()); break;
                case "instanceId": mf.instanceId = p[1].trim(); break;
                case "instanceName": mf.instanceName = p[1].trim(); break;
                case "containsBusinessData": mf.containsBusinessData = "true".equalsIgnoreCase(p[1].trim()); break;
                case "encryption": mf.encryptionMode = p[1].trim(); break;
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

    // ---- 3.6 Standalone Read-Only Backup Archive Integrity Verifier ----

    static final class VerifyReport {
        final boolean valid;
        final int checkedFiles;
        final List<String> missingFiles;
        final List<String> mismatchedFiles;
        final String summary;

        VerifyReport(boolean valid, int checkedFiles, List<String> missingFiles,
                     List<String> mismatchedFiles, String summary) {
            this.valid = valid;
            this.checkedFiles = checkedFiles;
            this.missingFiles = missingFiles == null ? Collections.emptyList() : Collections.unmodifiableList(missingFiles);
            this.mismatchedFiles = mismatchedFiles == null ? Collections.emptyList() : Collections.unmodifiableList(mismatchedFiles);
            this.summary = summary == null ? "" : summary;
        }
    }

    /**
     * 3.6 Read-only ZIP backup integrity auditor. Parses manifest.txt and re-hashes every listed
     * archive entry against its recorded SHA-256 without touching any live disk or staging dir.
     */
    static VerifyReport auditArchiveIntegrity(File archiveFile) {
        if (archiveFile == null || !archiveFile.isFile()) {
            return new VerifyReport(false, 0, Collections.emptyList(), Collections.emptyList(), "备份文件不存在");
        }
        List<String> missing = new ArrayList<>();
        List<String> mismatched = new ArrayList<>();
        int checked = 0;
        try (ZipFile zf = new ZipFile(archiveFile)) {
            ZipEntry me = zf.getEntry("manifest.tsv");
            if (me == null) {
                return new VerifyReport(false, 0, Collections.singletonList("manifest.tsv"), Collections.emptyList(),
                        "备份包缺少 manifest.tsv 清单");
            }
            String manifestText;
            try (InputStream in = zf.getInputStream(me)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (baos.size() + n > MAX_SMALL_ENTRY) throw new IOException("manifest 过大");
                    baos.write(buf, 0, n);
                }
                manifestText = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            }
            ParsedManifest mf = parseManifest(manifestText);
            for (Map.Entry<String, ManifestFile> e : mf.files.entrySet()) {
                String path = e.getKey();
                ManifestFile expected = e.getValue();
                ZipEntry ze = zf.getEntry(path);
                if (ze == null) {
                    missing.add(path);
                    continue;
                }
                MessageDigest md = sha256Digest();
                long total = 0L;
                try (InputStream in = zf.getInputStream(ze)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        md.update(buf, 0, n);
                        total += n;
                    }
                }
                checked++;
                String actualSha = toHex(md.digest());
                if (total != expected.size || !actualSha.equalsIgnoreCase(expected.sha256)) {
                    mismatched.add(path);
                }
            }
            boolean ok = missing.isEmpty() && mismatched.isEmpty() && checked > 0;
            String msg = ok
                    ? ("完整性校验通过：全部 " + checked + " 个文件 SHA-256 与长度完全匹配")
                    : ("完整性校验失败：缺失 " + missing.size() + " 项，篡改/损坏 " + mismatched.size() + " 项");
            return new VerifyReport(ok, checked, missing, mismatched, msg);
        } catch (Exception e) {
            return new VerifyReport(false, checked, missing, mismatched, "校验异常: " + e.getMessage());
        }
    }
}
