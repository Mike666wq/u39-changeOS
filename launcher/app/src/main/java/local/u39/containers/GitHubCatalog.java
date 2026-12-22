package local.u39.containers;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/**
 * 1.3 GitHub Open-Source Project Discovery & Evidence-Based Image Extraction.
 * - Accepts GitHub repo link, owner/repo, direct OCI image, or search query.
 * - Extracts container images strictly from official compose files & README evidence;
 *   NEVER fabricates GHCR owner/repo paths as official.
 * - Detects multi-service compose setups, missing .env/config files, sensitive flags
 *   (privileged, docker.sock, host mounts), and source-only/Dockerfile-only repos.
 * - Persists favorites & recent repos in files/github_history.tsv.
 */
final class GitHubCatalog {
    enum InputKind { GITHUB_REPO, DIRECT_IMAGE, SEARCH_QUERY }
    enum DiscoveryError { NONE, OFFLINE, RATE_LIMITED, AUTH_REQUIRED, NOT_FOUND, NETWORK_ERROR }

    static final class ParsedInput {
        final InputKind kind;
        final String owner;
        final String repo;
        final String imageRef;
        final String query;
        ParsedInput(InputKind kind, String owner, String repo, String imageRef, String query) {
            this.kind = kind; this.owner = owner; this.repo = repo; this.imageRef = imageRef; this.query = query;
        }
    }

    static final class ImageCandidate {
        final String imageRef;
        final String sourceEvidence;
        final String serviceName;
        final boolean verifiedOfficial;
        final boolean composeComponent;
        final List<String> ports;
        final List<String> volumes;
        final List<String> envVars;
        final List<String> sensitiveFlags;

        ImageCandidate(String imageRef, String sourceEvidence, String serviceName,
                       boolean verifiedOfficial, boolean composeComponent,
                       List<String> ports, List<String> volumes, List<String> envVars,
                       List<String> sensitiveFlags) {
            this.imageRef = imageRef;
            this.sourceEvidence = sourceEvidence;
            this.serviceName = serviceName == null ? "" : serviceName;
            this.verifiedOfficial = verifiedOfficial;
            this.composeComponent = composeComponent;
            this.ports = ports == null ? Collections.emptyList() : Collections.unmodifiableList(ports);
            this.volumes = volumes == null ? Collections.emptyList() : Collections.unmodifiableList(volumes);
            this.envVars = envVars == null ? Collections.emptyList() : Collections.unmodifiableList(envVars);
            this.sensitiveFlags = sensitiveFlags == null ? Collections.emptyList() : Collections.unmodifiableList(sensitiveFlags);
        }
    }

    static final class RepoSummary {
        final String fullName;
        final String description;
        final String defaultImage;
        final int defaultContainerPort;
        final String defaultVolume;
        final String category;
        final int stars;

        RepoSummary(String fullName, String description, String defaultImage,
                    int defaultContainerPort, String defaultVolume, String category, int stars) {
            this.fullName = fullName;
            this.description = description;
            this.defaultImage = defaultImage;
            this.defaultContainerPort = defaultContainerPort;
            this.defaultVolume = defaultVolume;
            this.category = category;
            this.stars = stars;
        }
    }

    static final class DiscoveryResult {
        final DiscoveryError error;
        final String errorMessage;
        final String owner;
        final String repo;
        final String description;
        final int stars;
        final boolean hasDockerfile;
        final boolean multiService;
        final String rawComposeYaml;
        final String composeFileName;
        final List<ImageCandidate> candidates;
        final List<String> missingHints;
        final List<String> sensitiveWarnings;

        DiscoveryResult(DiscoveryError error, String errorMessage, String owner, String repo,
                        String description, int stars, boolean hasDockerfile, boolean multiService,
                        String rawComposeYaml, String composeFileName,
                        List<ImageCandidate> candidates, List<String> missingHints,
                        List<String> sensitiveWarnings) {
            this.error = error;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
            this.owner = owner == null ? "" : owner;
            this.repo = repo == null ? "" : repo;
            this.description = description == null ? "" : description;
            this.stars = stars;
            this.hasDockerfile = hasDockerfile;
            this.multiService = multiService;
            this.rawComposeYaml = rawComposeYaml == null ? "" : rawComposeYaml;
            this.composeFileName = composeFileName == null ? "" : composeFileName;
            this.candidates = candidates == null ? Collections.emptyList() : Collections.unmodifiableList(candidates);
            this.missingHints = missingHints == null ? Collections.emptyList() : Collections.unmodifiableList(missingHints);
            this.sensitiveWarnings = sensitiveWarnings == null ? Collections.emptyList() : Collections.unmodifiableList(sensitiveWarnings);
        }

