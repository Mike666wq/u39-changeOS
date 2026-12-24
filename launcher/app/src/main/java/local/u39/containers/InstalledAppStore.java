package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 2.5.4 Per-Instance Installed App Registry, Config Revision History & Rollback,
 * plus Wizard Draft Persistence. Strictly bound to InstanceContext.instanceDir.
 */
final class InstalledAppStore {
    static final class AppRecord {
        final String appId;
        final String displayName;
        final String sourceRepo;
        final String imageRef;
        final String imageDigest;
        final String deployMode; // SINGLE or COMPOSE
        final String projectName;
        final int hostPort;
        final int guestPort;
        final int containerPort;
        final String dataDir;
        final int configVersion;
        final boolean hasDatabase;
        final long installedAtMs;
        final long updatedAtMs;

        AppRecord(String appId, String displayName, String sourceRepo, String imageRef,
                  String imageDigest, String deployMode, String projectName,
                  int hostPort, int guestPort, int containerPort, String dataDir,
                  int configVersion, boolean hasDatabase, long installedAtMs, long updatedAtMs) {
            this.appId = appId;
            this.displayName = displayName;
            this.sourceRepo = sourceRepo == null ? "" : sourceRepo;
            this.imageRef = imageRef == null ? "" : imageRef;
            this.imageDigest = imageDigest == null ? "" : imageDigest;
            this.deployMode = (deployMode == null || deployMode.isEmpty()) ? "COMPOSE" : deployMode;
            this.projectName = projectName == null ? appId : projectName;
            this.hostPort = hostPort;
            this.guestPort = guestPort;
            this.containerPort = containerPort;
            this.dataDir = dataDir == null ? "" : dataDir;
            this.configVersion = Math.max(1, configVersion);
            this.hasDatabase = hasDatabase;
            this.installedAtMs = installedAtMs;
            this.updatedAtMs = updatedAtMs;
        }

        String shortDigest() {
            if (imageDigest == null || imageDigest.isEmpty()) return "未记录摘要";
            String d = imageDigest.startsWith("sha256:") ? imageDigest.substring(7) : imageDigest;
            return "sha256:" + (d.length() > 12 ? d.substring(0, 12) : d);
        }

        String webUrl() {
            return hostPort > 0 ? ("http:" + "//127.0.0.1:" + hostPort + "/") : "";
        }
    }

    enum UpdateCheckState { UP_TO_DATE, UPDATE_AVAILABLE, DIGEST_UNRECORDED, CHECK_FAILED }

    static final class UpdateCheckResult {
        final UpdateCheckState state;
        final String remoteDigest;
        final String summary;

        UpdateCheckResult(UpdateCheckState state, String remoteDigest, String summary) {
            this.state = state;
            this.remoteDigest = remoteDigest == null ? "" : remoteDigest;
            this.summary = summary == null ? "" : summary;
        }
    }

    /** v5.9 Compares local recorded digest against remote OCI inspect result safely. */
    static UpdateCheckResult compareDigestForUpdate(AppRecord record, OciRegistryClient.InspectResult remote) {
        if (record == null) {
            return new UpdateCheckResult(UpdateCheckState.CHECK_FAILED, "", "应用记录不存在");
        }
        if (remote == null) {
            return new UpdateCheckResult(UpdateCheckState.CHECK_FAILED, "", "远端镜像清单查询失败");
        }
        if (remote.status == OciRegistryClient.ArchStatus.AMD64_ONLY) {
            return new UpdateCheckResult(UpdateCheckState.CHECK_FAILED, remote.digest,
                    "远端最新标签仅支持 amd64，已阻止更新建议");
        }
        if (remote.status != OciRegistryClient.ArchStatus.ARM64_SUPPORTED) {
            return new UpdateCheckResult(UpdateCheckState.CHECK_FAILED, remote.digest,
                    "无法验证远端更新：" + remote.badgeText());
        }
        String rDig = remote.digest == null ? "" : remote.digest.trim();
        if (rDig.isEmpty()) {
            return new UpdateCheckResult(UpdateCheckState.DIGEST_UNRECORDED, "",
                    "远端未返回清单摘要，可手动执行拉取更新");
        }
        String lDig = record.imageDigest == null ? "" : record.imageDigest.trim();
        if (lDig.isEmpty()) {
            return new UpdateCheckResult(UpdateCheckState.DIGEST_UNRECORDED, rDig,
                    "本地尚未记录初始摘要，远端 ARM64 摘要已就绪，可按需更新");
        }
        if (lDig.equalsIgnoreCase(rDig)) {
            return new UpdateCheckResult(UpdateCheckState.UP_TO_DATE, rDig, "已是最新 ARM64 镜像摘要");
        }
        return new UpdateCheckResult(UpdateCheckState.UPDATE_AVAILABLE, rDig,
                "发现新版本 ARM64 镜像（远端摘要已变更）");
    }

