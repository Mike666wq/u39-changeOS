package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 1.4 Offline Safe Data Disk Expansion Engine (Expand-Only, Copy-Verify-Atomic-Swap).
 * - Requires Linux to be stopped (enforced by caller/UI).
 * - Strictly probes real offline e2fsck + resize2fs executability before touching any disk;
 *   refuses expansion if either tool is unavailable (NEVER extends file length without ext4 resize).
 * - Always works on an isolated copy (data.img.expand.tmp), verifies with post-resize read-only
 *   e2fsck -f -n, preserves original disk as data.img.undo hardlink, then atomically swaps data.img.
 */
final class DiskExpander {
    static final long SPACE_RESERVE_BYTES = 128L << 20; // 128 MiB safety buffer
    static final long[] TARGET_PRESETS = { 4L << 30, 6L << 30, 8L << 30 };

    interface ProgressListener {
        void onStep(String message);
    }

    static final class CmdOutput {
        final int exitCode;
        final String output;
        CmdOutput(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
        }
    }

    interface ToolRunner {
        CmdOutput run(List<String> command, File cwd, int timeoutSec) throws IOException;
    }

    static final class Capability {
        final boolean ready;
        final String e2fsckPath;
        final String resize2fsPath;
        final String detail;

        Capability(boolean ready, String e2fsckPath, String resize2fsPath, String detail) {
            this.ready = ready;
            this.e2fsckPath = e2fsckPath == null ? "" : e2fsckPath;
            this.resize2fsPath = resize2fsPath == null ? "" : resize2fsPath;
            this.detail = detail == null ? "" : detail;
        }
    }

    static final class ExpandResult {
        final long oldBytes;
        final long newBytes;
        final boolean createdUndo;
        final String e2fsckPath;
        final String resize2fsPath;

        ExpandResult(long oldBytes, long newBytes, boolean createdUndo, String e2fsckPath, String resize2fsPath) {
            this.oldBytes = oldBytes;
            this.newBytes = newBytes;
            this.createdUndo = createdUndo;
            this.e2fsckPath = e2fsckPath;
            this.resize2fsPath = resize2fsPath;
        }
    }

