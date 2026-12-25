package local.u39.containers;

import java.util.*;

/**
 * Pure Java helpers & safety guards for the 2.6 Lightweight File Manager:
 * - 6 categorized storage locations
 * - Strict protection against mutating Docker internal metadata or OS root paths
 * - Shell command builders for rename, copy, move, search, stat, compress (.tar.gz), extract
 */
final class FileManagerOps {
    private FileManagerOps() {}

    static final class StorageLocation {
        final String id;
        final String label;
        final String path;
        final String desc;
        final boolean autoCreate;

        StorageLocation(String id, String label, String path, String desc, boolean autoCreate) {
            this.id = id;
            this.label = label;
            this.path = path;
            this.desc = desc;
            this.autoCreate = autoCreate;
        }
    }

    static List<StorageLocation> storageLocations() {
        List<StorageLocation> out = new ArrayList<>();
        out.add(new StorageLocation("persist", "持久数据", "/persist", "Linux 持久盘根目录", false));
        out.add(new StorageLocation("apps", "应用数据", "/persist/apps", "各容器独立业务数据目录", true));
        out.add(new StorageLocation("compose", "Compose 项目", "/persist/compose", "编排 YAML 与项目配置目录", true));
        out.add(new StorageLocation("workspace", "开发工作空间", "/persist/workspace", "代码与开发项目持久目录", true));
        out.add(new StorageLocation("shared", "共享交换目录", "/persist/shared", "Android 与 Linux 共享交换目录", true));
        out.add(new StorageLocation("tmp", "临时文件", "/tmp", "重启清空的内存临时目录", false));
        return out;
    }

