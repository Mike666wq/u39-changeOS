package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/**
 * 2.0 Multi-Distro SquashFS Rootfs Registry & Validator.
 * Built-in "alpine-3.24" maps to files/system.sq; user-imported ARM64 SquashFS images
 * are verified by magic bytes ("hsqs"/"sqsh"), size cap, and SHA-256 before atomic publish.
 */
final class DistroStore {
    static final String BUILTIN_ALPINE_ID = "alpine-3.24";
    static final long MAX_DISTRO_BYTES = 1536L << 20; // 1.5 GiB cap

    static final class DistroInfo {
        final String id;
        final String name;
        final String version;
        final String arch;
        final long sizeBytes;
        final String sha256;
        final boolean builtin;

        DistroInfo(String id, String name, String version, String arch,
                   long sizeBytes, String sha256, boolean builtin) {
            this.id = id;
            this.name = name;
            this.version = version;
            this.arch = arch;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
            this.builtin = builtin;
        }
    }

    private final File home;
    private final File distrosDir;
    private final File registryFile;

    DistroStore(File home) {
        this.home = home;
        this.distrosDir = new File(home, "distros");
        this.registryFile = new File(distrosDir, "registry.tsv");
    }

    static boolean isValidId(String id) {
        return BUILTIN_ALPINE_ID.equals(id) || (id != null && id.matches("distro_[a-f0-9]{8}"));
    }

    static boolean hasValidSquashFsMagic(byte[] header) {
        if (header == null || header.length < 4) return false;
        // Little-endian "hsqs" (0x73717368) or big-endian "sqsh"
        boolean le = header[0] == 'h' && header[1] == 's' && header[2] == 'q' && header[3] == 's';
        boolean be = header[0] == 's' && header[1] == 'q' && header[2] == 's' && header[3] == 'h';
        return le || be;
    }

    synchronized List<DistroInfo> listDistros() throws IOException {
        List<DistroInfo> out = new ArrayList<>();
        File builtinSq = new File(home, "system.sq");
        long builtinSize = builtinSq.isFile() ? builtinSq.length() : 0L;
        out.add(new DistroInfo(BUILTIN_ALPINE_ID, "Alpine Linux (内置)", "3.24.2 + Docker 29.9",
                "arm64", builtinSize, "builtin", true));
        if (!registryFile.isFile()) return out;
        for (String line : Files.readAllLines(registryFile.toPath(), StandardCharsets.UTF_8)) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 6) continue;
            String id = p[0].trim();
            if (!id.matches("distro_[a-f0-9]{8}")) continue;
            File sq = new File(distrosDir, id + ".sq");
            if (!sq.isFile()) continue;
            try {
                long sz = Long.parseLong(p[4].trim());
                out.add(new DistroInfo(id, p[1].trim(), p[2].trim(), p[3].trim(), sz, p[5].trim(), false));
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    synchronized DistroInfo importSquashFs(InputStream in, String displayName, String version) throws IOException {
        if (in == null) throw new IOException("空输入流");
        if (!distrosDir.mkdirs() && !distrosDir.isDirectory()) throw new IOException("无法创建 distros 目录");

        String safeName = InstanceStore.sanitizeName(displayName);
        String safeVer = (version == null || version.trim().isEmpty()) ? "custom" : version.trim().replaceAll("[\\t\\r\\n]+", " ");
        if (safeVer.length() > 24) safeVer = safeVer.substring(0, 24);

        String id = generateId();
        File tmp = File.createTempFile("u39sq", ".tmp", distrosDir);
        File target = new File(distrosDir, id + ".sq");
        long total = 0;
        String sha;
        try {
            MessageDigest md;
            try { md = MessageDigest.getInstance("SHA-256"); }
            catch (Exception e) { throw new IOException(e); }

            byte[] buf = new byte[65536];
            byte[] magic = new byte[4];
            int magicGot = 0;
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (magicGot < 4) {
                        int take = Math.min(4 - magicGot, n);
                        System.arraycopy(buf, 0, magic, magicGot, take);
                        magicGot += take;
                        if (magicGot == 4 && !hasValidSquashFsMagic(magic)) {
                            throw new IOException("无效的 SquashFS 文件头（需为 hsqs/sqsh 镜像）");
                        }
                    }
                    total += n;
                    if (total > MAX_DISTRO_BYTES) throw new IOException("镜像超过 1.5 GiB 上限");
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
                out.getFD().sync();
            }
            if (magicGot < 4 || !hasValidSquashFsMagic(magic) || total < 4096) {
                throw new IOException("无效或过小的 SquashFS 镜像");
            }
            sha = hex(md.digest());
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            tmp.delete();
        }

        List<DistroInfo> existing = listDistros();
        DistroInfo added = new DistroInfo(id, safeName, safeVer, "arm64", total, sha, false);
        List<DistroInfo> customOnly = new ArrayList<>();
        for (DistroInfo d : existing) if (!d.builtin) customOnly.add(d);
        customOnly.add(added);
        saveCustom(customOnly);
        return added;
    }

    synchronized void deleteDistro(String distroId, List<InstanceStore.InstanceSpec> instances) throws IOException {
        if (BUILTIN_ALPINE_ID.equals(distroId)) throw new IllegalArgumentException("内置 Alpine 发行版不可删除");
        if (instances != null) {
            for (InstanceStore.InstanceSpec s : instances) {
                if (distroId.equals(s.distroId)) {
                    throw new IllegalStateException("发行版正被实例「" + s.name + "」引用，无法删除");
                }
            }
        }
        List<DistroInfo> customOnly = new ArrayList<>();
        boolean found = false;
        for (DistroInfo d : listDistros()) {
            if (d.builtin) continue;
            if (d.id.equals(distroId)) found = true;
            else customOnly.add(d);
        }
        if (!found) throw new IOException("发行版不存在");
        saveCustom(customOnly);
        new File(distrosDir, distroId + ".sq").delete();
    }

    File resolveRootfsFile(String distroId) {
        if (distroId != null && distroId.matches("distro_[a-f0-9]{8}")) {
            File f = new File(distrosDir, distroId + ".sq");
            if (f.isFile() && f.length() >= 4096) return f;
        }
        return new File(home, "system.sq");
    }

    private void saveCustom(List<DistroInfo> custom) throws IOException {
        if (!distrosDir.mkdirs() && !distrosDir.isDirectory()) throw new IOException();
        StringBuilder sb = new StringBuilder();
        for (DistroInfo d : custom) {
            sb.append(d.id).append('\t')
              .append(d.name).append('\t')
              .append(d.version).append('\t')
              .append(d.arch).append('\t')
              .append(d.sizeBytes).append('\t')
              .append(d.sha256).append('\n');
        }
        File tmp = File.createTempFile("u39dreg", ".tmp", distrosDir);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), registryFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    private static String generateId() {
        byte[] b = new byte[4];
        new SecureRandom().nextBytes(b);
        return "distro_" + hex(b);
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte x : data) {
            int v = x & 255;
            sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }
}
