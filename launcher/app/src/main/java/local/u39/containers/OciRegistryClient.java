package local.u39.containers;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/**
 * 1.3 Pure-Java OCI / Docker Registry v2 Manifest & Platform Inspector.
 * - Supports GHCR (ghcr.io), Docker Hub (registry-1.docker.io), Quay (quay.io), LSCR (lscr.io).
 * - Checks both multi-arch OCI Index / Docker Manifest List and single-arch config blob.
 * - Strictly classifies ARM64 compatibility; never misreports amd64-only images as compatible.
 */
final class OciRegistryClient {
    enum ArchStatus {
        ARM64_SUPPORTED,
        AMD64_ONLY,
        AUTH_REQUIRED,
        NOT_FOUND,
        RATE_LIMITED,
        OFFLINE,
        UNKNOWN
    }

    static final class ImageRef {
        final String registry;
        final String repository;
        final String reference;
        final String normalized;

        ImageRef(String registry, String repository, String reference) {
            this.registry = registry;
            this.repository = repository;
            this.reference = reference;
            this.normalized = ("registry-1.docker.io".equals(registry)
                    ? (repository.startsWith("library/") ? repository.substring(8) : repository)
                    : registry + "/" + repository)
                    + (reference.startsWith("sha256:") ? "@" + reference : ":" + reference);
        }
    }

    static final class InspectResult {
        final ArchStatus status;
        final List<String> platforms;
        final String digest;
        final long estimatedBytes;
        final String detail;

        InspectResult(ArchStatus status, List<String> platforms, String digest, long estimatedBytes, String detail) {
            this.status = status;
            this.platforms = platforms == null ? Collections.emptyList() : Collections.unmodifiableList(platforms);
            this.digest = digest == null ? "" : digest;
            this.estimatedBytes = estimatedBytes;
            this.detail = detail == null ? "" : detail;
        }

        boolean isArm64Ready() { return status == ArchStatus.ARM64_SUPPORTED; }

        String badgeText() {
            switch (status) {
                case ARM64_SUPPORTED: return "linux/arm64 兼容";
                case AMD64_ONLY: return "仅 amd64（不兼容 U39）";
                case AUTH_REQUIRED: return "需要仓库登录";
                case NOT_FOUND: return "标签不存在";
                case RATE_LIMITED: return "API 限流";
                case OFFLINE: return "当前离线";
                default: return "架构未知";
            }
        }
    }