    static final class Draft {
        final String draftKey;
        final String displayName;
        final String imageRef;
        final int hostPort;
        final int guestPort;
        final int containerPort;
        final String dataMount;
        final String envBlock;
        final String composeYaml;
        final long savedAtMs;

        Draft(String draftKey, String displayName, String imageRef, int hostPort, int guestPort,
              int containerPort, String dataMount, String envBlock, String composeYaml, long savedAtMs) {
            this.draftKey = draftKey;
            this.displayName = displayName;
            this.imageRef = imageRef;
            this.hostPort = hostPort;
            this.guestPort = guestPort;
            this.containerPort = containerPort;
            this.dataMount = dataMount;
            this.envBlock = envBlock;
            this.composeYaml = composeYaml;
            this.savedAtMs = savedAtMs;
        }
    }

    private final File instanceDir;

    InstalledAppStore(File instanceDir) {
        this.instanceDir = instanceDir;
    }

    File registryFile() { return new File(instanceDir, "installed_apps.tsv"); }
    File revisionsRoot() { return new File(instanceDir, "app_revisions"); }
    File draftsDir() { return new File(instanceDir, "deploy_drafts"); }

    static String sanitizeAppId(String raw) {
        if (raw == null) return "app";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        int slash = s.lastIndexOf('/');
        if (slash >= 0 && slash < s.length() - 1) s = s.substring(slash + 1);
        int colon = s.indexOf(':');
        if (colon > 0) s = s.substring(0, colon);
        s = s.replaceAll("[^a-z0-9_-]", "-").replaceAll("-+", "-");
        s = s.replaceAll("^-+|-+$", "");
        if (s.isEmpty()) s = "app";
        if (s.length() > 36) s = s.substring(0, 36);
        return s;
    }

