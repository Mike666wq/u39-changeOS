package local.u39.containers;

import java.util.Locale;

/** Pure Java helpers for image-agnostic volume/directory container mounting. */
final class VolumeMountHelper {
    private VolumeMountHelper() {}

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