        boolean noPrebuiltImage() { return error == DiscoveryError.NONE && candidates.isEmpty(); }
        String fullName() { return owner.isEmpty() ? repo : (owner + "/" + repo); }
    }

    /** Curated ARM64-friendly GitHub open-source projects (shown on Images home offline or online). */
    static final List<RepoSummary> CURATED = Arrays.asList(
        new RepoSummary("louislam/uptime-kuma", "高颜值自托管服务状态监控面板", "louislam/uptime-kuma:1", 3001, "/persist/uptime-kuma:/app/data", "监控与运维", 60000),
        new RepoSummary("usememos/memos", "轻量开源自托管笔记与备忘录 (GHCR)", "ghcr.io/usememos/memos:stable", 5230, "/persist/memos:/var/opt/memos", "笔记与知识", 35000),
        new RepoSummary("filebrowser/filebrowser", "Web 端可视化文件管理器", "filebrowser/filebrowser:latest", 80, "/persist/www:/srv", "文件与存储", 27000),
        new RepoSummary("nginxinc/docker-nginx", "官方 Nginx 静态站与反向代理", "nginx:alpine", 80, "/persist/www:/usr/share/nginx/html", "Web 与反代", 2000),
        new RepoSummary("caddyserver/caddy", "现代化轻量 Web 服务器与反代", "caddy:2-alpine", 80, "/persist/www:/usr/share/caddy", "Web 与反代", 60000),
        new RepoSummary("go-gitea/gitea", "轻量自托管 Git 代码仓库服务", "gitea/gitea:latest", 3000, "/persist/gitea:/data", "开发与协作", 45000),
        new RepoSummary("alist-org/alist", "多存储网盘聚合与 WebDAV 服务", "xhofe/alist:latest", 5244, "/persist/alist:/opt/alist/data", "文件与存储", 45000),
        new RepoSummary("actualbudget/actual-server", "本地优先开源个人记账服务", "actualbudget/actual-server:latest", 5006, "/persist/actual:/data", "效率工具", 3000)
    );

    static ParsedInput parseInput(String raw) {
        if (raw == null) return new ParsedInput(InputKind.SEARCH_QUERY, "", "", "", "");
        String s = raw.trim();
        if (s.isEmpty()) return new ParsedInput(InputKind.SEARCH_QUERY, "", "", "", "");
        // 1. Direct OCI registry image reference
        if (s.matches("(?i)^(ghcr\\.io|quay\\.io|lscr\\.io|docker\\.io|registry\\.k8s\\.io)/[A-Za-z0-9._/-]+(:[A-Za-z0-9._-]+|@sha256:[a-f0-9]+)?$")) {
            return new ParsedInput(InputKind.DIRECT_IMAGE, "", "", s, s);
        }
        // 2. GitHub repo URL
        String stripped = s;
        if (stripped.toLowerCase(Locale.ROOT).startsWith("https:" + "//")) stripped = stripped.substring(8);
        else if (stripped.toLowerCase(Locale.ROOT).startsWith("http:" + "//")) stripped = stripped.substring(7);
        if (stripped.toLowerCase(Locale.ROOT).startsWith("www.")) stripped = stripped.substring(4);
        if (stripped.toLowerCase(Locale.ROOT).startsWith("github.com/")) {
            String rest = stripped.substring("github.com/".length());
            String[] segs = rest.split("/");
            if (segs.length >= 2 && segs[0].matches("[A-Za-z0-9_.-]+") && segs[1].matches("[A-Za-z0-9_.-]+")) {
                String owner = segs[0];
                String repo = segs[1];
                if (repo.endsWith(".git")) repo = repo.substring(0, repo.length() - 4);
                return new ParsedInput(InputKind.GITHUB_REPO, owner, repo, "", owner + "/" + repo);
            }
        }
        // 3. Shorthand owner/repo (no colon, no spaces, single slash)
        Matcher shortM = Pattern.compile("^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)$").matcher(s);
        if (shortM.matches() && !s.contains(":")) {
            return new ParsedInput(InputKind.GITHUB_REPO, shortM.group(1), shortM.group(2), "", s);
        }
        return new ParsedInput(InputKind.SEARCH_QUERY, "", "", "", s);
    }