    synchronized List<AppRecord> list() {
        List<AppRecord> out = new ArrayList<>();
        File f = registryFile();
        if (!f.isFile()) return out;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] cols = line.split("\t", -1);
                if (cols.length < 15) continue;
                out.add(new AppRecord(
                        cols[0], unesc(cols[1]), unesc(cols[2]), unesc(cols[3]),
                        unesc(cols[4]), cols[5], cols[6],
                        parseInt(cols[7], 0), parseInt(cols[8], 0), parseInt(cols[9], 0),
                        unesc(cols[10]), parseInt(cols[11], 1), "1".equals(cols[12]),
                        parseLong(cols[13], 0L), parseLong(cols[14], 0L)));
            }
        } catch (IOException ignored) { }
        return out;
    }

    synchronized AppRecord find(String appId) {
        if (appId == null) return null;
        for (AppRecord r : list()) {
            if (r.appId.equals(appId)) return r;
        }
        return null;
    }

    /** Installs or updates an app record and saves a versioned compose.yml revision for rollback. */
    synchronized AppRecord recordInstallOrUpdate(String rawId, String displayName, String sourceRepo,
                                                 String imageRef, String imageDigest, String deployMode,
                                                 String projectName, int hostPort, int guestPort,
                                                 int containerPort, String dataDir, boolean hasDatabase,
                                                 String composeYaml) throws IOException {
        String id = sanitizeAppId(rawId);
        List<AppRecord> all = list();
        AppRecord existing = null;
        for (AppRecord r : all) {
            if (r.appId.equals(id)) { existing = r; break; }
        }
        long now = System.currentTimeMillis();
        int nextVer = existing == null ? 1 : (existing.configVersion + 1);
        long installedAt = existing == null ? now : existing.installedAtMs;
        AppRecord updated = new AppRecord(
                id,
                (displayName == null || displayName.trim().isEmpty()) ? id : displayName.trim(),
                sourceRepo, imageRef, imageDigest, deployMode,
                (projectName == null || projectName.trim().isEmpty()) ? id : projectName.trim(),
                hostPort, guestPort, containerPort, dataDir,
                nextVer, hasDatabase, installedAt, now);

        saveRevisionYaml(id, nextVer, composeYaml);

        List<AppRecord> nextList = new ArrayList<>();
        boolean replaced = false;
        for (AppRecord r : all) {
            if (r.appId.equals(id)) {
                nextList.add(updated);
                replaced = true;
            } else {
                nextList.add(r);
            }
        }
        if (!replaced) nextList.add(updated);
        writeRegistry(nextList);
        return updated;
    }

    synchronized List<Integer> listRevisions(String appId) {
        List<Integer> vers = new ArrayList<>();
        File dir = new File(revisionsRoot(), sanitizeAppId(appId));
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("v") && n.endsWith(".yml")) {
                    int v = parseInt(n.substring(1, n.length() - 4), -1);
                    if (v > 0) vers.add(v);
                }
            }
        }
        Collections.sort(vers);
        return vers;
    }

    synchronized String readRevisionYaml(String appId, int version) {
        File f = new File(new File(revisionsRoot(), sanitizeAppId(appId)), "v" + version + ".yml");
        if (!f.isFile()) return null;
        try {
            byte[] b = readAll(f);
            return new String(b, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** Rolls back to the previous saved revision (creates a new revision copy so history stays monotonic). */
    synchronized String rollbackPrevious(String appId) throws IOException {
        AppRecord cur = find(appId);
        if (cur == null) throw new IOException("未找到应用记录：" + appId);
        List<Integer> vers = listRevisions(appId);
        int targetVer = -1;
        for (int i = vers.size() - 1; i >= 0; i--) {
            if (vers.get(i) < cur.configVersion) {
                targetVer = vers.get(i);
                break;
            }
        }
        if (targetVer < 0) throw new IOException("当前仅存在初始版本 v" + cur.configVersion + "，无可回退的历史配置");
        String oldYaml = readRevisionYaml(appId, targetVer);
        if (oldYaml == null || oldYaml.trim().isEmpty()) {
            throw new IOException("历史版本 v" + targetVer + " 配置文件缺失");
        }
        recordInstallOrUpdate(cur.appId, cur.displayName, cur.sourceRepo, cur.imageRef,
                cur.imageDigest, cur.deployMode, cur.projectName, cur.hostPort, cur.guestPort,
                cur.containerPort, cur.dataDir, cur.hasDatabase, oldYaml);
        return oldYaml;
    }

    synchronized boolean remove(String appId) throws IOException {
        List<AppRecord> all = list();
        List<AppRecord> kept = new ArrayList<>();
        boolean removed = false;
        for (AppRecord r : all) {
            if (r.appId.equals(appId)) removed = true;
            else kept.add(r);
        }
        if (removed) writeRegistry(kept);
        return removed;
    }

    // ---- Draft persistence ----
    synchronized void saveDraft(Draft d) throws IOException {
        if (!draftsDir().exists() && !draftsDir().mkdirs()) {
            throw new IOException("无法创建草稿目录");
        }
        String key = sanitizeAppId(d.draftKey);
        File meta = new File(draftsDir(), key + ".tsv");
        File yaml = new File(draftsDir(), key + ".yml");
        String line = esc(key) + "\t" + esc(d.displayName) + "\t" + esc(d.imageRef)
                + "\t" + d.hostPort + "\t" + d.guestPort + "\t" + d.containerPort
                + "\t" + esc(d.dataMount) + "\t" + esc(d.envBlock) + "\t" + System.currentTimeMillis() + "\n";
        atomicWrite(meta, line.getBytes(StandardCharsets.UTF_8));
        atomicWrite(yaml, (d.composeYaml == null ? "" : d.composeYaml).getBytes(StandardCharsets.UTF_8));
    }

    synchronized Draft loadDraft(String draftKey) {
        String key = sanitizeAppId(draftKey);
        File meta = new File(draftsDir(), key + ".tsv");
        File yaml = new File(draftsDir(), key + ".yml");
        if (!meta.isFile()) return null;
        try {
            String line = new String(readAll(meta), StandardCharsets.UTF_8).trim();
            String[] c = line.split("\t", -1);
            if (c.length < 9) return null;
            String y = yaml.isFile() ? new String(readAll(yaml), StandardCharsets.UTF_8) : "";
            return new Draft(unesc(c[0]), unesc(c[1]), unesc(c[2]),
                    parseInt(c[3], 0), parseInt(c[4], 0), parseInt(c[5], 0),
                    unesc(c[6]), unesc(c[7]), y, parseLong(c[8], 0L));
        } catch (IOException e) {
            return null;
        }
    }

    synchronized void deleteDraft(String draftKey) {
        String key = sanitizeAppId(draftKey);
        new File(draftsDir(), key + ".tsv").delete();
        new File(draftsDir(), key + ".yml").delete();
    }

    private void saveRevisionYaml(String appId, int ver, String yaml) throws IOException {
        File dir = new File(revisionsRoot(), sanitizeAppId(appId));
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建应用版本目录");
        atomicWrite(new File(dir, "v" + ver + ".yml"), (yaml == null ? "" : yaml).getBytes(StandardCharsets.UTF_8));
    }

    private void writeRegistry(List<AppRecord> list) throws IOException {
        if (!instanceDir.exists() && !instanceDir.mkdirs()) throw new IOException("无法创建实例目录");
        StringBuilder sb = new StringBuilder("# U39 installed_apps v1\n");
        for (AppRecord r : list) {
            sb.append(r.appId).append('\t')
              .append(esc(r.displayName)).append('\t')
              .append(esc(r.sourceRepo)).append('\t')
              .append(esc(r.imageRef)).append('\t')
              .append(esc(r.imageDigest)).append('\t')
              .append(r.deployMode).append('\t')
              .append(r.projectName).append('\t')
              .append(r.hostPort).append('\t')
              .append(r.guestPort).append('\t')
              .append(r.containerPort).append('\t')
              .append(esc(r.dataDir)).append('\t')
              .append(r.configVersion).append('\t')
              .append(r.hasDatabase ? "1" : "0").append('\t')
              .append(r.installedAtMs).append('\t')
              .append(r.updatedAtMs).append('\n');
        }
        atomicWrite(registryFile(), sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void atomicWrite(File target, byte[] data) throws IOException {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
            fos.getFD().sync();
        }
        if (target.exists() && !target.delete()) {
            // fallback rename overwrite on Linux
        }
        if (!tmp.renameTo(target)) {
            tmp.delete();
            throw new IOException("写入失败：" + target.getName());
        }
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }

    private static String unesc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 't') sb.append('\t');
                else if (n == 'n') sb.append('\n');
                else sb.append(n);
            } else sb.append(c);
        }
        return sb.toString();
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }
}
