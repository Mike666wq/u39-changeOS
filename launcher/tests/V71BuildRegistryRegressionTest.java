package local.u39.containers;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java regression tests for v7.1.0:
 * - LocalRegistryClient (validation, JSON catalog/tags parsing, probe parsing, delete/GC, LAN guide, port mapping)
 * - Arm64BuildWorkflow (git URL/path normalization, FileGuard compatibility, Dockerfile audit, node/history stores,
 *   local UML build & fallback, remote LAN Linux buildx script & SSH base64 launch)
 * - TemplateCatalog (local-registry & arm64-builder built-in templates)
 */
public final class V71BuildRegistryRegressionTest {
    private static int pass = 0;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        System.out.println("PASS: " + name);
        pass++;
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRec(c);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File tmpDir = Files.createTempDirectory("u39_v71_test_").toFile();
        try {
            testLocalRegistryValidationAndJson();
            testLocalRegistryCommandsAndTemplates();
            testLocalRegistryPortMapping(tmpDir);
            testArm64WorkflowValidationAndAudit();
            testArm64WorkflowStores(tmpDir);
            testArm64WorkflowCommands();
            testTemplatesRegistered();
            System.out.println("ALL V71 BUILD & REGISTRY REGRESSION TESTS PASSED (" + pass + " checks)");
        } finally {
            deleteRec(tmpDir);
        }
    }

    private static void testLocalRegistryValidationAndJson() {
        check("sanitizeRepoName normalizes uppercase & slashes",
                "myorg/my-app_1".equals(LocalRegistryClient.sanitizeRepoName("/MyOrg/My-App_1/")));
        check("sanitizeRepoName rejects traversal & spaces",
                LocalRegistryClient.sanitizeRepoName("a/../b").isEmpty()
                        && LocalRegistryClient.sanitizeRepoName("a b/c").isEmpty()
                        && LocalRegistryClient.sanitizeRepoName("").isEmpty());
        check("sanitizeTag defaults blank to latest & rejects bad chars",
                "latest".equals(LocalRegistryClient.sanitizeTag(""))
                        && "v1.2.3-arm64".equals(LocalRegistryClient.sanitizeTag("v1.2.3-arm64"))
                        && LocalRegistryClient.sanitizeTag("bad tag;rm").isEmpty()
                        && LocalRegistryClient.sanitizeTagOrEmpty("").isEmpty());
        check("sanitizeRegistryEndpoint accepts loopback & LAN IP",
                "127.0.0.1:5000".equals(LocalRegistryClient.sanitizeRegistryEndpoint("127.0.0.1:5000"))
                        && "192.168.1.20:39505".equals(LocalRegistryClient.sanitizeRegistryEndpoint("192.168.1.20:39505"))
                        && LocalRegistryClient.sanitizeRegistryEndpoint("bad:99999").isEmpty()
                        && LocalRegistryClient.sanitizeRegistryEndpoint("http://127.0.0.1:5000").isEmpty());
        check("buildImageRef formats properly",
                "127.0.0.1:5000/usememos/memos:arm64".equals(
                        LocalRegistryClient.buildImageRef("127.0.0.1:5000", "UseMemos/Memos", "arm64")));

        List<String> cat = LocalRegistryClient.parseCatalogJson("{\"repositories\":[\"owner/app\",\"demo\"]}");
        check("parseCatalogJson extracts 2 repos", cat.size() == 2 && "owner/app".equals(cat.get(0)) && "demo".equals(cat.get(1)));
        check("parseTagsJson handles null tags", LocalRegistryClient.parseTagsJson("{\"name\":\"demo\",\"tags\":null}").isEmpty());
        List<String> tags = LocalRegistryClient.parseTagsJson("{\"name\":\"demo\",\"tags\":[\"arm64\",\"v1.0\"]}");
        check("parseTagsJson extracts tags", tags.size() == 2 && "arm64".equals(tags.get(0)));

        String probeOut = "REG_OK\n"
                + "CATALOG_JSON:{\"repositories\":[\"usememos/memos\",\"empty/repo\"]}\n"
                + "TAGS_JSON:usememos/memos:{\"name\":\"usememos/memos\",\"tags\":[\"arm64\",\"latest\"]}\n"
                + "TAGS_JSON:empty/repo:{\"name\":\"empty/repo\",\"tags\":null}\n";
        LocalRegistryClient.CatalogResult res = LocalRegistryClient.parseProbeOutput(probeOut, "127.0.0.1:5000");
        check("parseProbeOutput parses reachable catalog with 2 repos",
                res.reachable && res.repos.size() == 2
                        && res.repos.get(0).tags.size() == 2
                        && res.repos.get(1).tags.isEmpty());

        LocalRegistryClient.CatalogResult empty = LocalRegistryClient.parseProbeOutput(
                "REG_OK\nCATALOG_JSON:{\"repositories\":[]}\n", "127.0.0.1:5000");
        check("parseProbeOutput handles reachable empty registry", empty.reachable && empty.repos.isEmpty());

        LocalRegistryClient.CatalogResult down = LocalRegistryClient.parseProbeOutput("REG_DOWN\n", "127.0.0.1:5000");
        check("parseProbeOutput handles unreachable registry", !down.reachable && !down.error.isEmpty());
    }

    private static void testLocalRegistryCommandsAndTemplates() {
        String probeCmd = LocalRegistryClient.buildCatalogProbeCommand(5000);
        check("probe command supports curl or wget without jq",
                probeCmd.contains("/v2/_catalog") && probeCmd.contains("curl") && probeCmd.contains("wget") && !probeCmd.contains("jq "));
        String delCmd = LocalRegistryClient.buildDeleteTagCommand(5000, "demo/app", "arm64");
        check("delete command fetches digest & sends DELETE",
                delCmd.contains("docker-content-digest") && delCmd.contains("-X DELETE") && delCmd.contains("/v2/demo/app/manifests/arm64"));
        String gcCmd = LocalRegistryClient.buildGarbageCollectCommand("u39-registry");
        check("GC command targets registry garbage-collect",
                gcCmd.contains("garbage-collect") && gcCmd.contains("--delete-untagged"));
        String snippet = LocalRegistryClient.buildLanDaemonJsonSnippet("192.168.31.31", 39505);
        check("LAN snippet includes insecure-registries & buildx arm64 push",
                snippet.contains("\"insecure-registries\": [\"192.168.31.31:39505\"]")
                        && snippet.contains("docker buildx build --platform linux/arm64")
                        && snippet.contains("192.168.31.31:39505/demo/app:arm64"));
        String yaml = LocalRegistryClient.buildRegistryComposeYaml();
        check("registry compose yaml uses registry:2 & /persist/registry & delete enabled",
                yaml.contains("image: registry:2")
                        && yaml.contains("/persist/registry:/var/lib/registry")
                        && yaml.contains("REGISTRY_STORAGE_DELETE_ENABLED"));
    }

    private static void testLocalRegistryPortMapping(File tmpDir) throws IOException {
        File portDir = new File(tmpDir, "ports");
        portDir.mkdirs();
        PortForwardStore store = new PortForwardStore(portDir);
        check("initially no registry mapping", LocalRegistryClient.findRegistryMapping(store) == null);

        PortForwardStore.Mapping m1 = LocalRegistryClient.ensureRegistryPortMapping(store, false);
        check("creates loopback registry mapping 39505->5000",
                m1.hostPort == 39505 && m1.guestPort == 5000 && !m1.lanExposed && "/v2/".equals(m1.httpPath));

        PortForwardStore.Mapping m2 = LocalRegistryClient.ensureRegistryPortMapping(store, true);
        check("toggles existing mapping to LAN exposed without duplicating",
                m2.hostPort == 39505 && m2.lanExposed && store.list().size() == 2);

        PortForwardStore.Mapping m3 = LocalRegistryClient.ensureRegistryPortMapping(store, false);
        check("toggles back to loopback idempotently", !m3.lanExposed && store.list().size() == 2);
    }

    private static void testArm64WorkflowValidationAndAudit() {
        check("normalizeGitRepoUrl handles owner/repo",
                "https://github.com/usememos/memos.git".equals(Arm64BuildWorkflow.normalizeGitRepoUrl("usememos/memos")));
        check("normalizeGitRepoUrl handles https and ssh",
                "https://github.com/foo/bar".equals(Arm64BuildWorkflow.normalizeGitRepoUrl("https://github.com/foo/bar"))
                        && "git@github.com:foo/bar.git".equals(Arm64BuildWorkflow.normalizeGitRepoUrl("git@github.com:foo/bar.git")));
        check("normalizeGitRepoUrl rejects file://, leading '-', shell metachars",
                Arm64BuildWorkflow.normalizeGitRepoUrl("file:///etc/passwd").isEmpty()
                        && Arm64BuildWorkflow.normalizeGitRepoUrl("-oProxyCommand=id").isEmpty()
                        && Arm64BuildWorkflow.normalizeGitRepoUrl("https://github.com/a/b;id").isEmpty());

        check("deriveDefaultRepoName lowercases owner/repo",
                "usememos/memos".equals(Arm64BuildWorkflow.deriveDefaultRepoName("https://github.com/UseMemos/memos.git")));
        check("deriveSourceSlug produces safe slug",
                "usememos-memos".equals(Arm64BuildWorkflow.deriveSourceSlug("https://github.com/UseMemos/memos.git")));
        check("sanitizeRelativePath rejects traversal & absolute path",
                Arm64BuildWorkflow.sanitizeRelativePath("../etc/passwd", "Dockerfile").isEmpty()
                        && Arm64BuildWorkflow.sanitizeRelativePath("/etc/passwd", "Dockerfile").isEmpty()
                        && "docker/Dockerfile".equals(Arm64BuildWorkflow.sanitizeRelativePath("./docker/Dockerfile", "Dockerfile")));

        String df1 = Arm64BuildWorkflow.resolveGuestDockerfilePath("demo-app", ".", "Dockerfile");
        String df2 = Arm64BuildWorkflow.resolveGuestDockerfilePath("demo-app", "sub", "Dockerfile.arm64");
        check("resolveGuestDockerfilePath omits '.' and passes FileGuard",
                "/persist/builder/src/demo-app/Dockerfile".equals(df1)
                        && FileGuard.isAllowedEditPath(df1)
                        && "/persist/builder/src/demo-app/sub/Dockerfile.arm64".equals(df2)
                        && FileGuard.isAllowedEditPath(df2));

        List<String> args = Arm64BuildWorkflow.sanitizeBuildArgs("# comment\nFOO=bar\nBAD KEY=x\nVER=1.2.3\n");
        check("sanitizeBuildArgs keeps only valid KEY=VALUE",
                args.size() == 2 && "FOO=bar".equals(args.get(0)) && "VER=1.2.3".equals(args.get(1)));

        Arm64BuildWorkflow.DockerfileAudit cleanAudit = Arm64BuildWorkflow.auditDockerfile(
                "FROM alpine:3.21\nRUN apk add --no-cache curl\nCMD [\"sh\"]\n");
        check("auditDockerfile passes clean ARM64 Dockerfile", !cleanAudit.hasWarnings);

        Arm64BuildWorkflow.DockerfileAudit badAudit = Arm64BuildWorkflow.auditDockerfile(
                "FROM --platform=linux/amd64 rust:1.80\nRUN curl -LO https://example.com/tool-linux-amd64.tar.gz && cargo build\n");
        check("auditDockerfile flags amd64 platform, amd64 download & rust memory warning",
                badAudit.hasWarnings && badAudit.warnings.size() >= 3);
    }

    private static void testArm64WorkflowStores(File tmpDir) throws IOException {
        File storeDir = new File(tmpDir, "stores");
        storeDir.mkdirs();

        Arm64BuildWorkflow.NodeStore ns = new Arm64BuildWorkflow.NodeStore(storeDir);
        List<Arm64BuildWorkflow.BuildNode> initial = ns.listNodes();
        check("NodeStore always includes local-uml node",
                initial.size() == 1 && Arm64BuildWorkflow.LOCAL_NODE_ID.equals(initial.get(0).id) && initial.get(0).isLocal());
        check("NodeStore refuses deleting local-uml", !ns.deleteRemoteNode(Arm64BuildWorkflow.LOCAL_NODE_ID));

        Arm64BuildWorkflow.BuildNode remote = ns.saveRemoteNode(
                null, "客厅 Ubuntu", "192.168.1.50", 22, "ubuntu", "~/.ssh/id_ed25519", "x86_64", true, "~/u39-builds", "buildx ready");
        check("NodeStore persists remote node", ns.listNodes().size() == 2 && ns.findById(remote.id).host.equals("192.168.1.50"));

        boolean rejected = false;
        try {
            ns.saveRemoteNode(null, "Bad", "-badhost;id", 22, "root", "", "x86_64", true, "~/w", "");
        } catch (IOException expected) {
            rejected = true;
        }
        check("NodeStore rejects invalid/injectable host", rejected);

        check("NodeStore deletes remote node", ns.deleteRemoteNode(remote.id) && ns.listNodes().size() == 1);

        Arm64BuildWorkflow.HistoryStore hs = new Arm64BuildWorkflow.HistoryStore(storeDir);
        hs.record(new Arm64BuildWorkflow.BuildRecord(1700000000000L, "local-uml", "平板本机 UML", "https://github.com/a/b.git",
                "127.0.0.1:5000/a/b:arm64", true, "构建并推送成功"));
        check("HistoryStore persists recent build record",
                hs.listRecent().size() == 1 && "127.0.0.1:5000/a/b:arm64".equals(hs.listRecent().get(0).targetRef));
    }

    private static void testArm64WorkflowCommands() {
        Arm64BuildWorkflow.BuildSpec dockerSpec = new Arm64BuildWorkflow.BuildSpec(
                "https://github.com/foo/bar.git", "main", ".", "Dockerfile",
                "foo/bar", "arm64", "127.0.0.1:5000", Arm64BuildWorkflow.BuildEngine.DOCKER,
                Collections.singletonList("APP_ENV=prod"), true, true, true);
        String cloneCmd = Arm64BuildWorkflow.buildLocalCloneCommand(dockerSpec);
        check("local clone command supports git/builder/alpine-git fallback",
                cloneCmd.contains("git clone --depth 1") && cloneCmd.contains("u39-arm64-builder") && cloneCmd.contains("alpine/git"));

        String buildCmd = Arm64BuildWorkflow.buildLocalBuildAndPushCommand(dockerSpec);
        check("local docker build command includes BuildKit fallback, GOMAXPROCS, push & cleanup",
                buildCmd.contains("DOCKER_BUILDKIT=0")
                        && buildCmd.contains("GOMAXPROCS=2")
                        && buildCmd.contains("APP_ENV=prod")
                        && buildCmd.contains("docker push")
                        && buildCmd.contains("127.0.0.1:5000/foo/bar:arm64")
                        && buildCmd.contains("docker builder prune -f"));

        Arm64BuildWorkflow.BuildSpec podmanSpec = new Arm64BuildWorkflow.BuildSpec(
                "https://github.com/foo/bar.git", "", ".", "Dockerfile",
                "foo/bar", "arm64", "127.0.0.1:5000", Arm64BuildWorkflow.BuildEngine.PODMAN,
                Collections.<String>emptyList(), false, false, false);
        String podCmd = Arm64BuildWorkflow.buildLocalBuildAndPushCommand(podmanSpec);
        check("local podman build command uses --tls-verify=false on push",
                podCmd.contains("podman build --platform linux/arm64") && podCmd.contains("podman push --tls-verify=false"));

        Arm64BuildWorkflow.BuildNode remote = new Arm64BuildWorkflow.BuildNode(
                "node_abcd1234", "Build Server", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.1.50", 2222, "dev", "~/.ssh/id_ed25519", "x86_64", true, "~/u39-builds", "");
        String remoteScript = Arm64BuildWorkflow.buildRemoteBuildScript(remote, dockerSpec, "192.168.1.88", 39505);
        check("remote script uses buildx arm64 --push targeting tablet LAN IP:port",
                remoteScript.contains("docker buildx build --platform linux/arm64")
                        && remoteScript.contains("192.168.1.88:39505/foo/bar:arm64")
                        && remoteScript.contains("--push"));

        String sshCmd = Arm64BuildWorkflow.buildRemoteSshLaunchCommand(remote, dockerSpec, "192.168.1.88", 39505);
        check("remote SSH launch pipes base64 script into ssh -tt",
                sshCmd.contains("base64 -d |") && sshCmd.contains("ssh -tt") && sshCmd.contains("-p 2222") && sshCmd.contains("'dev@192.168.1.50'"));

        String initCmd = Arm64BuildWorkflow.buildInitBuilderEnvCommand();
        check("init builder env writes executable /persist/builder/u39-build.sh",
                initCmd.contains("/persist/builder/u39-build.sh") && initCmd.contains("chmod 755"));

        GitHubCatalog.ParsedInput pPull = GitHubCatalog.parseInput("docker pull ghcr.io/mike666wq/knowledge-web:latest");
        check("parseInput strips 'docker pull ' prefix to DIRECT_IMAGE",
                pPull.kind == GitHubCatalog.InputKind.DIRECT_IMAGE
                        && "ghcr.io/mike666wq/knowledge-web:latest".equals(pPull.imageRef));
        GitHubCatalog.ParsedInput pPodman = GitHubCatalog.parseInput("podman pull ghcr.io/mike666wq/knowledge-web:latest");
        check("parseInput strips 'podman pull ' prefix to DIRECT_IMAGE",
                pPodman.kind == GitHubCatalog.InputKind.DIRECT_IMAGE
                        && "ghcr.io/mike666wq/knowledge-web:latest".equals(pPodman.imageRef));
    }

    private static void testTemplatesRegistered() {
        List<TemplateCatalog.TemplateEntry> list = TemplateCatalog.builtinTemplates();
        boolean hasReg = false, hasBuilder = false;
        for (TemplateCatalog.TemplateEntry t : list) {
            if ("local-registry".equals(t.id)) {
                hasReg = true;
                check("local-registry template is linux/arm64 with env specs",
                        "linux/arm64".equals(t.arch) && TemplateCatalog.envSpecsForTemplate(t).size() >= 2);
            } else if ("arm64-builder".equals(t.id)) {
                hasBuilder = true;
                check("arm64-builder template is linux/arm64 & has no docker.sock",
                        "linux/arm64".equals(t.arch) && !t.yaml.contains("docker.sock"));
            }
        }
        check("TemplateCatalog contains >= 19 templates including local-registry & arm64-builder",
                list.size() >= 19 && hasReg && hasBuilder);
    }
}
