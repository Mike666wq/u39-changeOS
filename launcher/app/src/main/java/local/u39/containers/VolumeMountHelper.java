package local.u39.containers;

import java.util.*;

/**
 * Pure Java helpers for image-agnostic multi-mount management:
 * - Target & port suggestions per image
 * - Multi-mount parsing (:ro / :rw)
 * - Mount path conflict & unsafe bare-/persist exposure detection
 * - Volume-to-container usage mapping
 */
final class VolumeMountHelper {
    private VolumeMountHelper() {}

    static final class MountSpec {
        final String source;
        final String target;
        final String mode; // "rw" or "ro"
        final boolean isNamedVolume;

        MountSpec(String source, String target, String mode, boolean isNamedVolume) {
            this.source = source;
            this.target = target;
            this.mode = mode;
            this.isNamedVolume = isNamedVolume;
        }

        String toSpecLine() {
            return source + ":" + target + (mode != null && !mode.isEmpty() ? ":" + mode : "");
        }
    }

    static final class ConflictReport {
        final List<String> errors;
        final List<String> warnings;

        ConflictReport(List<String> errors, List<String> warnings) {
            this.errors = errors;
            this.warnings = warnings;
        }

        boolean hasErrors() { return !errors.isEmpty(); }
        boolean hasWarnings() { return !warnings.isEmpty(); }
    }

    /** Suggest a sensible container-side mount path based on the selected image name. */
    static String suggestMountTarget(String imageRef) {
        if (imageRef == null || imageRef.trim().isEmpty()) return "/data";
        String low = imageRef.trim().toLowerCase(Locale.ROOT);
        int slash = low.lastIndexOf('/');
        String repoTag = slash >= 0 ? low.substring(slash + 1) : low;
        int colon = repoTag.indexOf(':');
        String repo = colon >= 0 ? repoTag.substring(0, colon) : repoTag;
        if (repo.contains("nginx")) return "/usr/share/nginx/html";
        if (repo.contains("httpd") || repo.contains("apache")) return "/usr/local/apache2/htdocs";
        if (repo.contains("caddy")) return "/usr/share/caddy";
        if (repo.contains("postgres")) return "/var/lib/postgresql/data";
        if (repo.contains("mysql") || repo.contains("mariadb")) return "/var/lib/mysql";
        if (repo.contains("mongo")) return "/data/db";
        if (repo.contains("python") || repo.contains("node") || repo.contains("golang") || repo.contains("rust")) {
            return "/workspace";
        }
        return "/data";
    }

    /** Suggest a default host:container port mapping for well-known web images; empty otherwise. */
    static String suggestDefaultPort(String imageRef) {
        if (imageRef == null || imageRef.trim().isEmpty()) return "";
        String low = imageRef.trim().toLowerCase(Locale.ROOT);
        int slash = low.lastIndexOf('/');
        String repoTag = slash >= 0 ? low.substring(slash + 1) : low;
        int colon = repoTag.indexOf(':');
        String repo = colon >= 0 ? repoTag.substring(0, colon) : repoTag;
        if (repo.contains("nginx") || repo.contains("httpd") || repo.contains("apache") || repo.contains("caddy")) {
            return "18080:80";
        }
        return "";
    }

    /** Suggest an isolated host directory under /persist/apps/<slug> instead of bare /persist. */
    static String suggestIsolatedHostDir(String imageRef) {
        if (imageRef == null || imageRef.trim().isEmpty()) return "/persist/apps/my-app";
        String low = imageRef.trim().toLowerCase(Locale.ROOT);
        int slash = low.lastIndexOf('/');
        String repoTag = slash >= 0 ? low.substring(slash + 1) : low;
        int colon = repoTag.indexOf(':');
        String repo = colon >= 0 ? repoTag.substring(0, colon) : repoTag;
        String clean = repo.replaceAll("[^a-z0-9._-]", "-");
        if (clean.isEmpty()) clean = "my-app";
        return "/persist/apps/" + clean;
    }