    static ImageRef parseImageRef(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty() || s.contains(" ") || s.contains("\n") || s.contains("\t")) return null;
        String reference = "latest";
        int atIdx = s.indexOf('@');
        if (atIdx > 0) {
            reference = s.substring(atIdx + 1);
            s = s.substring(0, atIdx);
        } else {
            int lastSlash = s.lastIndexOf('/');
            int lastColon = s.lastIndexOf(':');
            if (lastColon > lastSlash) {
                reference = s.substring(lastColon + 1);
                s = s.substring(0, lastColon);
            }
        }
        String registry = "registry-1.docker.io";
        String repo = s;
        int firstSlash = s.indexOf('/');
        if (firstSlash > 0) {
            String first = s.substring(0, firstSlash);
            if (first.contains(".") || first.contains(":") || "localhost".equals(first)) {
                registry = "docker.io".equalsIgnoreCase(first) || "index.docker.io".equalsIgnoreCase(first)
                        ? "registry-1.docker.io" : first.toLowerCase(Locale.ROOT);
                repo = s.substring(firstSlash + 1);
            }
        }
        if ("registry-1.docker.io".equals(registry) && !repo.contains("/")) {
            repo = "library/" + repo;
        }
        if (repo.isEmpty() || reference.isEmpty()) return null;
        return new ImageRef(registry, repo, reference);
    }

    static InspectResult inspect(String rawRef, Proxy proxy, boolean online) {
        if (!online) {
            return new InspectResult(ArchStatus.OFFLINE, Collections.emptyList(), "", -1, "当前为离线模式，请在设置中开启联网后检测");
        }
        ImageRef ref = parseImageRef(rawRef);
        if (ref == null) {
            return new InspectResult(ArchStatus.UNKNOWN, Collections.emptyList(), "", -1, "镜像地址格式无效");
        }
        try {
            String path = "/v2/" + ref.repository + "/manifests/" + ref.reference;
            String accept = "application/vnd.oci.image.index.v1+json, "
                    + "application/vnd.docker.distribution.manifest.list.v2+json, "
                    + "application/vnd.oci.image.manifest.v1+json, "
                    + "application/vnd.docker.distribution.manifest.v2+json";
            HttpResp resp = fetchHttps(ref.registry, path, accept, null, proxy);
            String token = null;
            if (resp.code == 401 && resp.wwwAuth != null) {
                token = fetchBearerToken(resp.wwwAuth, proxy);
                if (token == null) {
                    return new InspectResult(ArchStatus.AUTH_REQUIRED, Collections.emptyList(), "", -1, "镜像仓库要求认证登录");
                }
                resp = fetchHttps(ref.registry, path, accept, token, proxy);
            }
            if (resp.code == 401 || resp.code == 403) {
                return new InspectResult(ArchStatus.AUTH_REQUIRED, Collections.emptyList(), "", -1, "私有镜像或需要登录 (" + resp.code + ")");
            }
            if (resp.code == 404) {
                return new InspectResult(ArchStatus.NOT_FOUND, Collections.emptyList(), "", -1, "未找到镜像或标签 (" + ref.reference + ")");
            }
            if (resp.code == 429) {
                return new InspectResult(ArchStatus.RATE_LIMITED, Collections.emptyList(), "", -1, "镜像仓库请求限流，请稍后重试");
            }
            if (resp.code != 200) {
                return new InspectResult(ArchStatus.UNKNOWN, Collections.emptyList(), "", -1, "查询清单失败 (HTTP " + resp.code + ")");
            }
            String digest = resp.digest != null ? resp.digest : "";
            String body = resp.body;
            if (body.contains("\"manifests\"")) {
                return parseManifestListJson(body, digest);
            }
            // Single-arch manifest: inspect config blob for os/architecture
            String configDigest = extractConfigDigest(body);
            long layerSize = sumLayerSizes(body);
            if (configDigest != null && !configDigest.isEmpty()) {
                HttpResp cfg = fetchHttps(ref.registry, "/v2/" + ref.repository + "/blobs/" + configDigest,
                        "application/octet-stream", token, proxy);
                if (cfg.code == 200) {
                    return parseConfigArchJson(cfg.body, digest, layerSize);
                }
            }
            return new InspectResult(ArchStatus.UNKNOWN, Collections.emptyList(), digest, layerSize, "单架构清单，无法读取平台配置");
        } catch (IOException e) {
            return new InspectResult(ArchStatus.UNKNOWN, Collections.emptyList(), "", -1, "网络请求失败: " + e.getMessage());
        }
    }

    /** Pure-Java parser for OCI Index / Docker Manifest List (unit-testable offline). */
    static InspectResult parseManifestListJson(String json, String headerDigest) {
        Set<String> platforms = new LinkedHashSet<>();
        boolean hasArm64 = false;
        boolean hasAmd64 = false;
        String armDigest = headerDigest == null ? "" : headerDigest;
        // Match platform objects: "architecture":"arm64" ... "os":"linux" (in either key order)
        Pattern platBlock = Pattern.compile("\"platform\"\\s*:\\s*\\{([^}]*)\\}");
        Matcher m = platBlock.matcher(json);
        while (m.find()) {
            String block = m.group(1);
            String os = extractJsonString(block, "os");
            String arch = extractJsonString(block, "architecture");
            if (os == null || arch == null || "unknown".equals(os) || "unknown".equals(arch)) continue;
            String p = os + "/" + arch;
            platforms.add(p);
            if ("linux".equals(os) && ("arm64".equals(arch) || "aarch64".equals(arch))) hasArm64 = true;
            if ("linux".equals(os) && ("amd64".equals(arch) || "x86_64".equals(arch))) hasAmd64 = true;
        }
        List<String> list = new ArrayList<>(platforms);
        if (hasArm64) {
            return new InspectResult(ArchStatus.ARM64_SUPPORTED, list, armDigest, -1,
                    "支持架构: " + String.join(", ", list));
        }
        if (hasAmd64 || !list.isEmpty()) {
            return new InspectResult(ArchStatus.AMD64_ONLY, list, armDigest, -1,
                    "仅提供 " + String.join(", ", list) + "，不含 linux/arm64");
        }
        return new InspectResult(ArchStatus.UNKNOWN, list, armDigest, -1, "清单未声明平台架构");
    }

    /** Pure-Java parser for single-arch image config JSON (unit-testable offline). */
    static InspectResult parseConfigArchJson(String configJson, String digest, long estimatedBytes) {
        String os = extractJsonString(configJson, "os");
        String arch = extractJsonString(configJson, "architecture");
        if (os == null || arch == null) {
            return new InspectResult(ArchStatus.UNKNOWN, Collections.emptyList(), digest, estimatedBytes, "配置中未找到 os/architecture");
        }
        String p = os + "/" + arch;
        List<String> list = Collections.singletonList(p);
        if ("linux".equals(os) && ("arm64".equals(arch) || "aarch64".equals(arch))) {
            return new InspectResult(ArchStatus.ARM64_SUPPORTED, list, digest, estimatedBytes, "单架构镜像: " + p);
        }
        return new InspectResult(ArchStatus.AMD64_ONLY, list, digest, estimatedBytes, "单架构镜像仅支持 " + p + "，不兼容 ARM64");
    }

    static String extractConfigDigest(String manifestJson) {
        Matcher m = Pattern.compile("\"config\"\\s*:\\s*\\{[^}]*\"digest\"\\s*:\\s*\"(sha256:[a-f0-9]+)\"").matcher(manifestJson);
        return m.find() ? m.group(1) : null;
    }

    static long sumLayerSizes(String manifestJson) {
        Matcher m = Pattern.compile("\"size\"\\s*:\\s*([0-9]+)").matcher(manifestJson);
        long total = 0;
        int count = 0;
        while (m.find()) {
            try { total += Long.parseLong(m.group(1)); count++; } catch (NumberFormatException ignored) { }
        }
        return count > 0 ? total : -1;
    }

    private static String extractJsonString(String text, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]+)\"").matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static final class HttpResp {
        final int code;
        final String body;
        final String wwwAuth;
        final String digest;
        HttpResp(int code, String body, String wwwAuth, String digest) {
            this.code = code; this.body = body; this.wwwAuth = wwwAuth; this.digest = digest;
        }
    }

    private static HttpResp fetchHttps(String host, String path, String accept, String bearerToken, Proxy proxy) throws IOException {
        URL url = new URL("https", host, path);
        HttpURLConnection conn = (HttpURLConnection) (proxy != null ? url.openConnection(proxy) : url.openConnection());
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(9000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "U39-Linux/1.3");
        if (accept != null) conn.setRequestProperty("Accept", accept);
        if (bearerToken != null) conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        try {
            int code = conn.getResponseCode();
            String wwwAuth = conn.getHeaderField("WWW-Authenticate");
            String digest = conn.getHeaderField("Docker-Content-Digest");
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readLimited(in, 256 * 1024);
            return new HttpResp(code, body, wwwAuth, digest);
        } finally {
            conn.disconnect();
        }
    }

    private static String fetchBearerToken(String wwwAuth, Proxy proxy) throws IOException {
        String realm = extractAuthParam(wwwAuth, "realm");
        String service = extractAuthParam(wwwAuth, "service");
        String scope = extractAuthParam(wwwAuth, "scope");
        if (realm == null) return null;
        StringBuilder q = new StringBuilder();
        if (service != null) q.append("service=").append(URLEncoder.encode(service, "UTF-8"));
        if (scope != null) {
            if (q.length() > 0) q.append('&');
            q.append("scope=").append(URLEncoder.encode(scope, "UTF-8"));
        }
        URL url = new URL(q.length() > 0 ? (realm + (realm.contains("?") ? "&" : "?") + q) : realm);
        HttpURLConnection conn = (HttpURLConnection) (proxy != null ? url.openConnection(proxy) : url.openConnection());
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(9000);
        conn.setRequestProperty("User-Agent", "U39-Linux/1.3");
        try {
            if (conn.getResponseCode() != 200) return null;
            String body = readLimited(conn.getInputStream(), 65536);
            String tok = extractJsonString(body, "token");
            return tok != null ? tok : extractJsonString(body, "access_token");
        } finally {
            conn.disconnect();
        }
    }

    private static String extractAuthParam(String header, String key) {
        Matcher m = Pattern.compile(Pattern.quote(key) + "=\"([^\"]+)\"").matcher(header);
        return m.find() ? m.group(1) : null;
    }

    private static String readLimited(InputStream in, int maxBytes) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0, n;
        while ((n = in.read(buf)) != -1) {
            int keep = Math.min(n, maxBytes - total);
            if (keep > 0) { out.write(buf, 0, keep); total += keep; }
            if (total >= maxBytes) break;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
