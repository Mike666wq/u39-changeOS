package local.u39.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v7.1.0 Pure-Java ARM64 Source Build Environment & Multi-Node Build Workflow.
 * - Supports local UML ARM64 builder (with BuildKit -> legacy fallback & OOM-safe caps).
 * - Supports extensible remote LAN Linux SSH nodes (docker buildx --platform linux/arm64 --push).
 * - Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class Arm64BuildWorkflow {
    static final String BUILDER_ROOT = "/persist/builder";
    static final String SRC_ROOT = "/persist/builder/src";
    static final String CACHE_ROOT = "/persist/builder/cache";
    static final String LOGS_ROOT = "/persist/builder/logs";
    static final String SCRIPT_PATH = "/persist/builder/u39-build.sh";
    static final String BUILDER_CONTAINER = "u39-arm64-builder";
    static final String LOCAL_NODE_ID = "local-uml";

    private static final Pattern OWNER_REPO = Pattern.compile("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$");
    private static final Pattern HTTPS_GIT = Pattern.compile("^https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?/[A-Za-z0-9._~/%-]+$");
    private static final Pattern SSH_GIT = Pattern.compile("^git@[A-Za-z0-9.-]+:[A-Za-z0-9._/-]+$");
    private static final Pattern SAFE_BRANCH = Pattern.compile("^[A-Za-z0-9._/-]{1,80}$");
    private static final Pattern SAFE_REL_SEG = Pattern.compile("^[A-Za-z0-9._-]+$");
    private static final Pattern SAFE_ARG_KEY = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.:-]{0,126}[A-Za-z0-9])?$");
    private static final Pattern SAFE_SSH_USER = Pattern.compile("^[A-Za-z0-9._-]{1,48}$");
    private static final Pattern SAFE_PATH_SIMPLE = Pattern.compile("^[A-Za-z0-9._/~-]{1,160}$");
    private static final Pattern SAFE_NODE_ID = Pattern.compile("^[a-z0-9_-]{1,40}$");

    private Arm64BuildWorkflow() { }

    enum NodeType { LOCAL_UML, REMOTE_SSH_LINUX }
    enum BuildEngine { AUTO, DOCKER, PODMAN }

    static final class BuildNode {
        final String id;
        final String name;
        final NodeType type;
        final String host;
        final int sshPort;
        final String sshUser;
        final String sshKeyPath;
        final String archHint;
        final boolean supportsBuildx;
        final String remoteWorkDir;
        final String notes;

        BuildNode(String id, String name, NodeType type, String host, int sshPort,
                  String sshUser, String sshKeyPath, String archHint, boolean supportsBuildx,
                  String remoteWorkDir, String notes) {
            this.id = id == null ? "" : id.trim();
            this.name = name == null ? "" : name.trim();
            this.type = type == null ? NodeType.REMOTE_SSH_LINUX : type;
            this.host = host == null ? "" : host.trim();
            this.sshPort = (sshPort >= 1 && sshPort <= 65535) ? sshPort : 22;
            this.sshUser = sshUser == null ? "" : sshUser.trim();
            this.sshKeyPath = sshKeyPath == null ? "" : sshKeyPath.trim();
            this.archHint = (archHint == null || archHint.trim().isEmpty()) ? "unknown" : archHint.trim();
            this.supportsBuildx = supportsBuildx;
            this.remoteWorkDir = (remoteWorkDir == null || remoteWorkDir.trim().isEmpty()) ? "~/u39-builds" : remoteWorkDir.trim();
            this.notes = notes == null ? "" : notes.trim();
        }

        boolean isLocal() { return type == NodeType.LOCAL_UML; }

        static BuildNode localUml() {
            return new BuildNode(
                    LOCAL_NODE_ID,
                    "平板本机 UML (ARM64)",
                    NodeType.LOCAL_UML,
                    "127.0.0.1",
                    22,
                    "root",
                    "",
                    "arm64",
                    false,
                    SRC_ROOT,
                    "复用客体 dockerd / podman，推送至 127.0.0.1:5000；建议 1024 MiB 内存用于中小型项目"
            );
        }
    }

    static final class BuildSpec {
        final String repoUrl;
        final String branch;
        final String contextDir;
        final String dockerfilePath;
        final String targetRepo;
        final String targetTag;
        final String registryEndpoint;
        final BuildEngine engine;
        final List<String> buildArgs;
        final boolean limitConcurrency;
        final boolean cleanupSourceAfter;
        final boolean pruneBuilderCacheAfter;

        BuildSpec(String repoUrl, String branch, String contextDir, String dockerfilePath,
                  String targetRepo, String targetTag, String registryEndpoint, BuildEngine engine,
                  List<String> buildArgs, boolean limitConcurrency, boolean cleanupSourceAfter,
                  boolean pruneBuilderCacheAfter) {
            this.repoUrl = repoUrl == null ? "" : repoUrl.trim();
            this.branch = branch == null ? "" : branch.trim();
            this.contextDir = contextDir == null ? "." : contextDir.trim();
            this.dockerfilePath = dockerfilePath == null ? "Dockerfile" : dockerfilePath.trim();
            this.targetRepo = targetRepo == null ? "" : targetRepo.trim();
            this.targetTag = targetTag == null ? "arm64" : targetTag.trim();
            this.registryEndpoint = registryEndpoint == null ? LocalRegistryClient.LOCAL_ENDPOINT : registryEndpoint.trim();
            this.engine = engine == null ? BuildEngine.AUTO : engine;
            this.buildArgs = buildArgs == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(buildArgs));
            this.limitConcurrency = limitConcurrency;
            this.cleanupSourceAfter = cleanupSourceAfter;
            this.pruneBuilderCacheAfter = pruneBuilderCacheAfter;
        }
    }

    static final class DockerfileAudit {
        final boolean hasWarnings;
        final List<String> warnings;

        DockerfileAudit(boolean hasWarnings, List<String> warnings) {
            this.hasWarnings = hasWarnings;
            this.warnings = warnings == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(warnings));
        }
    }

    static final class BuildRecord {
        final long timestampMs;
        final String nodeId;
        final String nodeName;
        final String repoUrl;
        final String targetRef;
        final boolean success;
        final String summary;

        BuildRecord(long timestampMs, String nodeId, String nodeName, String repoUrl,
                    String targetRef, boolean success, String summary) {
            this.timestampMs = timestampMs;
            this.nodeId = nodeId == null ? "" : nodeId;
            this.nodeName = nodeName == null ? "" : nodeName;
            this.repoUrl = repoUrl == null ? "" : repoUrl;
            this.targetRef = targetRef == null ? "" : targetRef;
            this.success = success;
            this.summary = summary == null ? "" : summary;
        }
    }

    /**
     * Strictly validates & normalizes git repository URLs.
     * Supports owner/repo shorthand, https://, http://, and git@host:owner/repo.
     * Rejects file://, leading '-', whitespace, and shell metacharacters.
     */
    static String normalizeGitRepoUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 240 || s.startsWith("-")) return "";
        if (s.toLowerCase(Locale.ROOT).startsWith("file://")) return "";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || ";|&$`<>()'\"\\".indexOf(c) >= 0) return "";
        }
        if (OWNER_REPO.matcher(s).matches() && !s.contains("..")) {
            String clean = s.endsWith(".git") ? s : (s + ".git");
            return "https://github.com/" + clean;
        }
        if (HTTPS_GIT.matcher(s).matches() && !s.contains("..")) {
            return s;
        }
        if (SSH_GIT.matcher(s).matches() && !s.contains("..")) {
            return s;
        }
        return "";
    }

    /** Validates branch/tag name; returns "" if blank or invalid. */
    static String sanitizeBranch(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || s.startsWith("-") || s.contains("..")) return "";
        return SAFE_BRANCH.matcher(s).matches() ? s : "";
    }

    /** Derives lowercase OCI repo name from a git URL (e.g. https://github.com/Owner/Repo.git -> owner/repo). */
    static String deriveDefaultRepoName(String repoUrl) {
        String norm = normalizeGitRepoUrl(repoUrl);
        if (norm.isEmpty()) return "";
        String path = norm;
        if (path.startsWith("git@")) {
            int colon = path.indexOf(':');
            path = colon >= 0 ? path.substring(colon + 1) : path;
        } else {
            int scheme = path.indexOf("://");
            if (scheme >= 0) {
                int slash = path.indexOf('/', scheme + 3);
                path = slash >= 0 ? path.substring(slash + 1) : "";
            }
        }
        if (path.endsWith(".git")) path = path.substring(0, path.length() - 4);
        String sanitized = LocalRegistryClient.sanitizeRepoName(path);
        return sanitized.isEmpty() ? "local/app" : sanitized;
    }

    /** Derives filesystem-safe slug for /persist/builder/src/<slug> ([a-z0-9_-]{1,48}). */
    static String deriveSourceSlug(String repoUrl) {
        String repo = deriveDefaultRepoName(repoUrl);
        if (repo.isEmpty()) return "";
        String slug = repo.replace('/', '-').replaceAll("[^a-z0-9_-]", "-").replaceAll("-+", "-");
        while (slug.startsWith("-") || slug.startsWith("_")) slug = slug.substring(1);
        while (slug.endsWith("-") || slug.endsWith("_")) slug = slug.substring(0, slug.length() - 1);
        if (slug.isEmpty()) return "app";
        return slug.length() > 48 ? slug.substring(0, 48) : slug;
    }

    /**
     * Validates a relative path (contextDir or dockerfilePath).
     * Rejects leading '/', backslashes, '..' traversal, and shell metacharacters.
     * Strips leading './' segments so callers get clean POSIX paths.
     */
    static String sanitizeRelativePath(String raw, String fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String s = raw.trim();
        if (s.equals(".") || s.equals("./")) return fallback;
        if (s.startsWith("/") || s.startsWith("\\") || s.indexOf('\\') >= 0 || s.indexOf('\0') >= 0) return "";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || ";|&$`<>()'\" ".indexOf(c) >= 0) return "";
        }
        String[] parts = s.split("/");
        List<String> clean = new ArrayList<>();
        for (String p : parts) {
            if (p.isEmpty() || ".".equals(p)) continue;
            if ("..".equals(p)) return "";
            if (!SAFE_REL_SEG.matcher(p).matches()) return "";
            clean.add(p);
        }
        if (clean.isEmpty()) return fallback;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < clean.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(clean.get(i));
        }
        return sb.toString();
    }

    /**
     * Resolves the exact Dockerfile path inside /persist/builder/src/<slug>/...
     * Never includes '.' or '..' segments so it always satisfies FileGuard.isAllowedEditPath().
     */
    static String resolveGuestDockerfilePath(String slug, String contextDir, String dockerfilePath) {
        String safeSlug = (slug == null) ? "" : slug.trim().toLowerCase(Locale.ROOT);
        if (safeSlug.isEmpty() || !safeSlug.matches("[a-z0-9][a-z0-9_-]{0,47}")) {
            throw new IllegalArgumentException("非法源码目录名: " + slug);
        }
        String df = sanitizeRelativePath(dockerfilePath, "Dockerfile");
        if (df.isEmpty()) throw new IllegalArgumentException("非法 Dockerfile 路径: " + dockerfilePath);
        String ctx = sanitizeRelativePath(contextDir, ".");
        if (ctx.isEmpty()) throw new IllegalArgumentException("非法构建上下文路径: " + contextDir);
        if (".".equals(ctx)) {
            return SRC_ROOT + "/" + safeSlug + "/" + df;
        }
        if (df.startsWith(ctx + "/")) {
            return SRC_ROOT + "/" + safeSlug + "/" + df;
        }
        return SRC_ROOT + "/" + safeSlug + "/" + ctx + "/" + df;
    }

    /** Parses multiline KEY=VALUE build arguments safely. */
    static List<String> sanitizeBuildArgs(String multilineText) {
        List<String> out = new ArrayList<>();
        if (multilineText == null || multilineText.trim().isEmpty()) return out;
        String clean = multilineText.replace("\r\n", "\n").replace('\r', '\n');
        for (String rawLine : clean.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.indexOf('\0') >= 0) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1);
            if (!SAFE_ARG_KEY.matcher(key).matches()) continue;
            out.add(key + "=" + val);
        }
        return out;
    }

    /** Static heuristic audit for ARM64 compatibility & OOM risks inside a Dockerfile. */
    static DockerfileAudit auditDockerfile(String content) {
        List<String> warnings = new ArrayList<>();
        if (content == null || content.trim().isEmpty()) {
            warnings.add("Dockerfile 内容为空，无法执行构建");
            return new DockerfileAudit(true, warnings);
        }
        String lower = content.toLowerCase(Locale.ROOT);
        boolean hasFrom = false;
        for (String rawLine : content.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String t = rawLine.trim();
            if (t.toUpperCase(Locale.ROOT).startsWith("FROM ")) {
                hasFrom = true;
                if (t.toLowerCase(Locale.ROOT).contains("--platform=linux/amd64")) {
                    warnings.add("检测到硬编码 --platform=linux/amd64，建议改为 $TARGETPLATFORM 或移除该参数");
                }
            }
        }
        if (!hasFrom) {
            warnings.add("未检测到 FROM 基础镜像指令，可能不是有效的 Dockerfile");
        }
        if (lower.contains("linux-amd64") || lower.contains("linux_amd64")
                || lower.contains("amd64.tar") || lower.contains("amd64.zip")
                || lower.contains("amd64.deb") || lower.contains("goarch=amd64")
                || lower.contains("x86_64-unknown-linux") || lower.contains("x86_64.tar")
                || lower.contains("linux-x64")) {
            warnings.add("检测到疑似硬编码 amd64 / x86_64 下载或架构参数，请确认是否有 arm64 / aarch64 对应包");
        }
        if (lower.contains("cargo build") || lower.contains("rustc") || lower.contains("rust:")) {
            warnings.add("检测到 Rust / Cargo 编译步骤：内存开销较高，平板 UML 建议 1024 MiB 或改用局域网 Linux 节点构建");
        }
        if (lower.contains("cmake") || lower.contains("g++") || lower.contains("clang++") || lower.contains("llvm")) {
            warnings.add("检测到 C/C++ 编译步骤：大型项目在平板 UML 上易 OOM，建议优先使用局域网 Linux 节点");
        }
        return new DockerfileAudit(!warnings.isEmpty(), warnings);
    }

    // =========================================================================
    // PERSISTENCE STORES (TSV, ATOMIC WRITE)
    // =========================================================================

    static final class NodeStore {
        private final File file;

        NodeStore(File homeDir) {
            this.file = new File(homeDir, "build_nodes.tsv");
        }

        synchronized List<BuildNode> listNodes() {
            List<BuildNode> out = new ArrayList<>();
            out.add(BuildNode.localUml());
            if (!file.isFile()) return out;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.trim().isEmpty() || line.startsWith("#")) continue;
                    String[] p = line.split("\t", -1);
                    if (p.length < 5) continue;
                    String id = unesc(p[0]);
                    if (LOCAL_NODE_ID.equals(id) || !SAFE_NODE_ID.matcher(id).matches()) continue;
                    int port = 22;
                    try { port = Integer.parseInt(p[3].trim()); } catch (NumberFormatException ignored) { }
                    String keyPath = p.length > 5 ? unesc(p[5]) : "";
                    String arch = p.length > 6 ? unesc(p[6]) : "unknown";
                    boolean buildx = p.length > 7 && "1".equals(p[7].trim());
                    String workDir = p.length > 8 ? unesc(p[8]) : "~/u39-builds";
                    String notes = p.length > 9 ? unesc(p[9]) : "";
                    out.add(new BuildNode(id, unesc(p[1]), NodeType.REMOTE_SSH_LINUX, unesc(p[2]),
                            port, unesc(p[4]), keyPath, arch, buildx, workDir, notes));
                }
            } catch (IOException ignored) { }
            return out;
        }

        synchronized BuildNode findById(String id) {
            if (id == null || id.trim().isEmpty()) return BuildNode.localUml();
            for (BuildNode n : listNodes()) {
                if (n.id.equals(id.trim())) return n;
            }
            return BuildNode.localUml();
        }

        synchronized BuildNode saveRemoteNode(String existingId, String name, String host, int sshPort,
                                              String sshUser, String sshKeyPath, String archHint,
                                              boolean supportsBuildx, String remoteWorkDir, String notes) throws IOException {
            String safeName = sanitizeField(name);
            if (safeName.isEmpty()) throw new IOException("节点名称不能为空");
            String safeHost = host == null ? "" : host.trim();
            if (safeHost.isEmpty() || safeHost.startsWith("-") || !SAFE_HOST.matcher(safeHost).matches()) {
                throw new IOException("主机地址/IP 格式无效");
            }
            int safePort = (sshPort >= 1 && sshPort <= 65535) ? sshPort : 22;
            String safeUser = sshUser == null ? "" : sshUser.trim();
            if (safeUser.isEmpty() || !SAFE_SSH_USER.matcher(safeUser).matches()) {
                throw new IOException("SSH 用户名格式无效");
            }
            String safeKey = sshKeyPath == null ? "" : sshKeyPath.trim();
            if (!safeKey.isEmpty() && !SAFE_PATH_SIMPLE.matcher(safeKey).matches()) {
                throw new IOException("SSH 私钥路径包含非法字符");
            }
            String safeWork = (remoteWorkDir == null || remoteWorkDir.trim().isEmpty()) ? "~/u39-builds" : remoteWorkDir.trim();
            if (!SAFE_PATH_SIMPLE.matcher(safeWork).matches() || safeWork.contains("..")) {
                throw new IOException("远端工作目录路径无效");
            }
            String safeArch = sanitizeField(archHint);
            if (safeArch.isEmpty()) safeArch = "unknown";
            String safeNotes = sanitizeField(notes);

            String id = (existingId != null && !existingId.trim().isEmpty()
                    && !LOCAL_NODE_ID.equals(existingId.trim())
                    && SAFE_NODE_ID.matcher(existingId.trim()).matches())
                    ? existingId.trim()
                    : generateNodeId();

            BuildNode node = new BuildNode(id, safeName, NodeType.REMOTE_SSH_LINUX, safeHost, safePort,
                    safeUser, safeKey, safeArch, supportsBuildx, safeWork, safeNotes);

            List<BuildNode> remotes = new ArrayList<>();
            boolean replaced = false;
            for (BuildNode cur : listNodes()) {
                if (cur.isLocal()) continue;
                if (cur.id.equals(id)) {
                    remotes.add(node);
                    replaced = true;
                } else {
                    remotes.add(cur);
                }
            }
            if (!replaced) remotes.add(node);
            persist(remotes);
            return node;
        }

        synchronized boolean deleteRemoteNode(String id) throws IOException {
            if (id == null || LOCAL_NODE_ID.equals(id.trim())) return false;
            List<BuildNode> remotes = new ArrayList<>();
            boolean removed = false;
            for (BuildNode cur : listNodes()) {
                if (cur.isLocal()) continue;
                if (cur.id.equals(id.trim())) {
                    removed = true;
                } else {
                    remotes.add(cur);
                }
            }
            if (removed) persist(remotes);
            return removed;
        }

        /** Reverts any remote nodes bound to a deleted keypair back to PASSWORD auth mode (""). */
        synchronized int unbindKeyPath(String keyPath) throws IOException {
            if (keyPath == null || keyPath.trim().isEmpty()) return 0;
            String want = keyPath.trim();
            List<BuildNode> remotes = new ArrayList<>();
            int changed = 0;
            for (BuildNode cur : listNodes()) {
                if (cur.isLocal()) continue;
                if (want.equals(cur.sshKeyPath.trim())) {
                    remotes.add(new BuildNode(cur.id, cur.name, cur.type, cur.host, cur.sshPort,
                            cur.sshUser, "", cur.archHint, cur.supportsBuildx, cur.remoteWorkDir, cur.notes));
                    changed++;
                } else {
                    remotes.add(cur);
                }
            }
            if (changed > 0) persist(remotes);
            return changed;
        }

        private void persist(List<BuildNode> remotes) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append("# id\tname\thost\tsshPort\tsshUser\tsshKeyPath\tarchHint\tsupportsBuildx\tremoteWorkDir\tnotes\n");
            for (BuildNode n : remotes) {
                sb.append(esc(n.id)).append('\t')
                        .append(esc(n.name)).append('\t')
                        .append(esc(n.host)).append('\t')
                        .append(n.sshPort).append('\t')
                        .append(esc(n.sshUser)).append('\t')
                        .append(esc(n.sshKeyPath)).append('\t')
                        .append(esc(n.archHint)).append('\t')
                        .append(n.supportsBuildx ? "1" : "0").append('\t')
                        .append(esc(n.remoteWorkDir)).append('\t')
                        .append(esc(n.notes)).append('\n');
            }
            atomicWrite(file, sb.toString());
        }

        private static String generateNodeId() {
            byte[] b = new byte[4];
            new java.security.SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder("node_");
            for (byte x : b) {
                int v = x & 255;
                sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16));
            }
            return sb.toString();
        }
    }

    static final class HistoryStore {
        private static final int MAX_RECORDS = 30;
        private final File file;

        HistoryStore(File homeDir) {
            this.file = new File(homeDir, "build_history.tsv");
        }

        synchronized List<BuildRecord> listRecent() {
            List<BuildRecord> out = new ArrayList<>();
            if (!file.isFile()) return out;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.trim().isEmpty() || line.startsWith("#")) continue;
                    String[] p = line.split("\t", -1);
                    if (p.length < 7) continue;
                    long ts = 0L;
                    try { ts = Long.parseLong(p[0].trim()); } catch (NumberFormatException ignored) { }
                    boolean ok = "1".equals(p[5].trim());
                    out.add(new BuildRecord(ts, unesc(p[1]), unesc(p[2]), unesc(p[3]), unesc(p[4]), ok, unesc(p[6])));
                }
            } catch (IOException ignored) { }
            return out;
        }

        synchronized void record(BuildRecord rec) throws IOException {
            if (rec == null) return;
            List<BuildRecord> all = new ArrayList<>();
            all.add(rec);
            for (BuildRecord old : listRecent()) {
                if (all.size() >= MAX_RECORDS) break;
                all.add(old);
            }
            StringBuilder sb = new StringBuilder();
            sb.append("# ts\tnodeId\tnodeName\trepoUrl\ttargetRef\tsuccess\tsummary\n");
            for (BuildRecord r : all) {
                sb.append(r.timestampMs).append('\t')
                        .append(esc(r.nodeId)).append('\t')
                        .append(esc(r.nodeName)).append('\t')
                        .append(esc(r.repoUrl)).append('\t')
                        .append(esc(r.targetRef)).append('\t')
                        .append(r.success ? "1" : "0").append('\t')
                        .append(esc(r.summary)).append('\n');
            }
            atomicWrite(file, sb.toString());
        }
    }

    // =========================================================================
    // COMPOSE TEMPLATE & SCRIPT BUILDERS
    // =========================================================================

    /** Built-in ARM64 Compose YAML for the non-privileged build workspace container (no docker.sock). */
    static String buildBuilderComposeYaml() {
        return "services:\n"
                + "  builder:\n"
                + "    image: alpine:3.21\n"
                + "    container_name: u39-arm64-builder\n"
                + "    restart: unless-stopped\n"
                + "    mem_limit: 512m\n"
                + "    cpus: 2.0\n"
                + "    working_dir: /workspace\n"
                + "    environment:\n"
                + "      - TZ=${TZ:-Asia/Shanghai}\n"
                + "      - BUILDER_EXTRA_PKGS=${BUILDER_EXTRA_PKGS:-git curl bash jq ca-certificates openssh-client}\n"
                + "    volumes:\n"
                + "      - /persist/builder:/workspace\n"
                + "      - /persist/.ssh:/root/.ssh\n"
                + "    command:\n"
                + "      - sh\n"
                + "      - -c\n"
                + "      - \"mkdir -p /workspace/src /workspace/cache /workspace/logs && apk add --no-cache $BUILDER_EXTRA_PKGS && exec tail -f /dev/null\"\n";
    }

    /** Creates /persist/builder/{src,cache,logs} and writes reusable CLI script /persist/builder/u39-build.sh. */
    static String buildInitBuilderEnvCommand() {
        String script = "#!/bin/sh\n"
                + "set -eu\n"
                + "REPO_URL=\"${1:?用法: u39-build.sh <repo_url> <target_repo> [tag] [branch] [context] [dockerfile]}\"\n"
                + "TARGET_REPO=\"${2:?缺少目标镜像名}\"\n"
                + "TAG=\"${3:-arm64}\"\n"
                + "BRANCH=\"${4:-}\"\n"
                + "CTX=\"${5:-.}\"\n"
                + "DF=\"${6:-Dockerfile}\"\n"
                + "REG=\"${U39_REGISTRY:-127.0.0.1:5000}\"\n"
                + "SLUG=$(printf '%s' \"$TARGET_REPO\" | tr '/A-Z' '-a-z' | tr -cd 'a-z0-9_-')\n"
                + "DEST=\"/persist/builder/src/$SLUG\"\n"
                + "mkdir -p /persist/builder/src /persist/builder/cache /persist/builder/logs\n"
                + "rm -rf \"$DEST\"\n"
                + "if command -v git >/dev/null 2>&1; then\n"
                + "  if [ -n \"$BRANCH\" ]; then git clone --depth 1 -b \"$BRANCH\" \"$REPO_URL\" \"$DEST\"; else git clone --depth 1 \"$REPO_URL\" \"$DEST\"; fi\n"
                + "elif docker ps --format '{{.Names}}' | grep -qx 'u39-arm64-builder'; then\n"
                + "  if [ -n \"$BRANCH\" ]; then docker exec u39-arm64-builder git clone --depth 1 -b \"$BRANCH\" \"$REPO_URL\" \"/workspace/src/$SLUG\"; else docker exec u39-arm64-builder git clone --depth 1 \"$REPO_URL\" \"/workspace/src/$SLUG\"; fi\n"
                + "else\n"
                + "  if [ -n \"$BRANCH\" ]; then docker run --rm -v /persist/builder:/workspace alpine/git clone --depth 1 -b \"$BRANCH\" \"$REPO_URL\" \"/workspace/src/$SLUG\"; else docker run --rm -v /persist/builder:/workspace alpine/git clone --depth 1 \"$REPO_URL\" \"/workspace/src/$SLUG\"; fi\n"
                + "fi\n"
                + "REF=\"$REG/$TARGET_REPO:$TAG\"\n"
                + "if ! docker build --platform linux/arm64 --build-arg GOMAXPROCS=2 --build-arg NODE_OPTIONS=--max-old-space-size=512 -f \"$DEST/$DF\" -t \"$REF\" \"$DEST/$CTX\"; then\n"
                + "  DOCKER_BUILDKIT=0 docker build --build-arg GOMAXPROCS=2 --build-arg NODE_OPTIONS=--max-old-space-size=512 -f \"$DEST/$DF\" -t \"$REF\" \"$DEST/$CTX\"\n"
                + "fi\n"
                + "docker push \"$REF\"\n"
                + "echo \"U39_BUILD_DONE=$REF\"\n";
        String b64 = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8));
        return "set -e; mkdir -p " + SRC_ROOT + " " + CACHE_ROOT + " " + LOGS_ROOT
                + "; printf '%s' '" + b64 + "' | base64 -d > " + SCRIPT_PATH
                + "; chmod 755 " + SCRIPT_PATH + "; ls -la " + BUILDER_ROOT;
    }

    static String buildLocalNodeProbeCommand() {
        return "echo '=== 节点架构与资源 ==='; uname -m; "
                + "free -m 2>/dev/null || cat /proc/meminfo | head -n 4; "
                + "df -h /persist 2>/dev/null || df -h /; "
                + "echo '=== 构建工具 ==='; "
                + "docker --version 2>/dev/null || echo 'docker: MISSING'; "
                + "docker buildx version 2>/dev/null || echo 'buildx: MISSING'; "
                + "podman --version 2>/dev/null || echo 'podman: MISSING'; "
                + "git --version 2>/dev/null || echo 'git: MISSING'; "
                + "echo '=== Builder 容器 ==='; "
                + "docker ps -a --filter name=^/" + BUILDER_CONTAINER + "$ --format '{{.Names}}: {{.Status}}' 2>/dev/null || true; "
                + "echo '=== 本地私有仓库 (127.0.0.1:5000) ==='; "
                + "(curl -fsS --max-time 3 http://127.0.0.1:5000/v2/ >/dev/null 2>&1 || wget -qO- -T 3 http://127.0.0.1:5000/v2/ >/dev/null 2>&1) "
                + "&& echo 'REGISTRY: OK' || echo 'REGISTRY: UNREACHABLE'";
    }

    static String buildLocalCloneCommand(BuildSpec spec) {
        String url = normalizeGitRepoUrl(spec.repoUrl);
        if (url.isEmpty()) throw new IllegalArgumentException("无效的 Git 仓库地址: " + spec.repoUrl);
        String slug = deriveSourceSlug(spec.targetRepo != null && !spec.targetRepo.trim().isEmpty() ? spec.targetRepo : url);
        String dest = SRC_ROOT + "/" + slug;
        String containerDest = "/workspace/src/" + slug;
        String branch = sanitizeBranch(spec.branch);
        String branchArgs = branch.isEmpty() ? "" : (" -b " + FileGuard.shQuote(branch));
        String qUrl = FileGuard.shQuote(url);
        String qDest = FileGuard.shQuote(dest);
        String qContainerDest = FileGuard.shQuote(containerDest);
        return "set -e; mkdir -p " + SRC_ROOT + "; rm -rf " + qDest + "; "
                + "if command -v git >/dev/null 2>&1; then "
                + "git clone --depth 1" + branchArgs + " " + qUrl + " " + qDest + "; "
                + "elif docker ps --format '{{.Names}}' 2>/dev/null | grep -qx " + FileGuard.shQuote(BUILDER_CONTAINER) + "; then "
                + "docker exec " + BUILDER_CONTAINER + " git clone --depth 1" + branchArgs + " " + qUrl + " " + qContainerDest + "; "
                + "else "
                + "docker run --rm -v " + BUILDER_ROOT + ":/workspace alpine/git clone --depth 1" + branchArgs + " " + qUrl + " " + qContainerDest + "; "
                + "fi; "
                + "ls -la " + qDest;
    }

    /**
     * Builds the local UML clone (if missing) + ARM64 build (with BuildKit->legacy fallback) + push command.
     * Preserves any existing source directory so user Dockerfile edits made in Stage 1 are respected.
     */
    static String buildLocalBuildAndPushCommand(BuildSpec spec) {
        String url = normalizeGitRepoUrl(spec.repoUrl);
        if (url.isEmpty()) throw new IllegalArgumentException("无效的 Git 仓库地址: " + spec.repoUrl);
        String repoName = LocalRegistryClient.sanitizeRepoName(
                spec.targetRepo.isEmpty() ? deriveDefaultRepoName(url) : spec.targetRepo);
        if (repoName.isEmpty()) throw new IllegalArgumentException("无效的目标镜像名: " + spec.targetRepo);
        String tag = LocalRegistryClient.sanitizeTag(spec.targetTag);
        if (tag.isEmpty()) throw new IllegalArgumentException("无效的目标标签: " + spec.targetTag);
        String endpoint = LocalRegistryClient.sanitizeRegistryEndpoint(spec.registryEndpoint);
        if (endpoint.isEmpty()) endpoint = LocalRegistryClient.LOCAL_ENDPOINT;
        String targetRef = LocalRegistryClient.buildImageRef(endpoint, repoName, tag);

        String slug = deriveSourceSlug(repoName);
        String srcDir = SRC_ROOT + "/" + slug;
        String ctxRel = sanitizeRelativePath(spec.contextDir, ".");
        if (ctxRel.isEmpty()) throw new IllegalArgumentException("非法构建上下文路径: " + spec.contextDir);
        String dfRel = sanitizeRelativePath(spec.dockerfilePath, "Dockerfile");
        if (dfRel.isEmpty()) throw new IllegalArgumentException("非法 Dockerfile 路径: " + spec.dockerfilePath);
        String ctxFull = ".".equals(ctxRel) ? srcDir : (srcDir + "/" + ctxRel);
        String dfFull = resolveGuestDockerfilePath(slug, ctxRel, dfRel);

        StringBuilder argFlags = new StringBuilder();
        if (spec.limitConcurrency) {
            argFlags.append(" --build-arg ").append(FileGuard.shQuote("GOMAXPROCS=2"));
            argFlags.append(" --build-arg ").append(FileGuard.shQuote("NODE_OPTIONS=--max-old-space-size=512"));
        }
        for (String a : spec.buildArgs) {
            argFlags.append(" --build-arg ").append(FileGuard.shQuote(a));
        }

        String qTarget = FileGuard.shQuote(targetRef);
        String qDf = FileGuard.shQuote(dfFull);
        String qCtx = FileGuard.shQuote(ctxFull);
        String qSrc = FileGuard.shQuote(srcDir);

        String cloneIfMissing = "if [ ! -d " + qSrc + " ]; then " + buildLocalCloneCommand(spec) + "; fi";
        String dockerBuild = "if ! docker build --platform linux/arm64" + argFlags + " -f " + qDf + " -t " + qTarget + " " + qCtx + "; then "
                + "echo '[U39] BuildKit 不可用或失败，自动回退 DOCKER_BUILDKIT=0'; "
                + "DOCKER_BUILDKIT=0 docker build" + argFlags + " -f " + qDf + " -t " + qTarget + " " + qCtx + "; fi; "
                + "echo '[U39] 镜像架构:' $(docker image inspect --format '{{.Architecture}}' " + qTarget + " 2>/dev/null || echo unknown); "
                + "echo '[U39] 推送至私有仓库:' " + qTarget + "; "
                + "docker push " + qTarget;
        String podmanBuild = "podman build --platform linux/arm64" + argFlags + " -f " + qDf + " -t " + qTarget + " " + qCtx + "; "
                + "echo '[U39] 推送至私有仓库 (Podman):' " + qTarget + "; "
                + "podman push --tls-verify=false " + qTarget;

        String buildPhase;
        if (spec.engine == BuildEngine.PODMAN) {
            buildPhase = podmanBuild;
        } else if (spec.engine == BuildEngine.DOCKER) {
            buildPhase = dockerBuild;
        } else {
            buildPhase = "if command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then "
                    + dockerBuild + "; else " + podmanBuild + "; fi";
        }

        StringBuilder cleanup = new StringBuilder();
        if (spec.cleanupSourceAfter) {
            cleanup.append("; echo '[U39] 清理临时源码'; rm -rf ").append(qSrc);
        }
        if (spec.pruneBuilderCacheAfter) {
            cleanup.append("; echo '[U39] 清理构建缓存'; docker builder prune -f 2>/dev/null || true");
        }
        return "set -e; " + cloneIfMissing + "; [ -f " + qDf + " ] || { echo '未找到 Dockerfile: " + dfFull + "'; exit 1; }; "
                + buildPhase + cleanup.toString()
                + "; echo " + FileGuard.shQuote("U39_BUILD_DONE=" + targetRef);
    }

    static String buildRemoteNodeProbeCommand(BuildNode node, String tabletLanIp, int registryHostPort) {
        if (node == null || node.isLocal()) return buildLocalNodeProbeCommand();
        String ip = (tabletLanIp == null || tabletLanIp.trim().isEmpty()) ? "127.0.0.1" : tabletLanIp.trim();
        int port = (registryHostPort >= 1 && registryHostPort <= 65535) ? registryHostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        String remoteCheck = "echo '=== 远端节点 ==='; uname -m; nproc 2>/dev/null || true; free -m 2>/dev/null || true; "
                + "git --version 2>/dev/null || echo 'git: MISSING'; "
                + "docker --version 2>/dev/null || echo 'docker: MISSING'; "
                + "docker buildx version 2>/dev/null || echo 'buildx: MISSING'; "
                + "curl -fsS --max-time 4 http://" + ip + ":" + port + "/v2/ >/dev/null 2>&1 && echo 'TABLET_REGISTRY: OK' || echo 'TABLET_REGISTRY: UNREACHABLE'";
        return ClusterContext.buildMultiplexedSshSnippet()
                + SshKeyVault.buildKeyArgSnippet(node, false)
                + "u39_ssh -o StrictHostKeyChecking=accept-new -p " + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " " + FileGuard.shQuote(remoteCheck);
    }

    /** Generates a self-contained POSIX sh script to build ARM64 on a remote LAN Linux host & push back to the tablet. */
    static String buildRemoteBuildScript(BuildNode node, BuildSpec spec, String tabletLanIp, int registryHostPort) {
        String url = normalizeGitRepoUrl(spec.repoUrl);
        if (url.isEmpty()) throw new IllegalArgumentException("无效的 Git 仓库地址: " + spec.repoUrl);
        String ip = (tabletLanIp == null || tabletLanIp.trim().isEmpty()) ? "<平板局域网IP>" : tabletLanIp.trim();
        int port = (registryHostPort >= 1 && registryHostPort <= 65535) ? registryHostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        String ep = ip + ":" + port;
        String repoName = LocalRegistryClient.sanitizeRepoName(
                spec.targetRepo.isEmpty() ? deriveDefaultRepoName(url) : spec.targetRepo);
        if (repoName.isEmpty()) throw new IllegalArgumentException("无效的目标镜像名: " + spec.targetRepo);
        String tag = LocalRegistryClient.sanitizeTag(spec.targetTag);
        if (tag.isEmpty()) throw new IllegalArgumentException("无效的目标标签: " + spec.targetTag);
        String targetRef = ep + "/" + repoName + ":" + tag;

        String slug = deriveSourceSlug(repoName);
        String workDir = (node != null && !node.remoteWorkDir.isEmpty()) ? node.remoteWorkDir : "~/u39-builds";
        String branch = sanitizeBranch(spec.branch);
        String branchArgs = branch.isEmpty() ? "" : (" -b " + FileGuard.shQuote(branch));
        String ctxRel = sanitizeRelativePath(spec.contextDir, ".");
        String dfRel = sanitizeRelativePath(spec.dockerfilePath, "Dockerfile");
        if (ctxRel.isEmpty() || dfRel.isEmpty()) throw new IllegalArgumentException("上下文或 Dockerfile 路径非法");

        StringBuilder argFlags = new StringBuilder();
        for (String a : spec.buildArgs) {
            argFlags.append(" --build-arg ").append(FileGuard.shQuote(a));
        }
        String ctxExpr = ".".equals(ctxRel) ? "\"$DEST\"" : ("\"$DEST/" + ctxRel + "\"");
        String dfExpr = dfRel.startsWith(ctxRel + "/") ? ("\"$DEST/" + dfRel + "\"")
                : (".".equals(ctxRel) ? ("\"$DEST/" + dfRel + "\"") : ("\"$DEST/" + ctxRel + "/" + dfRel + "\""));

        StringBuilder sb = new StringBuilder();
        sb.append("#!/bin/sh\nset -eu\n");
        sb.append("WORK=").append(workDir).append("\n");
        sb.append("DEST=\"$WORK/").append(slug).append("\"\n");
        sb.append("TARGET=").append(FileGuard.shQuote(targetRef)).append("\n");
        sb.append("mkdir -p \"$WORK\"\nrm -rf \"$DEST\"\n");
        sb.append("git clone --depth 1").append(branchArgs).append(" ").append(FileGuard.shQuote(url)).append(" \"$DEST\"\n");
        sb.append("ARCH=$(uname -m)\n");
        sb.append("if [ \"$ARCH\" = \"aarch64\" ] || [ \"$ARCH\" = \"arm64\" ]; then\n");
        sb.append("  echo \"[U39-REMOTE] 原生 ARM64 构建: $TARGET\"\n");
        sb.append("  docker build -f ").append(dfExpr).append(" -t \"$TARGET\"").append(argFlags).append(" ").append(ctxExpr).append("\n");
        sb.append("  docker push \"$TARGET\"\n");
        sb.append("else\n");
        sb.append("  echo \"[U39-REMOTE] 跨架构 buildx 构建 linux/arm64 并推送: $TARGET\"\n");
        sb.append("  if ! docker buildx build --platform linux/arm64 -f ").append(dfExpr).append(" -t \"$TARGET\"").append(argFlags).append(" --push ").append(ctxExpr).append("; then\n");
        sb.append("    echo '[提示] 若提示 exec format error，请先运行: docker run --privileged --rm tonistiigi/binfmt --install arm64'\n");
        sb.append("    echo '[提示] 若提示 HTTPS/http 错误，请在 /etc/docker/daemon.json 添加 insecure-registries: [\"").append(ep).append("\"]'\n");
        sb.append("    exit 1\n");
        sb.append("  fi\n");
        sb.append("fi\n");
        if (spec.cleanupSourceAfter) {
            sb.append("rm -rf \"$DEST\"\n");
        }
        sb.append("echo \"U39_BUILD_DONE=$TARGET\"\n");
        return sb.toString();
    }

    /** Wraps the remote build script in base64 and pipes it over SSH so quoting is always exact. */
    static String buildRemoteSshLaunchCommand(BuildNode node, BuildSpec spec, String tabletLanIp, int registryHostPort) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String script = buildRemoteBuildScript(node, spec, tabletLanIp, registryHostPort);
        String b64 = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8));
        return ClusterContext.buildMultiplexedSshSnippet()
                + SshKeyVault.buildKeyArgSnippet(node, true)
                + "printf '%s' '" + b64 + "' | base64 -d | u39_ssh_tty -o ServerAliveInterval=30 -o StrictHostKeyChecking=accept-new -p "
                + node.sshPort + " $KEYOPT "
                + FileGuard.shQuote(node.sshUser + "@" + node.host) + " 'sh -s'";
    }

    private static String buildSshPrefix(BuildNode node, boolean allocateTty) {
        StringBuilder sb = new StringBuilder("ssh");
        if (allocateTty) sb.append(" -tt");
        sb.append(" -o StrictHostKeyChecking=accept-new -p ").append(node.sshPort);
        if (node.sshKeyPath != null && !node.sshKeyPath.trim().isEmpty()) {
            sb.append(" -i ").append(FileGuard.shQuote(node.sshKeyPath.trim()));
        }
        sb.append(" ").append(FileGuard.shQuote(node.sshUser + "@" + node.host));
        return sb.toString();
    }

    // =========================================================================
    // INTERNAL HELPERS
    // =========================================================================

    private static String sanitizeField(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }

    private static String unesc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 't') sb.append('\t');
                else if (n == 'n') sb.append('\n');
                else sb.append(n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static void atomicWrite(File dest, String content) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建目录: " + parent);
        }
        File tmp = File.createTempFile("u39bld", ".tmp", parent);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            try {
                Files.move(tmp.toPath(), dest.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException fallback) {
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            tmp.delete();
        }
    }
}