    /** Parse multiline mount text (`source:target[:ro|rw]`) into structured MountSpec items. */
    static List<MountSpec> parseMountSpecs(String mountsText) {
        List<MountSpec> out = new ArrayList<>();
        if (mountsText == null || mountsText.trim().isEmpty()) return out;
        for (String raw : mountsText.split("\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split(":", -1);
            String src = parts.length > 0 ? parts[0].trim() : "";
            String tgt = parts.length > 1 ? parts[1].trim() : "";
            String mode = parts.length > 2 ? parts[2].trim().toLowerCase(Locale.ROOT) : "rw";
            if (mode.isEmpty()) mode = "rw";
            boolean isVol = !src.startsWith("/");
            out.add(new MountSpec(src, tgt, mode, isVol));
        }
        return out;
    }

    /**
     * Detect mount errors (invalid syntax, duplicate container target paths, invalid mode)
     * and warnings (exposing bare /persist or /persist/docker to a container).
     */
    static ConflictReport detectMountConflicts(String mountsText) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (mountsText == null || mountsText.trim().isEmpty()) {
            return new ConflictReport(errors, warnings);
        }
        Set<String> seenTargets = new HashSet<>();
        int lineNo = 0;
        for (String raw : mountsText.split("\\n")) {
            lineNo++;
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split(":", -1);
            if (parts.length < 2 || parts.length > 3) {
                errors.add("第 " + lineNo + " 行挂载格式错误，应为 源路径或卷名:容器路径[:ro|rw]");
                continue;
            }
            String src = parts[0].trim();
            String tgt = parts[1].trim();
            String mode = parts.length == 3 ? parts[2].trim().toLowerCase(Locale.ROOT) : "rw";
            if (src.isEmpty() || tgt.isEmpty()) {
                errors.add("第 " + lineNo + " 行源路径或容器路径不能为空");
                continue;
            }
            if (!tgt.startsWith("/")) {
                errors.add("第 " + lineNo + " 行容器路径必须以 / 开头：" + tgt);
            }
            if (!"rw".equals(mode) && !"ro".equals(mode)) {
                errors.add("第 " + lineNo + " 行挂载模式仅支持 rw 或 ro：" + mode);
            }
            String normTgt = FileManagerOps.normalizePath(tgt);
            if (!seenTargets.add(normTgt)) {
                errors.add("容器目标路径冲突：" + normTgt + " 被重复挂载");
            }
            if (src.startsWith("/")) {
                String normSrc = FileManagerOps.normalizePath(src);
                if ("/persist".equals(normSrc)) {
                    warnings.add("不建议直接将整个 /persist 暴露给容器，建议改用独立业务目录（如 /persist/apps/<应用名>）");
                } else if (normSrc.equals("/persist/docker") || normSrc.startsWith("/persist/docker/")) {
                    warnings.add("挂载路径涉及 Docker 内部目录 " + normSrc + "，可能导致元数据损坏");
                }
            }
        }
        return new ConflictReport(errors, warnings);
    }

    /**
     * Parse `docker ps -a --format '{{.Names}}\t{{.Mounts}}'` and map each volume/mount source
     * to the list of container names using it.
     */
    static Map<String, List<String>> parseVolumeUsage(String psMountsOutput) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        if (psMountsOutput == null || psMountsOutput.trim().isEmpty()) return map;
        for (String line : psMountsOutput.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] cols = t.split("\t", -1);
            if (cols.length < 2) continue;
            String ctr = cols[0].trim();
            String mounts = cols[1].trim();
            if (ctr.isEmpty() || mounts.isEmpty()) continue;
            for (String m : mounts.split(",")) {
                String k = m.trim();
                if (k.isEmpty()) continue;
                List<String> users = map.get(k);
                if (users == null) {
                    users = new ArrayList<>();
                    map.put(k, users);
                }
                if (!users.contains(ctr)) users.add(ctr);
            }
        }
        return map;
    }

    /**
     * Rewrite the container-side target path of the first non-empty mount line (source:target[:mode])
     * while preserving its source, optional mode suffix (:ro/:rw), and any subsequent mount lines.
     */
    static String rewritePrimaryMountTarget(String mountsText, String newTarget) {
        if (mountsText == null || mountsText.trim().isEmpty()) return "";
        String target = (newTarget == null || newTarget.trim().isEmpty()) ? "/data" : newTarget.trim();
        if (!target.startsWith("/")) target = "/" + target;
        String[] lines = mountsText.split("\\n", -1);
        boolean replaced = false;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            String raw = lines[i];
            String trimmed = raw.trim();
            if (!replaced && !trimmed.isEmpty()) {
                String[] parts = trimmed.split(":", -1);
                String src = parts[0].trim();
                if (!src.isEmpty()) {
                    StringBuilder rebuilt = new StringBuilder(src).append(':').append(target);
                    if (parts.length >= 3 && !parts[2].trim().isEmpty()) {
                        rebuilt.append(':').append(parts[2].trim());
                    }
                    out.append(rebuilt);
                    replaced = true;
                    continue;
                }
            }
            out.append(raw);
        }
        return out.toString();
    }
}
