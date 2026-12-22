package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.*;

/**
 * 2.0 Multi-Linux Instance Registry.
 * Each instance owns an exclusive data disk, distro reference, resource budget, and base web port.
 * Backward compatible: "default" maps directly to legacy files/data.img and port 39488.
 */
final class InstanceStore {
    static final String DEFAULT_ID = "default";
    static final int DEFAULT_WEB_PORT = 39488;
    static final int CUSTOM_PORT_BASE = 39500;
    static final int CUSTOM_PORT_STEP = 10;
    static final int MAX_INSTANCES = 8;

    static final class InstanceSpec {
        final String id;
        final String name;
        final String distroId;
        final int cpus;
        final int memMb;
        final int webPort;
        final long createdAtMs;

        InstanceSpec(String id, String name, String distroId, int cpus, int memMb, int webPort, long createdAtMs) {
            this.id = id;
            this.name = name;
            this.distroId = distroId;
            this.cpus = GuestFiles.sanitizeCpus(cpus);
            this.memMb = GuestFiles.sanitizeMemMb(memMb);
            this.webPort = webPort;
            this.createdAtMs = createdAtMs;
        }

        boolean isDefault() { return DEFAULT_ID.equals(id); }
    }

    private final File home;
    private final File instancesDir;
    private final File registryFile;
    private final File activeFile;

    InstanceStore(File home) {
        this.home = home;
        this.instancesDir = new File(home, "instances");
        this.registryFile = new File(instancesDir, "registry.tsv");
        this.activeFile = new File(instancesDir, "active");
    }

    static boolean isValidId(String id) {
        return DEFAULT_ID.equals(id) || (id != null && id.matches("inst_[a-f0-9]{8}"));
    }

    static String sanitizeName(String raw) {
        if (raw == null) return "Linux 实例";
        String c = raw.trim().replaceAll("[\\t\\r\\n]+", " ");
        if (c.isEmpty()) return "Linux 实例";
        return c.length() > 28 ? c.substring(0, 28) : c;
    }

    synchronized InstanceSpec ensureDefault(int defaultCpus, int defaultMemMb) throws IOException {
        List<InstanceSpec> list = loadAllRaw();
        for (InstanceSpec s : list) {
            if (s.isDefault()) return s;
        }
        InstanceSpec def = new InstanceSpec(DEFAULT_ID, "默认实例", DistroStore.BUILTIN_ALPINE_ID,
                defaultCpus, defaultMemMb, DEFAULT_WEB_PORT, System.currentTimeMillis());
        list.add(0, def);
        saveAll(list);
        if (!activeFile.isFile()) writeAtomic(activeFile, DEFAULT_ID);
        return def;
    }

    synchronized List<InstanceSpec> listInstances(int defaultCpus, int defaultMemMb) throws IOException {
        ensureDefault(defaultCpus, defaultMemMb);
        return loadAllRaw();
    }

    synchronized String activeInstanceId() {
        if (activeFile.isFile()) {
            try {
                String id = new String(Files.readAllBytes(activeFile.toPath()), StandardCharsets.UTF_8).trim();
                if (isValidId(id)) return id;
            } catch (IOException ignored) { }
        }
        return DEFAULT_ID;
    }

    synchronized InstanceSpec activeInstance(int defaultCpus, int defaultMemMb) throws IOException {
        List<InstanceSpec> list = listInstances(defaultCpus, defaultMemMb);
        String activeId = activeInstanceId();
        for (InstanceSpec s : list) {
            if (s.id.equals(activeId)) return s;
        }
        writeAtomic(activeFile, DEFAULT_ID);
        return list.get(0);
    }

    synchronized void setActiveInstance(String id, boolean linuxRunning, int defaultCpus, int defaultMemMb) throws IOException {
        if (linuxRunning) throw new IllegalStateException("Linux 运行中禁止切换实例，请先安全关机");
        if (!isValidId(id)) throw new IllegalArgumentException("无效实例 ID");
        List<InstanceSpec> list = listInstances(defaultCpus, defaultMemMb);
        boolean found = false;
        for (InstanceSpec s : list) {
            if (s.id.equals(id)) { found = true; break; }
        }
        if (!found) throw new IOException("实例不存在: " + id);
        writeAtomic(activeFile, id);
    }