    static List<RepoSummary> searchGitHubRepos(String query, Proxy proxy, boolean online) throws IOException {
        if (!online) throw new IOException("当前为离线模式，请在设置中开启联网后再搜索 GitHub");
        String encoded = URLEncoder.encode(query.trim() + " docker", "UTF-8");
        ApiResp resp = fetchGitHubApi("/search/repositories?q=" + encoded + "&sort=stars&per_page=10", proxy);
        if (resp.code == 403 || resp.code == 429) throw new IOException("GitHub API 限流，请稍后重试或配置代理");
        if (resp.code != 200) throw new IOException("GitHub 搜索失败 (HTTP " + resp.code + ")");
        List<RepoSummary> out = new ArrayList<>();
        try {
            org.json.JSONObject root = new org.json.JSONObject(resp.body);
            org.json.JSONArray items = root.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    org.json.JSONObject o = items.getJSONObject(i);
                    String full = o.optString("full_name", "").trim();
                    if (full.isEmpty()) continue;
                    String desc = o.optString("description", "").trim();
                    int stars = o.optInt("stargazers_count", 0);
                    out.add(new RepoSummary(full, desc.isEmpty() ? "GitHub 开源项目" : desc, "", 80, "", "GitHub 搜索", stars));
                }
            }
        } catch (org.json.JSONException e) {
            throw new IOException("解析 GitHub 返回失败");
        }
        return out;
    }

    static DiscoveryResult discoverRepo(String owner, String repo, Proxy proxy, boolean online) {
        if (!online) {
            return new DiscoveryResult(DiscoveryError.OFFLINE, "当前为离线模式，无法联网读取 GitHub 仓库元数据与镜像来源",
                    owner, repo, "", 0, false, false, "", "", Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        }
        try {
            ApiResp meta = fetchGitHubApi("/repos/" + owner + "/" + repo, proxy);
            if (meta.code == 404) {
                return new DiscoveryResult(DiscoveryError.NOT_FOUND, "未找到 GitHub 仓库 " + owner + "/" + repo + "（或为私有仓库）",
                        owner, repo, "", 0, false, false, "", "", Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            }
            if (meta.code == 401) {
                return new DiscoveryResult(DiscoveryError.AUTH_REQUIRED, "仓库需要 GitHub 认证访问",
                        owner, repo, "", 0, false, false, "", "", Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            }
            if (meta.code == 403 || meta.code == 429) {
                return new DiscoveryResult(DiscoveryError.RATE_LIMITED, "触发 GitHub API 匿名限流，请稍后重试或切换代理",
                        owner, repo, "", 0, false, false, "", "", Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            }
            if (meta.code != 200) {
                return new DiscoveryResult(DiscoveryError.NETWORK_ERROR, "GitHub API 返回 HTTP " + meta.code,
                        owner, repo, "", 0, false, false, "", "", Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            }
            String desc = "";
            int stars = 0;
            String defaultBranch = "main";
            try {
                org.json.JSONObject mObj = new org.json.JSONObject(meta.body);
                desc = mObj.optString("description", "").trim();
                stars = mObj.optInt("stargazers_count", 0);
                defaultBranch = mObj.optString("default_branch", "main");
            } catch (org.json.JSONException ignored) { }

            boolean hasDockerfile = false;
            String composeName = null;
            ApiResp contents = fetchGitHubApi("/repos/" + owner + "/" + repo + "/contents", proxy);
            if (contents.code == 200) {
                try {
                    org.json.JSONArray arr = new org.json.JSONArray(contents.body);
                    for (int i = 0; i < arr.length(); i++) {
                        String name = arr.getJSONObject(i).optString("name", "");
                        if (name.equalsIgnoreCase("Dockerfile")) hasDockerfile = true;
                        if (composeName == null && (name.equals("compose.yml") || name.equals("compose.yaml")
                                || name.equals("docker-compose.yml") || name.equals("docker-compose.yaml"))) {
                            composeName = name;
                        }
                    }
                } catch (org.json.JSONException ignored) { }
            }

            List<ImageCandidate> candidates = new ArrayList<>();
            Set<String> seenRefs = new LinkedHashSet<>();
            List<String> missingHints = new ArrayList<>();
            List<String> sensitiveWarnings = new ArrayList<>();
            String rawCompose = "";
            boolean multiService = false;

            if (composeName != null) {
                ApiResp cf = fetchRawGitHub(owner, repo, defaultBranch, composeName, proxy);
                if (cf.code == 200 && cf.body.length() > 0 && cf.body.length() <= 131072) {
                    rawCompose = cf.body;
                    ComposeParse cp = extractFromCompose(rawCompose, composeName, owner, repo);
                    for (ImageCandidate c : cp.candidates) {
                        if (seenRefs.add(c.imageRef)) candidates.add(c);
                    }
                    multiService = cp.serviceCount >= 2;
                    missingHints.addAll(cp.missingHints);
                    sensitiveWarnings.addAll(cp.sensitiveWarnings);
                }
            }

            ApiResp rm = fetchRawGitHub(owner, repo, defaultBranch, "README.md", proxy);
            if (rm.code != 200) rm = fetchRawGitHub(owner, repo, defaultBranch, "readme.md", proxy);
            if (rm.code == 200 && rm.body.length() > 0) {
                List<ImageCandidate> rmCands = extractFromReadme(rm.body, owner, repo);
                for (ImageCandidate c : rmCands) {
                    if (seenRefs.add(c.imageRef)) candidates.add(c);
                }
            }

            return new DiscoveryResult(DiscoveryError.NONE, "", owner, repo, desc, stars,
                    hasDockerfile, multiService, rawCompose, composeName == null ? "" : composeName,
                    candidates, missingHints, sensitiveWarnings);
        } catch (IOException e) {
            return new DiscoveryResult(DiscoveryError.NETWORK_ERROR, "连接 GitHub 失败: " + e.getMessage(),
                    owner, repo, "", 0, false, false, "", "", Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        }
    }

    static final class ComposeParse {
        final List<ImageCandidate> candidates;
        final int serviceCount;
        final List<String> missingHints;
        final List<String> sensitiveWarnings;
        ComposeParse(List<ImageCandidate> c, int sc, List<String> mh, List<String> sw) {
            candidates = c; serviceCount = sc; missingHints = mh; sensitiveWarnings = sw;
        }
    }

    /** Pure-Java compose evidence extractor (unit-testable offline). */
    static ComposeParse extractFromCompose(String yaml, String fileName, String owner, String repo) {
        List<ImageCandidate> out = new ArrayList<>();
        Set<String> missing = new LinkedHashSet<>();
        Set<String> sensitive = new LinkedHashSet<>();
        String[] lines = yaml.replace("\r\n", "\n").split("\n");
        boolean inServices = false;
        String currentSvc = null;
        String currentImg = null;
        List<String> ports = new ArrayList<>();
        List<String> vols = new ArrayList<>();
        List<String> envs = new ArrayList<>();
        List<String> svcSens = new ArrayList<>();
        String section = "";
        int svcCount = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int indent = leadingSpaces(line);
            if (indent == 0) {
                if (currentSvc != null && currentImg != null) {
                    out.add(buildComposeCandidate(currentImg, fileName, currentSvc, owner, repo, ports, vols, envs, svcSens));
                }
                currentSvc = null; currentImg = null;
                inServices = trimmed.startsWith("services:");
                section = "";
                continue;
            }
            if (!inServices) continue;
            if (indent == 2 && trimmed.endsWith(":") && !trimmed.startsWith("-")) {
                if (currentSvc != null && currentImg != null) {
                    out.add(buildComposeCandidate(currentImg, fileName, currentSvc, owner, repo, ports, vols, envs, svcSens));
                }
                currentSvc = trimmed.substring(0, trimmed.length() - 1).trim();
                currentImg = null;
                ports = new ArrayList<>(); vols = new ArrayList<>(); envs = new ArrayList<>(); svcSens = new ArrayList<>();
                section = "";
                svcCount++;
                continue;
            }
            if (currentSvc == null) continue;
            if (trimmed.startsWith("image:")) {
                currentImg = stripYamlVal(trimmed.substring(6));
                section = "";
            } else if (trimmed.startsWith("ports:")) {
                section = "ports";
            } else if (trimmed.startsWith("volumes:")) {
                section = "volumes";
            } else if (trimmed.startsWith("environment:")) {
                section = "env";
            } else if (trimmed.startsWith("env_file:")) {
                missing.add("服务 " + currentSvc + " 引用了外部 env_file（需手动创建 .env）");
                section = "env_file";
            } else if (trimmed.startsWith("privileged:") && trimmed.contains("true")) {
                svcSens.add("privileged: true（特权模式）");
                sensitive.add("服务 " + currentSvc + " 请求特权模式 (privileged: true)");
            } else if (trimmed.startsWith("network_mode:") && trimmed.contains("host")) {
                svcSens.add("network_mode: host");
                sensitive.add("服务 " + currentSvc + " 使用宿主网络模式 (network_mode: host)");
            } else if (trimmed.startsWith("- ")) {
                String item = stripYamlVal(trimmed.substring(2));
                if ("ports".equals(section)) ports.add(item);
                else if ("volumes".equals(section)) {
                    vols.add(item);
                    if (item.contains("docker.sock")) {
                        svcSens.add("挂载 docker.sock");
                        sensitive.add("服务 " + currentSvc + " 挂载了 Docker Socket (" + item + ")");
                    } else if (item.startsWith("/:") || item.startsWith("/etc:") || item.startsWith("/proc:") || item.startsWith("/sys:")) {
                        svcSens.add("挂载敏感宿主目录 " + item);
                        sensitive.add("服务 " + currentSvc + " 挂载了敏感宿主目录 (" + item + ")");
                    } else if (item.startsWith("./")) {
                        missing.add("服务 " + currentSvc + " 依赖本地相对路径挂载 " + item + "（建议改为 /persist/...）");
                    }
                } else if ("env".equals(section)) {
                    envs.add(item);
                }
            } else if ("env".equals(section) && trimmed.contains(":")) {
                envs.add(trimmed.replaceFirst(":\\s*", "="));
            }
        }
        if (currentSvc != null && currentImg != null) {
            out.add(buildComposeCandidate(currentImg, fileName, currentSvc, owner, repo, ports, vols, envs, svcSens));
        }
        if (yaml.contains("${")) {
            missing.add("Compose 文件包含环境变量占位符 (${...})，部署前请核对取值");
        }
        return new ComposeParse(out, svcCount, new ArrayList<>(missing), new ArrayList<>(sensitive));
    }

    private static ImageCandidate buildComposeCandidate(String img, String fileName, String svc,
            String owner, String repo, List<String> ports, List<String> vols, List<String> envs, List<String> sens) {
        boolean official = isLikelyOfficialForRepo(img, owner, repo) || isWellKnownBase(img);
        return new ImageCandidate(img, "仓库 " + fileName + " (service: " + svc + ")", svc,
                official, true, ports, vols, envs, sens);
    }

    /** Pure-Java README evidence extractor (unit-testable offline). Never fabricates GHCR paths. */
    static List<ImageCandidate> extractFromReadme(String readme, String owner, String repo) {
        List<ImageCandidate> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Matcher regM = Pattern.compile("(?i)\\b((?:ghcr\\.io|quay\\.io|lscr\\.io)/[a-z0-9_.-]+/[a-z0-9_.-]+(?:/[a-z0-9_.-]+)?(?::[a-z0-9_.-]+)?)").matcher(readme);
        while (regM.find()) {
            String ref = regM.group(1);
            if (!ref.contains(":")) ref = ref + ":latest";
            if (seen.add(ref)) {
                boolean official = isLikelyOfficialForRepo(ref, owner, repo);
                out.add(new ImageCandidate(ref, "README.md 镜像引用", "", official, false, null, null, null, null));
            }
        }
        Matcher pullM = Pattern.compile("(?i)docker\\s+pull\\s+([A-Za-z0-9._/-]+(?::[A-Za-z0-9._-]+)?)").matcher(readme);
        while (pullM.find()) {
            String ref = pullM.group(1);
            if (ref.startsWith("-")) continue;
            if (!ref.contains(":")) ref = ref + ":latest";
            if (seen.add(ref)) {
                boolean official = isLikelyOfficialForRepo(ref, owner, repo) || isWellKnownBase(ref);
                out.add(new ImageCandidate(ref, "README.md docker pull 命令", "", official, false, null, null, null, null));
            }
        }
        Matcher imgM = Pattern.compile("(?m)^\\s*image:\\s*[\"']?([A-Za-z0-9._/-]+(?::[A-Za-z0-9._-]+)?)[\"']?").matcher(readme);
        while (imgM.find()) {
            String ref = imgM.group(1);
            if (ref.contains("$") || ref.contains("<")) continue;
            if (!ref.contains(":")) ref = ref + ":latest";
            if (seen.add(ref)) {
                boolean official = isLikelyOfficialForRepo(ref, owner, repo) || isWellKnownBase(ref);
                out.add(new ImageCandidate(ref, "README.md Compose 示例", "", official, false, null, null, null, null));
            }
        }
        return out;
    }

    static boolean isLikelyOfficialForRepo(String imageRef, String owner, String repo) {
        String lowImg = imageRef.toLowerCase(Locale.ROOT);
        String lowOwner = owner == null ? "" : owner.toLowerCase(Locale.ROOT);
        String lowRepo = repo == null ? "" : repo.toLowerCase(Locale.ROOT);
        if (!lowOwner.isEmpty() && lowImg.contains(lowOwner + "/")) return true;
        if (!lowRepo.isEmpty() && lowImg.contains("/" + lowRepo + ":")) return true;
        return false;
    }

    private static boolean isWellKnownBase(String img) {
        String low = img.toLowerCase(Locale.ROOT);
        return low.startsWith("postgres:") || low.startsWith("redis:") || low.startsWith("mariadb:")
                || low.startsWith("mysql:") || low.startsWith("nginx:") || low.startsWith("caddy:")
                || low.startsWith("alpine:") || low.startsWith("busybox:");
    }

    private static int leadingSpaces(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') i++;
        return i;
    }

    private static String stripYamlVal(String v) {
        String s = v.trim();
        int hash = s.indexOf(" #");
        if (hash > 0) s = s.substring(0, hash).trim();
        if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
            if (s.length() >= 2) s = s.substring(1, s.length() - 1);
        }
        return s.trim();
    }

    static final class HistoryStore {
        private final File file;
        HistoryStore(File homeDir) { this.file = new File(homeDir, "github_history.tsv"); }

        synchronized List<String> listFavorites() { return readType("FAV"); }
        synchronized List<String> listRecents() { return readType("REC"); }

        synchronized boolean toggleFavorite(String fullName) {
            List<String> favs = readType("FAV");
            List<String> recs = readType("REC");
            boolean added;
            if (favs.contains(fullName)) { favs.remove(fullName); added = false; }
            else { favs.add(0, fullName); added = true; }
            writeAll(favs, recs);
            return added;
        }

        synchronized void recordRecent(String fullName) {
            if (fullName == null || fullName.trim().isEmpty()) return;
            List<String> favs = readType("FAV");
            List<String> recs = readType("REC");
            recs.remove(fullName);
            recs.add(0, fullName);
            while (recs.size() > 12) recs.remove(recs.size() - 1);
            writeAll(favs, recs);
        }

        private List<String> readType(String kind) {
            List<String> out = new ArrayList<>();
            if (!file.isFile()) return out;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] p = line.split("\t", -1);
                    if (p.length >= 2 && kind.equals(p[0]) && !p[1].trim().isEmpty()) out.add(p[1].trim());
                }
            } catch (IOException ignored) { }
            return out;
        }

        private void writeAll(List<String> favs, List<String> recs) {
            try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
                for (String f : favs) bw.write("FAV\t" + f + "\n");
                for (String r : recs) bw.write("REC\t" + r + "\n");
            } catch (IOException ignored) { }
        }
    }

    private static final class ApiResp {
        final int code;
        final String body;
        ApiResp(int code, String body) { this.code = code; this.body = body; }
    }

    private static ApiResp fetchGitHubApi(String path, Proxy proxy) throws IOException {
        URL url = new URL("https", "api.github.com", path);
        HttpURLConnection conn = (HttpURLConnection) (proxy != null ? url.openConnection(proxy) : url.openConnection());
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(9000);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent", "U39-Linux/1.3");
        try {
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            return new ApiResp(code, readLimited(in, 256 * 1024));
        } finally {
            conn.disconnect();
        }
    }

    private static ApiResp fetchRawGitHub(String owner, String repo, String branch, String filename, Proxy proxy) throws IOException {
        URL url = new URL("https", "raw.githubusercontent.com", "/" + owner + "/" + repo + "/" + branch + "/" + filename);
        HttpURLConnection conn = (HttpURLConnection) (proxy != null ? url.openConnection(proxy) : url.openConnection());
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(9000);
        conn.setRequestProperty("User-Agent", "U39-Linux/1.3");
        try {
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            return new ApiResp(code, readLimited(in, 131072));
        } finally {
            conn.disconnect();
        }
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