    /** Normalize a Linux absolute path by collapsing redundant slashes, '.' and '..' segments. */
    static String normalizePath(String path) {
        if (path == null) return "";
        String p = path.trim().replace('\\', '/');
        if (p.isEmpty()) return "";
        boolean abs = p.startsWith("/");
        Deque<String> stack = new ArrayDeque<>();
        for (String seg : p.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!stack.isEmpty() && !"..".equals(stack.peekLast())) {
                    stack.removeLast();
                } else if (!abs) {
                    stack.addLast("..");
                }
            } else {
                stack.addLast(seg);
            }
        }
        StringBuilder sb = new StringBuilder();
        if (abs) sb.append('/');
        boolean first = true;
        for (String seg : stack) {
            if (!first) sb.append('/');
            sb.append(seg);
            first = false;
        }
        return sb.toString();
    }

    /**
     * Protect Docker internal metadata & critical system directories from destructive file manager
     * actions (delete, rename, move, overwrite).
     */
    static boolean isProtectedPath(String rawPath) {
        String p = normalizePath(rawPath);
        if (p.isEmpty() || !p.startsWith("/")) return true;
        if ("/".equals(p) || "/persist".equals(p) || "/tmp".equals(p)) return true;
        // System root directories
        String[] sysPrefixes = { "/bin", "/sbin", "/usr", "/etc", "/lib", "/lib64", "/proc", "/sys", "/dev", "/run", "/var/lib/docker" };
        for (String sp : sysPrefixes) {
            if (p.equals(sp) || p.startsWith(sp + "/")) return true;
        }
        // Docker internal metadata under /persist/docker
        if (p.equals("/persist/docker")) return true;
        String[] dockerInternal = {
                "/persist/docker/overlay2",
                "/persist/docker/containers",
                "/persist/docker/image",
                "/persist/docker/network",
                "/persist/docker/buildkit",
                "/persist/docker/plugins",
                "/persist/docker/runtimes",
                "/persist/docker/swarm",
                "/persist/docker/tmp",
                "/persist/docker/trust",
                "/persist/docker/engine-id",
                "/persist/docker/volumes/metadata.db",
                "/persist/docker/volumes/backingFsBlockDev"
        };
        for (String dp : dockerInternal) {
            if (p.equals(dp) || p.startsWith(dp + "/")) return true;
        }
        return false;
    }

    /** Validate a simple file/folder name (no path traversal or slashes). */
    static String validateName(String name) {
        if (name == null || name.trim().isEmpty()) return "名称不能为空";
        String t = name.trim();
        if (t.contains("/") || t.contains("\\") || ".".equals(t) || "..".equals(t)) {
            return "名称不能包含斜杠或相对路径";
        }
        if (t.contains("\n") || t.contains("\r") || t.contains("\0")) {
            return "名称包含非法控制字符";
        }
        return null;
    }

    static String parentDir(String path) {
        String p = normalizePath(path);
        int idx = p.lastIndexOf('/');
        if (idx <= 0) return "/";
        return p.substring(0, idx);
    }

    static String baseName(String path) {
        String p = normalizePath(path);
        int idx = p.lastIndexOf('/');
        return idx >= 0 ? p.substring(idx + 1) : p;
    }

    /** Build shell command to rename a file/dir within its parent directory. */
    static String buildRenameCommand(String srcPath, String newName) {
        String src = normalizePath(srcPath);
        String dst = parentDir(src) + "/" + newName.trim();
        return "mv -n " + DockerClient.shQuote(src) + " " + DockerClient.shQuote(dst);
    }

    /** Build shell command to copy a file/dir into a destination directory or full path. */
    static String buildCopyCommand(String srcPath, String dstPath) {
        return "cp -a " + DockerClient.shQuote(normalizePath(srcPath)) + " " + DockerClient.shQuote(normalizePath(dstPath));
    }

    /** Build shell command to move a file/dir to a destination directory or full path. */
    static String buildMoveCommand(String srcPath, String dstPath) {
        return "mv " + DockerClient.shQuote(normalizePath(srcPath)) + " " + DockerClient.shQuote(normalizePath(dstPath));
    }

    /** Build shell command to inspect file permissions, owner, size, and mtime. */
    static String buildPropertiesCommand(String targetPath) {
        String q = DockerClient.shQuote(normalizePath(targetPath));
        return "ls -ld " + q + " 2>&1; echo '---'; "
                + "(stat " + q + " 2>/dev/null || true); "
                + "if [ -d " + q + " ]; then echo '--- 目录占用 ---'; du -sh " + q + " 2>/dev/null; fi";
    }

    /** Build shell command to search files by keyword under baseDir (excluding /persist/docker internals). */
    static String buildSearchCommand(String baseDir, String keyword) {
        String base = normalizePath(baseDir);
        String kw = keyword == null ? "" : keyword.trim();
        String pat = "*" + kw + "*";
        return "find " + DockerClient.shQuote(base)
                + " -maxdepth 4 -path '/persist/docker/overlay2' -prune -o -path '/persist/docker/image' -prune -o "
                + "-iname " + DockerClient.shQuote(pat) + " -print 2>/dev/null | head -n 60";
    }

    /** Build shell command to compress a file/dir to .tar.gz in its parent directory. */
    static String buildCompressTarGzCommand(String srcPath) {
        String src = normalizePath(srcPath);
        String parent = parentDir(src);
        String name = baseName(src);
        String archive = parent + "/" + name + ".tar.gz";
        return "tar -czf " + DockerClient.shQuote(archive) + " -C " + DockerClient.shQuote(parent) + " " + DockerClient.shQuote(name);
    }

    /** Build shell command to extract a .tar.gz, .tgz, .tar, or .zip archive into dstDir with Zip-Slip guard. */
    static String buildExtractCommand(String archivePath, String dstDir) {
        String src = normalizePath(archivePath);
        String dst = normalizePath(dstDir);
        String qSrc = DockerClient.shQuote(src);
        String qDst = DockerClient.shQuote(dst);
        String low = src.toLowerCase(Locale.ROOT);
        String mk = "mkdir -p " + qDst + " && ";
        if (low.endsWith(".zip")) {
            String guard = "(unzip -Z1 " + qSrc + " 2>/dev/null || unzip -l " + qSrc + " 2>/dev/null) "
                    + "| grep -Eq '(^/|(^|/)\\.\\.(/|$))' && { echo 'ZIP_SLIP_BLOCKED'; exit 2; }; ";
            return mk + guard + "(unzip -o " + qSrc + " -d " + qDst
                    + " 2>&1 || busybox unzip -o " + qSrc + " -d " + qDst + " 2>&1)";
        }
        if (low.endsWith(".tar.gz") || low.endsWith(".tgz")) {
            String guard = "tar -tzf " + qSrc + " 2>/dev/null "
                    + "| grep -Eq '(^/|(^|/)\\.\\.(/|$))' && { echo 'TAR_SLIP_BLOCKED'; exit 2; }; ";
            return mk + guard + "tar -xzf " + qSrc + " -C " + qDst;
        }
        String guard = "tar -tf " + qSrc + " 2>/dev/null "
                + "| grep -Eq '(^/|(^|/)\\.\\.(/|$))' && { echo 'TAR_SLIP_BLOCKED'; exit 2; }; ";
        return mk + guard + "tar -xf " + qSrc + " -C " + qDst;
    }

    static boolean isArchiveFile(String fileName) {
        if (fileName == null) return false;
        String low = fileName.toLowerCase(Locale.ROOT);
        return low.endsWith(".tar.gz") || low.endsWith(".tgz") || low.endsWith(".tar") || low.endsWith(".zip");
    }

    /** Guard batch destructive/archive target paths against traversal, control chars, and protected roots. */
    static boolean isBatchPathAllowed(String rawPath, boolean remote) {
        if (rawPath == null || rawPath.trim().isEmpty()) return false;
        if (rawPath.contains("\n") || rawPath.contains("\r") || rawPath.contains("\0")) return false;
        String slashNorm = rawPath.trim().replace('\\', '/');
        if (!slashNorm.startsWith("/")) return false;
        for (String seg : slashNorm.split("/")) {
            if ("..".equals(seg)) return false;
        }
        String norm = normalizePath(slashNorm);
        if (norm.isEmpty() || !norm.startsWith("/")) return false;
        return remote ? LanClusterManager.isWritableRemotePath(norm) : !isProtectedPath(norm);
    }

    /** Build shell command to delete multiple validated paths at once. */
    static String buildBatchDeleteCommand(List<String> paths, boolean remote) {
        if (paths == null || paths.isEmpty()) {
            throw new IllegalArgumentException("未选择任何文件或目录");
        }
        StringBuilder sb = new StringBuilder("rm -rf --");
        for (String raw : paths) {
            if (!isBatchPathAllowed(raw, remote)) {
                throw new IllegalArgumentException("包含受保护或非法路径: " + raw);
            }
            sb.append(' ').append(DockerClient.shQuote(normalizePath(raw)));
        }
        return sb.toString();
    }

    /** Build shell command to compress multiple entries under parentDir into one .tar.gz archive. */
    static String buildBatchArchiveCommand(String parentDir, List<String> names, String archiveName, boolean remote) {
        if (parentDir == null || parentDir.trim().isEmpty()) {
            throw new IllegalArgumentException("目录路径不能为空");
        }
        if (parentDir.contains("\n") || parentDir.contains("\r") || parentDir.contains("\0")) {
            throw new IllegalArgumentException("目录路径包含非法字符");
        }
        String rawParent = parentDir.trim().replace('\\', '/');
        if (!rawParent.startsWith("/")) {
            throw new IllegalArgumentException("目录路径必须为绝对路径");
        }
        for (String seg : rawParent.split("/")) {
            if ("..".equals(seg)) throw new IllegalArgumentException("目录路径禁止包含相对跳转");
        }
        String normParent = normalizePath(rawParent);
        if (remote) {
            if (!"/".equals(normParent) && !LanClusterManager.isWritableRemotePath(normParent)) {
                throw new IllegalArgumentException("远端目录不可写或受保护: " + normParent);
            }
        } else {
            boolean allowedLocalParent = "/persist".equals(normParent) || "/tmp".equals(normParent)
                    || ((normParent.startsWith("/persist/") || normParent.startsWith("/tmp/")) && !isProtectedPath(normParent));
            if (!allowedLocalParent) {
                throw new IllegalArgumentException("本机目录受保护: " + normParent);
            }
        }
        if (names == null || names.isEmpty()) {
            throw new IllegalArgumentException("未选择任何待打包项");
        }
        String nameErr = validateName(archiveName);
        if (nameErr != null) {
            throw new IllegalArgumentException("压缩包名称无效: " + nameErr);
        }
        String finalArchiveName = archiveName.trim();
        String lowArch = finalArchiveName.toLowerCase(Locale.ROOT);
        if (!lowArch.endsWith(".tar.gz") && !lowArch.endsWith(".tgz")) {
            finalArchiveName = finalArchiveName + ".tar.gz";
        }
        String archivePath = ("/".equals(normParent) ? "" : normParent) + "/" + finalArchiveName;
        if (!isBatchPathAllowed(archivePath, remote)) {
            throw new IllegalArgumentException("压缩包目标路径受保护: " + archivePath);
        }
        StringBuilder sb = new StringBuilder("tar -czf ")
                .append(DockerClient.shQuote(archivePath))
                .append(" -C ")
                .append(DockerClient.shQuote(normParent))
                .append(" --");
        for (String rawName : names) {
            String err = validateName(rawName);
            if (err != null) {
                throw new IllegalArgumentException("选中项名称无效: " + err);
            }
            String clean = rawName.trim();
            String childPath = ("/".equals(normParent) ? "" : normParent) + "/" + clean;
            if (!isBatchPathAllowed(childPath, remote)) {
                throw new IllegalArgumentException("包含受保护或非法路径: " + childPath);
            }
            sb.append(' ').append(DockerClient.shQuote(clean));
        }
        return sb.toString();
    }

    /** Extract human-readable directory usage (e.g. "42M") from buildPropertiesCommand() output. */
    static String parseDirUsageFromPropertiesOutput(String output) {
        if (output == null || output.isEmpty()) return "";
        String marker = "--- 目录占用 ---";
        int idx = output.indexOf(marker);
        if (idx < 0) return "";
        String tail = output.substring(idx + marker.length()).trim();
        if (tail.isEmpty()) return "";
        String firstLine = tail.split("\\r?\\n", 2)[0].trim();
        if (firstLine.isEmpty()) return "";
        String[] parts = firstLine.split("\\s+", 2);
        return parts[0].trim();
    }
}
