package local.u39.containers;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * v7.1.0 Pure-Java Local OCI Registry (registry:2) client helpers.
 * - Manages loopback (127.0.0.1:5000) & LAN-forwarded (<tablet-ip>:39505) registry specs.
 * - Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class LocalRegistryClient {
    static final int DEFAULT_GUEST_PORT = 5000;
    static final int DEFAULT_HOST_PORT = 39505;
    static final String CONTAINER_NAME = "u39-registry";
    static final String DATA_DIR = "/persist/registry";
    static final String LOCAL_ENDPOINT = "127.0.0.1:5000";
    static final String PORT_LABEL = "私有镜像仓库 (Registry)";
    static final String PORT_PROJECT_ID = "local-registry";

    private static final Pattern REPO_SEGMENT = Pattern.compile("[a-z0-9]+([._-][a-z0-9]+)*");
    private static final Pattern TAG_PATTERN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._-]{0,127}");
    private static final Pattern HOST_PATTERN = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?");
    private static final Pattern SAFE_CONTAINER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");

    private LocalRegistryClient() { }

    static final class RepoTags {
        final String repository;
        final List<String> tags;

        RepoTags(String repository, List<String> tags) {
            this.repository = repository == null ? "" : repository;
            this.tags = tags == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(tags));
        }
    }

    static final class CatalogResult {
        final boolean reachable;
        final String endpoint;
        final List<RepoTags> repos;
        final String error;

        CatalogResult(boolean reachable, String endpoint, List<RepoTags> repos, String error) {
            this.reachable = reachable;
            this.endpoint = endpoint == null ? "" : endpoint;
            this.repos = repos == null ? Collections.<RepoTags>emptyList()
                    : Collections.unmodifiableList(new ArrayList<RepoTags>(repos));
            this.error = error == null ? "" : error;
        }
    }

    /**
     * Validates and normalizes an OCI repository name (lowercase segments separated by '/').
     * Returns empty string when invalid.
     */
    static String sanitizeRepoName(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty() || s.length() > 128) return "";
        if (s.contains("..") || s.contains("//") || s.indexOf('\\') >= 0) return "";
        String[] parts = s.split("/");
        for (String part : parts) {
            if (part.isEmpty() || !REPO_SEGMENT.matcher(part).matches()) return "";
        }
        return s;
    }

    /** Validates an OCI tag, returning empty string when invalid. */
    static String sanitizeTagOrEmpty(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || !TAG_PATTERN.matcher(s).matches()) return "";
        return s;
    }

    /** Validates an OCI tag, falling back to "latest" when null/blank. Returns "" if non-blank and invalid. */
    static String sanitizeTag(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "latest";
        return sanitizeTagOrEmpty(raw);
    }

    /**
     * Validates host:port registry endpoint (IPv4, hostname, localhost, 127.0.0.1, port 1..65535).
     * Returns empty string when invalid.
     */
    static String sanitizeRegistryEndpoint(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 128) return "";
        if (s.indexOf(' ') >= 0 || s.indexOf('\t') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) return "";
        int colon = s.lastIndexOf(':');
        if (colon <= 0 || colon >= s.length() - 1) return "";
        String host = s.substring(0, colon);
        String portStr = s.substring(colon + 1);
        if (!HOST_PATTERN.matcher(host).matches() || host.contains("..")) return "";
        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            return "";
        }
        if (port < 1 || port > 65535) return "";
        return host.toLowerCase(Locale.ROOT) + ":" + port;
    }

    static String buildImageRef(String registryEndpoint, String repo, String tag) {
        String ep = sanitizeRegistryEndpoint(registryEndpoint);
        if (ep.isEmpty()) throw new IllegalArgumentException("无效的镜像仓库地址: " + registryEndpoint);
        String safeRepo = sanitizeRepoName(repo);
        if (safeRepo.isEmpty()) throw new IllegalArgumentException("无效的仓库镜像名: " + repo);
        String safeTag = sanitizeTag(tag);
        if (safeTag.isEmpty()) throw new IllegalArgumentException("无效的镜像标签: " + tag);
        return ep + "/" + safeRepo + ":" + safeTag;
    }

    /**
     * Zero-dependency JSON string-array extractor for Registry v2 responses.
     * Handles whitespace, escaped quotes, and null values (e.g. {"tags": null}).
     */
    static List<String> parseJsonStringArray(String json, String key) {
        List<String> out = new ArrayList<>();
        if (json == null || key == null || key.isEmpty()) return out;
        String needle = "\"" + key + "\"";
        int idx = 0;
        while (idx < json.length()) {
            int k = json.indexOf(needle, idx);
            if (k < 0) return out;
            int pos = k + needle.length();
            while (pos < json.length() && Character.isWhitespace(json.charAt(pos))) pos++;
            if (pos < json.length() && json.charAt(pos) == ':') {
                pos++;
                while (pos < json.length() && Character.isWhitespace(json.charAt(pos))) pos++;
                if (pos >= json.length() || json.charAt(pos) != '[') {
                    return out; // e.g. null
                }
                pos++; // skip '['
                while (pos < json.length()) {
                    while (pos < json.length() && (Character.isWhitespace(json.charAt(pos)) || json.charAt(pos) == ',')) {
                        pos++;
                    }
                    if (pos >= json.length() || json.charAt(pos) == ']') break;
                    if (json.charAt(pos) != '"') {
                        // Skip unexpected token until comma or closing bracket
                        while (pos < json.length() && json.charAt(pos) != ',' && json.charAt(pos) != ']') pos++;
                        continue;
                    }
                    pos++; // skip opening '"'
                    StringBuilder sb = new StringBuilder();
                    while (pos < json.length()) {
                        char c = json.charAt(pos++);
                        if (c == '\\' && pos < json.length()) {
                            char esc = json.charAt(pos++);
                            if (esc == '"' || esc == '\\' || esc == '/') sb.append(esc);
                            else if (esc == 'n') sb.append('\n');
                            else if (esc == 'r') sb.append('\r');
                            else if (esc == 't') sb.append('\t');
                            else sb.append(esc);
                        } else if (c == '"') {
                            break;
                        } else {
                            sb.append(c);
                        }
                    }
                    out.add(sb.toString());
                }
                return out;
            }
            idx = k + needle.length();
        }
        return out;
    }

    static List<String> parseCatalogJson(String json) {
        return parseJsonStringArray(json, "repositories");
    }

    static List<String> parseTagsJson(String json) {
        return parseJsonStringArray(json, "tags");
    }

    /**
     * Builds an Alpine/BusyBox-safe POSIX sh script probing Registry v2 catalog and tags
     * without requiring jq inside the guest VM.
     */
    static String buildCatalogProbeCommand(int guestPort) {
        int port = (guestPort >= 1 && guestPort <= 65535) ? guestPort : DEFAULT_GUEST_PORT;
        String base = "http://127.0.0.1:" + port;
        return "base=" + FileGuard.shQuote(base) + "; "
                + "if command -v curl >/dev/null 2>&1; then "
                + "fetch() { curl -fsS --max-time 4 \"$1\" 2>/dev/null; }; "
                + "elif command -v wget >/dev/null 2>&1; then "
                + "fetch() { wget -qO- -T 4 \"$1\" 2>/dev/null; }; "
                + "else echo REG_NO_HTTP_CLIENT; exit 0; fi; "
                + "if ! fetch \"$base/v2/\" >/dev/null; then echo REG_DOWN; exit 0; fi; "
                + "echo REG_OK; "
                + "cat_json=$(fetch \"$base/v2/_catalog?n=200\" | tr -d '\\r\\n'); "
                + "printf 'CATALOG_JSON:%s\\n' \"$cat_json\"; "
                + "repos=$(printf '%s' \"$cat_json\" | sed -n 's/.*\"repositories\"[[:space:]]*:[[:space:]]*\\[\\([^]]*\\)\\].*/\\1/p' | tr ',' '\\n' | tr -d '\" \\t\\r\\n'); "
                + "for r in $repos; do "
                + "[ -n \"$r\" ] || continue; "
                + "case \"$r\" in *..*|*[!a-z0-9._/-]*) continue;; esac; "
                + "tj=$(fetch \"$base/v2/$r/tags/list\" | tr -d '\\r\\n'); "
                + "printf 'TAGS_JSON:%s:%s\\n' \"$r\" \"$tj\"; "
                + "done";
    }

    static CatalogResult parseProbeOutput(String output, String endpoint) {
        String ep = (endpoint == null || endpoint.trim().isEmpty()) ? LOCAL_ENDPOINT : endpoint.trim();
        if (output == null || output.trim().isEmpty()) {
            return new CatalogResult(false, ep, Collections.<RepoTags>emptyList(), "仓库无响应（请确认 Linux 与 Registry 容器已启动）");
        }
        boolean ok = false;
        boolean noClient = false;
        List<String> catalogRepos = new ArrayList<>();
        Map<String, List<String>> tagsByRepo = new LinkedHashMap<>();

        String normalized = output.replace("\r\n", "\n").replace('\r', '\n');
        for (String rawLine : normalized.split("\n")) {
            String line = rawLine.trim();
            if ("REG_NO_HTTP_CLIENT".equals(line)) {
                noClient = true;
            } else if ("REG_DOWN".equals(line)) {
                return new CatalogResult(false, ep, Collections.<RepoTags>emptyList(),
                        "无法连接 " + ep + "/v2/（请确认已部署并启动本地仓库容器）");
            } else if ("REG_OK".equals(line)) {
                ok = true;
            } else if (line.startsWith("CATALOG_JSON:")) {
                String json = line.substring("CATALOG_JSON:".length()).trim();
                for (String r : parseCatalogJson(json)) {
                    String safe = sanitizeRepoName(r);
                    if (!safe.isEmpty() && !catalogRepos.contains(safe)) {
                        catalogRepos.add(safe);
                    }
                }
            } else if (line.startsWith("TAGS_JSON:")) {
                String rest = line.substring("TAGS_JSON:".length());
                int sep = rest.indexOf(':');
                if (sep > 0) {
                    String repo = sanitizeRepoName(rest.substring(0, sep));
                    String json = rest.substring(sep + 1).trim();
                    if (!repo.isEmpty()) {
                        tagsByRepo.put(repo, parseTagsJson(json));
                    }
                }
            }
        }
        if (noClient) {
            return new CatalogResult(false, ep, Collections.<RepoTags>emptyList(), "客体缺少 curl / wget，无法查询私有仓库");
        }
        if (!ok) {
            return new CatalogResult(false, ep, Collections.<RepoTags>emptyList(), "仓库探测未返回有效状态：" + output.trim());
        }
        List<RepoTags> repos = new ArrayList<>();
        for (String r : catalogRepos) {
            List<String> tags = tagsByRepo.containsKey(r) ? tagsByRepo.get(r) : Collections.<String>emptyList();
            repos.add(new RepoTags(r, tags));
        }
        for (Map.Entry<String, List<String>> e : tagsByRepo.entrySet()) {
            if (!catalogRepos.contains(e.getKey())) {
                repos.add(new RepoTags(e.getKey(), e.getValue()));
            }
        }
        return new CatalogResult(true, ep, repos, "");
    }

    /** Builds a safe Registry v2 manifest delete command (requires delete enabled on registry:2). */
    static String buildDeleteTagCommand(int guestPort, String repo, String tag) {
        int port = (guestPort >= 1 && guestPort <= 65535) ? guestPort : DEFAULT_GUEST_PORT;
        String safeRepo = sanitizeRepoName(repo);
        if (safeRepo.isEmpty()) throw new IllegalArgumentException("无效仓库名: " + repo);
        String safeTag = sanitizeTagOrEmpty(tag);
        if (safeTag.isEmpty()) throw new IllegalArgumentException("无效标签: " + tag);
        String url = "http://127.0.0.1:" + port + "/v2/" + safeRepo + "/manifests/" + safeTag;
        String accept = "application/vnd.docker.distribution.manifest.v2+json, "
                + "application/vnd.oci.image.manifest.v1+json, "
                + "application/vnd.oci.image.index.v1+json, "
                + "application/vnd.docker.distribution.manifest.list.v2+json";
        return "set -e; "
                + "command -v curl >/dev/null 2>&1 || { echo '缺少 curl，请先安装或使用终端执行'; exit 1; }; "
                + "dig=$(curl -fsSI -H " + FileGuard.shQuote("Accept: " + accept) + " " + FileGuard.shQuote(url)
                + " | tr -d '\\r' | awk 'tolower($1)==\"docker-content-digest:\"{print $2}' | head -n1); "
                + "[ -n \"$dig\" ] || { echo '未获取到镜像 Digest（标签可能不存在）'; exit 1; }; "
                + "del_url=" + FileGuard.shQuote("http://127.0.0.1:" + port + "/v2/" + safeRepo + "/manifests/") + "\"$dig\"; "
                + "code=$(curl -sS -o /dev/null -w '%{http_code}' -X DELETE \"$del_url\"); "
                + "case \"$code\" in 200|202) echo \"已删除 " + safeRepo + ":" + safeTag + " ($dig)\";; "
                + "405) echo '仓库未开启删除功能（需 REGISTRY_STORAGE_DELETE_ENABLED=true）'; exit 1;; "
                + "*) echo \"删除失败 HTTP $code\"; exit 1;; esac";
    }

    /** Builds a safe garbage-collection command for the registry:2 container. */
    static String buildGarbageCollectCommand(String containerName) {
        String safeName = (containerName != null && SAFE_CONTAINER.matcher(containerName.trim()).matches())
                ? containerName.trim() : CONTAINER_NAME;
        return "set -e; "
                + "target=" + FileGuard.shQuote(safeName) + "; "
                + "if ! docker inspect \"$target\" >/dev/null 2>&1; then "
                + "target=$(docker ps --filter ancestor=registry:2 --format '{{.Names}}' | head -n1); fi; "
                + "[ -n \"$target\" ] || { echo '未找到运行中的 registry:2 容器'; exit 1; }; "
                + "docker exec \"$target\" bin/registry garbage-collect /etc/docker/registry/config.yml --delete-untagged";
    }

    /** Built-in ARM64 Compose YAML template for the local OCI Registry (registry:2). */
    static String buildRegistryComposeYaml() {
        return "services:\n"
                + "  registry:\n"
                + "    image: registry:2\n"
                + "    container_name: u39-registry\n"
                + "    restart: unless-stopped\n"
                + "    mem_limit: 128m\n"
                + "    cpus: 1.0\n"
                + "    ports:\n"
                + "      - \"${REGISTRY_PORT:-5000}:5000\"\n"
                + "    environment:\n"
                + "      - REGISTRY_STORAGE_DELETE_ENABLED=${REGISTRY_STORAGE_DELETE_ENABLED:-true}\n"
                + "    volumes:\n"
                + "      - /persist/registry:/var/lib/registry\n";
    }

    /** Generates copyable LAN Linux/PC daemon.json configuration & push/pull guide. */
    static String buildLanDaemonJsonSnippet(String lanIp, int hostPort) {
        String ip = (lanIp == null || lanIp.trim().isEmpty()) ? "<平板局域网IP>" : lanIp.trim();
        int port = (hostPort >= 1024 && hostPort <= 65535) ? hostPort : DEFAULT_HOST_PORT;
        String ep = ip + ":" + port;
        return "# 1. 在局域网其他 Linux/Docker 机器的 /etc/docker/daemon.json 中添加：\n"
                + "{\n"
                + "  \"insecure-registries\": [\"" + ep + "\"]\n"
                + "}\n\n"
                + "# 2. 重启该机器的 Docker 服务：\n"
                + "sudo systemctl restart docker\n\n"
                + "# 3. 若为 x86_64 机器，首次需启用 ARM64 跨架构模拟：\n"
                + "docker run --privileged --rm tonistiigi/binfmt --install arm64\n\n"
                + "# 4. 构建并推送 ARM64 镜像到平板私有仓库：\n"
                + "docker buildx build --platform linux/arm64 -t " + ep + "/demo/app:arm64 --push .\n\n"
                + "# 5. 平板本机可直接拉取（或通过 127.0.0.1:5000/demo/app:arm64 拉取）：\n"
                + "docker pull 127.0.0.1:5000/demo/app:arm64\n";
    }

    /** Finds an existing port forwarding rule bound to the local registry guest port or project ID. */
    static PortForwardStore.Mapping findRegistryMapping(PortForwardStore store) {
        if (store == null) return null;
        for (PortForwardStore.Mapping m : store.list()) {
            if (m.guestPort == DEFAULT_GUEST_PORT || PORT_PROJECT_ID.equals(m.projectId)) {
                return m;
            }
        }
        return null;
    }

    /**
     * Ensures a PortForwardStore mapping exists for guest port 5000 and updates its lanExposed flag.
     * Prefers host port 39505; falls back to suggestNextPair()[0] if 39505 is already occupied.
     */
    static PortForwardStore.Mapping ensureRegistryPortMapping(PortForwardStore store, boolean lanExposed) throws IOException {
        if (store == null) throw new IOException("端口存储未就绪");
        PortForwardStore.Mapping existing = findRegistryMapping(store);
        if (existing != null) {
            store.setLanExposed(existing.hostPort, lanExposed);
            return new PortForwardStore.Mapping(
                    existing.hostPort, existing.guestPort, existing.label,
                    existing.projectId, existing.httpPath, lanExposed, existing.enabled);
        }
        int hostPort = DEFAULT_HOST_PORT;
        String err = store.addOrUpdate(hostPort, DEFAULT_GUEST_PORT, PORT_LABEL, PORT_PROJECT_ID, "/v2/", lanExposed);
        if (err != null) {
            int fallbackHost = store.suggestNextPair()[0];
            err = store.addOrUpdate(fallbackHost, DEFAULT_GUEST_PORT, PORT_LABEL, PORT_PROJECT_ID, "/v2/", lanExposed);
            if (err != null) throw new IOException(err);
            hostPort = fallbackHost;
        }
        return new PortForwardStore.Mapping(hostPort, DEFAULT_GUEST_PORT, PORT_LABEL,
                PORT_PROJECT_ID, "/v2/", lanExposed, true);
    }
}