    synchronized InstanceSpec createInstance(String name, String distroId, int cpus, int memMb,
                                             int defaultCpus, int defaultMemMb) throws IOException {
        List<InstanceSpec> list = listInstances(defaultCpus, defaultMemMb);
        if (list.size() >= MAX_INSTANCES) throw new IllegalStateException("最多支持 " + MAX_INSTANCES + " 个独立实例");
        String safeDistro = (distroId == null || distroId.trim().isEmpty()) ? DistroStore.BUILTIN_ALPINE_ID : distroId.trim();
        if (!DistroStore.isValidId(safeDistro)) throw new IllegalArgumentException("无效发行版 ID");

        Set<Integer> usedPorts = new HashSet<>();
        Set<String> usedIds = new HashSet<>();
        for (InstanceSpec s : list) {
            usedPorts.add(s.webPort);
            usedIds.add(s.id);
        }
        int port = CUSTOM_PORT_BASE;
        while (usedPorts.contains(port) && port < 39900) port += CUSTOM_PORT_STEP;
        if (usedPorts.contains(port)) throw new IllegalStateException("无可用独立端口");

        String id = generateId(usedIds);
        File dir = instanceDir(id);
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("无法创建实例目录");

        InstanceSpec spec = new InstanceSpec(id, sanitizeName(name), safeDistro, cpus, memMb, port, System.currentTimeMillis());
        list.add(spec);
        saveAll(list);
        return spec;
    }

    synchronized void updateResources(String id, int cpus, int memMb, int defaultCpus, int defaultMemMb) throws IOException {
        List<InstanceSpec> list = listInstances(defaultCpus, defaultMemMb);
        List<InstanceSpec> updated = new ArrayList<>(list.size());
        boolean changed = false;
        for (InstanceSpec s : list) {
            if (s.id.equals(id)) {
                updated.add(new InstanceSpec(s.id, s.name, s.distroId, cpus, memMb, s.webPort, s.createdAtMs));
                changed = true;
            } else {
                updated.add(s);
            }
        }
        if (changed) saveAll(updated);
    }

    synchronized void deleteInstance(String id, boolean linuxRunning, int defaultCpus, int defaultMemMb) throws IOException {
        if (linuxRunning) throw new IllegalStateException("Linux 运行中禁止删除实例，请先安全关机");
        if (DEFAULT_ID.equals(id)) throw new IllegalArgumentException("默认实例不可删除");
        List<InstanceSpec> list = listInstances(defaultCpus, defaultMemMb);
        List<InstanceSpec> kept = new ArrayList<>();
        boolean removed = false;
        for (InstanceSpec s : list) {
            if (s.id.equals(id)) removed = true;
            else kept.add(s);
        }
        if (!removed) throw new IOException("实例不存在");
        saveAll(kept);
        if (id.equals(activeInstanceId())) writeAtomic(activeFile, DEFAULT_ID);
        deleteRecursive(instanceDir(id));
    }

    File instanceDir(String id) {
        if (DEFAULT_ID.equals(id)) return home;
        return new File(instancesDir, id);
    }

    File resolveDiskFile(InstanceSpec spec) {
        if (spec == null || spec.isDefault()) return new File(home, "data.img");
        return new File(instanceDir(spec.id), "data.img");
    }

    private List<InstanceSpec> loadAllRaw() throws IOException {
        List<InstanceSpec> out = new ArrayList<>();
        if (!registryFile.isFile()) return out;
        for (String line : Files.readAllLines(registryFile.toPath(), StandardCharsets.UTF_8)) {
            if (line.trim().isEmpty()) continue;
            String[] parts = line.split("\t", -1);
            if (parts.length < 7) continue;
            String id = parts[0].trim();
            if (!isValidId(id)) continue;
            try {
                String name = sanitizeName(parts[1]);
                String distro = parts[2].trim();
                int cpus = Integer.parseInt(parts[3].trim());
                int mem = Integer.parseInt(parts[4].trim());
                int port = Integer.parseInt(parts[5].trim());
                long ts = Long.parseLong(parts[6].trim());
                out.add(new InstanceSpec(id, name, distro, cpus, mem, port, ts));
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    private void saveAll(List<InstanceSpec> list) throws IOException {
        if (!instancesDir.mkdirs() && !instancesDir.isDirectory()) throw new IOException("mkdir instances failed");
        StringBuilder sb = new StringBuilder();
        for (InstanceSpec s : list) {
            sb.append(s.id).append('\t')
              .append(sanitizeName(s.name)).append('\t')
              .append(s.distroId).append('\t')
              .append(s.cpus).append('\t')
              .append(s.memMb).append('\t')
              .append(s.webPort).append('\t')
              .append(s.createdAtMs).append('\n');
        }
        writeAtomic(registryFile, sb.toString());
    }

    private void writeAtomic(File dest, String text) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.mkdirs() && !parent.isDirectory()) throw new IOException();
        File tmp = File.createTempFile("u39inst", ".tmp", parent);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    private static String generateId(Set<String> used) {
        SecureRandom rng = new SecureRandom();
        for (int attempt = 0; attempt < 32; attempt++) {
            byte[] b = new byte[4];
            rng.nextBytes(b);
            StringBuilder sb = new StringBuilder("inst_");
            for (byte x : b) {
                int v = x & 255;
                sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16));
            }
            String cand = sb.toString();
            if (!used.contains(cand)) return cand;
        }
        return "inst_" + Long.toHexString(System.nanoTime() & 0xffffffffL);
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }
}