    static final ToolRunner SYSTEM_RUNNER = (command, cwd, timeoutSec) -> {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (cwd != null && cwd.isDirectory()) pb.directory(cwd);
        if (command != null && !command.isEmpty()) {
            File exeParent = new File(command.get(0)).getParentFile();
            if (exeParent != null && exeParent.isDirectory()) {
                String curLd = pb.environment().get("LD_LIBRARY_PATH");
                pb.environment().put("LD_LIBRARY_PATH",
                        curLd == null || curLd.isEmpty() ? exeParent.getAbsolutePath() : exeParent.getAbsolutePath() + ":" + curLd);
            }
        }
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[4096];
            try (InputStream in = proc.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (baos.size() < 65536) baos.write(buf, 0, n);
                }
            } catch (IOException ignored) { }
        }, "u39-ext4-out");
        reader.start();
        boolean finished;
        try {
            finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        if (!finished) {
            proc.destroyForcibly();
            throw new IOException("timeout");
        }
        try { reader.join(2000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        return new CmdOutput(proc.exitValue(), new String(baos.toByteArray(), StandardCharsets.UTF_8).trim());
    };

    private static String firstLine(String s) {
        if (s == null) return "";
        int nl = s.indexOf('\n');
        return (nl >= 0 ? s.substring(0, nl) : s).trim();
    }

    private static String briefOutput(String s) {
        if (s == null) return "";
        String flat = s.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return flat.length() > 260 ? flat.substring(0, 260) + "..." : flat;
    }

    private static String findExecutable(File libsDir, String bundledName, String[] systemFallbacks) {
        if (libsDir != null) {
            File bundled = new File(libsDir, bundledName);
            if (bundled.isFile() && bundled.canExecute()) return bundled.getAbsolutePath();
        }
        for (String path : systemFallbacks) {
            File f = new File(path);
            if (f.isFile() && f.canExecute()) return f.getAbsolutePath();
        }
        return null;
    }

    static Capability probeCapability(File libsDir) {
        return probeCapability(libsDir, SYSTEM_RUNNER, null, null);
    }

    static Capability probeCapability(File libsDir, ToolRunner runner,
                                      String e2fsckOverride, String resize2fsOverride) {
        String e2fsck = e2fsckOverride != null ? e2fsckOverride
                : findExecutable(libsDir, "libe2fsck.so", new String[]{"/system/bin/e2fsck", "/sbin/e2fsck"});
        String resize2fs = resize2fsOverride != null ? resize2fsOverride
                : findExecutable(libsDir, "libresize2fs.so", new String[]{"/system/bin/resize2fs", "/sbin/resize2fs"});
        if (e2fsck == null || e2fsck.isEmpty()) {
            return new Capability(false, "", resize2fs, "缺少可用的离线 e2fsck 检查工具");
        }
        if (resize2fs == null || resize2fs.isEmpty()) {
            return new Capability(false, e2fsck, "", "缺少可用的离线 resize2fs 扩容工具");
        }
        try {
            CmdOutput c1 = runner.run(Arrays.asList(e2fsck, "-V"), null, 10);
            if (c1.exitCode != 0 || c1.output.contains("CANNOT LINK") || !c1.output.toLowerCase(Locale.ROOT).contains("e2fsck")) {
                return new Capability(false, e2fsck, resize2fs, "e2fsck 自检失败 (exit=" + c1.exitCode + "): " + briefOutput(c1.output));
            }
            CmdOutput c2 = runner.run(Collections.singletonList(resize2fs), null, 10);
            if (c2.output.contains("CANNOT LINK") || !c2.output.toLowerCase(Locale.ROOT).contains("resize2fs")) {
                return new Capability(false, e2fsck, resize2fs, "resize2fs 自检失败 (exit=" + c2.exitCode + "): " + briefOutput(c2.output));
            }
            return new Capability(true, e2fsck, resize2fs,
                    firstLine(c1.output) + " + " + firstLine(c2.output));
        } catch (IOException e) {
            return new Capability(false, e2fsck, resize2fs, "离线 ext4 工具不可执行: " + e.getMessage());
        }
    }

    static ExpandResult expandDisk(GuestFiles files, long targetBytes, boolean allowOverwriteUndo,
                                   ProgressListener progress) throws IOException {
        return expandDiskInternal(files.instanceDir, files.libs, targetBytes, allowOverwriteUndo,
                GuestFiles.MIN_DISK_SIZE, GuestFiles.MAX_DISK_SIZE, GuestFiles.DISK_ALIGN,
                SPACE_RESERVE_BYTES, -1L, SYSTEM_RUNNER, null, null, progress);
    }

    static ExpandResult expandDiskInternal(File home, File libs, long targetBytes, boolean allowOverwriteUndo,
                                           long minSize, long maxSize, long align, long spaceReserve,
                                           long usableSpaceOverride, ToolRunner runner,
                                           String e2fsckOverride, String resize2fsOverride,
                                           ProgressListener progress) throws IOException {
        File disk = new File(home, "data.img");
        File undo = new File(home, "data.img.undo");
        if (!disk.isFile()) throw new IOException("数据盘 data.img 不存在");
        long currentBytes = disk.length();
        if (currentBytes < minSize || currentBytes > maxSize || (currentBytes % align) != 0) {
            throw new IOException("当前数据盘大小异常，无法扩容");
        }
        if (targetBytes <= currentBytes) {
            throw new IOException("首期仅支持扩容（目标容量必须大于当前容量）");
        }
        if (targetBytes > maxSize || (targetBytes % align) != 0) {
            throw new IOException("目标容量超出支持范围（2 GiB ~ 16 GiB，1 MiB 对齐）");
        }
        if (!allowOverwriteUndo && undo.exists()) {
            throw new IOException("已存在未清理的撤销副本 data.img.undo，请先清理或确认覆盖");
        }
        long usable = usableSpaceOverride >= 0 ? usableSpaceOverride : home.getUsableSpace();
        long required = targetBytes + spaceReserve;
        if (usable < required) {
            throw new IOException("剩余存储空间不足（需要至少 " + GuestFiles.formatDiskSize(required)
                    + "，当前可用 " + GuestFiles.formatDiskSize(usable) + "）");
        }

        if (progress != null) progress.onStep("正在检测离线 ext4 检查与扩容工具…");
        Capability cap = probeCapability(libs, runner, e2fsckOverride, resize2fsOverride);
        if (!cap.ready) {
            throw new IOException("已阻止扩容：" + cap.detail + "（绝不仅拉长镜像文件）");
        }

        File tmp = new File(home, "data.img.expand.tmp");
        Files.deleteIfExists(tmp.toPath());
        try {
            if (progress != null) progress.onStep("正在复制原数据盘到隔离副本…");
            copyFileSynced(disk, tmp);
            if (tmp.length() != currentBytes) {
                throw new IOException("隔离副本复制长度不匹配");
            }

            if (progress != null) progress.onStep("正在扩展副本镜像逻辑容量至 " + GuestFiles.formatDiskSize(targetBytes) + "…");
            try (RandomAccessFile raf = new RandomAccessFile(tmp, "rw")) {
                raf.setLength(targetBytes);
                raf.getFD().sync();
            }

            if (progress != null) progress.onStep("正在执行扩容前离线文件系统检查 (e2fsck -f -p)…");
            CmdOutput pre = runner.run(Arrays.asList(cap.e2fsckPath, "-f", "-p", tmp.getAbsolutePath()), home, 180);
            if ((pre.exitCode != 0 && pre.exitCode != 1) || pre.output.contains("CANNOT LINK")) {
                throw new IOException("扩容前 e2fsck 检查失败 (exit=" + pre.exitCode + "): " + briefOutput(pre.output));
            }

            if (progress != null) progress.onStep("正在扩展 ext4 文件系统结构 (resize2fs)…");
            CmdOutput rsz = runner.run(Arrays.asList(cap.resize2fsPath, tmp.getAbsolutePath()), home, 240);
            if (rsz.exitCode != 0 || rsz.output.contains("CANNOT LINK")) {
                throw new IOException("resize2fs 扩容失败 (exit=" + rsz.exitCode + "): " + briefOutput(rsz.output));
            }

            if (progress != null) progress.onStep("正在执行扩容后只读完整性校验 (e2fsck -f -n)…");
            CmdOutput post = runner.run(Arrays.asList(cap.e2fsckPath, "-f", "-n", tmp.getAbsolutePath()), home, 180);
            if (post.exitCode != 0 || post.output.contains("CANNOT LINK")) {
                throw new IOException("扩容后只读校验失败 (exit=" + post.exitCode + "): " + briefOutput(post.output));
            }

            if (tmp.length() != targetBytes) {
                throw new IOException("扩容后副本容量校验不一致");
            }

            if (progress != null) progress.onStep("校验通过，正在保留撤销副本并原子切换数据盘…");
            if (allowOverwriteUndo) Files.deleteIfExists(undo.toPath());
            boolean linked = false;
            try {
                Files.createLink(undo.toPath(), disk.toPath());
                linked = true;
            } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
                // Android 11 SELinux untrusted_app may deny link(2); fall back to paired atomic rename
            }
            if (linked) {
                Files.move(tmp.toPath(), disk.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(disk.toPath(), undo.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.move(tmp.toPath(), disk.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException moveErr) {
                    try {
                        Files.move(undo.toPath(), disk.toPath(),
                                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ignored) { }
                    throw moveErr;
                }
            }
            return new ExpandResult(currentBytes, targetBytes, true, cap.e2fsckPath, cap.resize2fsPath);
        } finally {
            Files.deleteIfExists(tmp.toPath());
        }
    }

    static void rollbackUndo(GuestFiles files) throws IOException {
        File undo = files.undo();
        File disk = files.disk();
        if (!files.hasUndo()) throw new IOException("未找到有效的撤销副本 data.img.undo");
        Files.move(undo.toPath(), disk.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static boolean discardUndo(GuestFiles files) throws IOException {
        return Files.deleteIfExists(files.undo().toPath());
    }

    private static void copyFileSynced(File src, File dst) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(src), 1024 * 1024);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.getFD().sync();
        }
    }
}
