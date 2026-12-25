package local.u39.containers;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * v10.0.0 Page-Aware Floating Ops Agent Regression Suite (pure host JVM + mock OpenAI SSE HttpServer).
 * Verifies:
 * 1. OpsPageContext redaction, badgeSummary, promptBlock bounds, contextual quickPromptsFor
 * 2. OpsApprovalGate L0/L1/L2 classification, catastrophic hard-blocks, sensitive reads, protected writes,
 *    fail-closed unknown shell, and strict non-grantability of L2
 * 3. OpsAgentConfigStore.normalizeChatCompletionsUrl
 * 4. OpsToolRegistry.truncateOutput
 * 5. Full multi-step OpenAI SSE streaming tool-calling loop with L0 auto, L1 DENY/ALLOW_ONCE/ALLOW_SESSION,
 *    and L2 always-prompting behavior
 */
public final class V100OpsAgentRegressionTest {
    public static void main(String[] args) throws Exception {
        testPageContext();
        testApprovalGate();
        testUrlNormalizer();
        testModelsUrlAndFetch();
        testOutputTruncation();
        testMarkdownParser();
        testThreadStoreAndSkills();
        testNewToolsAndIdentityHeaders();
        testWindowLayoutAndSlashCommands();
        testV103AlmaPolishHelpers();
        testMultiProviderAndDualEndpoint();
        testMockSseAgentLoop();
        System.out.println("V100OpsAgentRegressionTest OK");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void expectThrows(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException: " + msg);
    }

    private static void testPageContext() {
        String raw = "key=sk-1234567890abcdef123456 Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.test "
                + "password=mySecret99\n-----BEGIN OPENSSH PRIVATE KEY-----\nABCD\n-----END OPENSSH PRIVATE KEY-----";
        String red = OpsPageContext.redactSecrets(raw);
        check(!red.contains("sk-1234567890abcdef"), "OpenAI key redacted: " + red);
        check(!red.contains("eyJhbGciOiJIUzI1NiJ9"), "Bearer redacted: " + red);
        check(!red.contains("mySecret99"), "password redacted: " + red);
        check(!red.contains("ABCD"), "PEM private key redacted: " + red);

        List<String> qpCluster = OpsPageContext.quickPromptsFor("CLUSTER", "服务器集群", "srv_detail:n1", "asus-ubuntu");
        check(qpCluster.size() == 3 && qpCluster.get(0).contains("asus-ubuntu"), "drawer-aware quick prompts");
        List<String> qpTerm = OpsPageContext.quickPromptsFor("TERMINAL", "终端", "", "mint");
        check(qpTerm.size() == 3 && qpTerm.get(0).contains("终端"), "terminal quick prompts");

        OpsPageContext ctx = new OpsPageContext("INFRA", "存储与文件", "文件管理器",
                "n1", "cloud-shouer", "bbben.xyz:22", "公网",
                false, "4C/1024M", "file:/etc/nginx", "nginx.conf", "/etc/nginx/nginx.conf",
                "token=supersecret12345", qpCluster);
        check(ctx.badgeSummary().contains("存储与文件") && ctx.badgeSummary().contains("nginx.conf")
                && ctx.badgeSummary().contains("cloud-shouer"), "badgeSummary: " + ctx.badgeSummary());
        String pb = ctx.toPromptBlock();
        check(pb.contains("[当前页面上下文]") && !pb.contains("supersecret12345"), "prompt block redacted");
    }

    private static void testApprovalGate() {
        OpsApprovalGate gate = new OpsApprovalGate();

        // L0 tools
        OpsApprovalGate.Assessment cs = OpsApprovalGate.classifyTool("cluster_status", "n1", true, "", "", "");
        check(cs.level == OpsApprovalGate.RiskLevel.L0_READ && !cs.hardBlocked, "cluster_status L0");
        check(!gate.requiresPrompt(OpsApprovalGate.PolicyMode.STANDARD, cs), "STANDARD auto-allows L0");
        check(gate.requiresPrompt(OpsApprovalGate.PolicyMode.STRICT, cs), "STRICT prompts even L0");

        // Sensitive fs_read hard-blocked
        check(OpsApprovalGate.classifyTool("fs_read", "n1", true, "/etc/shadow", "", "").hardBlocked,
                "/etc/shadow hard blocked");
        check(OpsApprovalGate.classifyTool("fs_read", "n1", true, "/root/.ssh/id_ed25519", "", "").hardBlocked,
                "private key hard blocked");
        check(!OpsApprovalGate.classifyTool("fs_read", "n1", true, "/etc/nginx/nginx.conf", "", "").hardBlocked,
                "normal config allowed");

        // L1 tools + session grant
        OpsApprovalGate.Assessment da = OpsApprovalGate.classifyTool("docker_action", "n1", true, "", "restart", "");
        check(da.level == OpsApprovalGate.RiskLevel.L1_CHANGE && da.allowSessionGrant, "docker restart L1");
        check(gate.requiresPrompt(OpsApprovalGate.PolicyMode.STANDARD, da), "L1 initially prompts");
        gate.recordDecision(da, OpsApprovalGate.Decision.ALLOW_SESSION);
        check(!gate.requiresPrompt(OpsApprovalGate.PolicyMode.STANDARD, da), "L1 honors session grant");
        check(gate.requiresPrompt(OpsApprovalGate.PolicyMode.STRICT, da), "STRICT ignores session grant");
        check(OpsApprovalGate.classifyTool("docker_action", "n1", true, "", "rm", "").hardBlocked,
                "docker_action rm blocked");

        // Protected fs_write hard-blocked
        check(OpsApprovalGate.classifyTool("fs_write", "local-uml", false, "/persist/docker/overlay2/x", "", "").hardBlocked,
                "local docker overlay2 write blocked");
        check(OpsApprovalGate.classifyTool("fs_write", "n1", true, "/proc/sys/kernel/hostname", "", "").hardBlocked,
                "remote /proc write blocked");
        check(OpsApprovalGate.classifyTool("fs_write", "n1", true, "/home/u/app.conf", "", "").level == OpsApprovalGate.RiskLevel.L1_CHANGE,
                "remote home write L1");

        // L2 tools NEVER session-granted
        OpsApprovalGate.Assessment hp = OpsApprovalGate.classifyTool("host_power", "n1", true, "", "reboot", "");
        check(hp.level == OpsApprovalGate.RiskLevel.L2_HIGH && !hp.allowSessionGrant, "host_power L2 no session");
        gate.recordDecision(hp, OpsApprovalGate.Decision.ALLOW_SESSION);
        check(gate.requiresPrompt(OpsApprovalGate.PolicyMode.STANDARD, hp), "L2 MUST still prompt after ALLOW_SESSION");

        // Shell classification (Alma bash_gate parity)
        check(OpsApprovalGate.classifyShellCommand("df -h").level == OpsApprovalGate.RiskLevel.L0_READ, "df -h L0");
        check(OpsApprovalGate.classifyShellCommand("docker ps | grep web | head -n 5").level == OpsApprovalGate.RiskLevel.L0_READ,
                "safe pipe filter L0");
        check(OpsApprovalGate.classifyShellCommand("cat /etc/shadow").hardBlocked, "cat /etc/shadow blocked");
        check(OpsApprovalGate.classifyShellCommand("rm -rf /").hardBlocked, "rm -rf / catastrophic blocked");
        check(OpsApprovalGate.classifyShellCommand(":(){ :|:& };:").hardBlocked, "fork bomb blocked");
        check(OpsApprovalGate.classifyShellCommand("rm -rf /tmp/foo").level == OpsApprovalGate.RiskLevel.L2_HIGH,
                "rm -rf /tmp/foo L2");
        check(OpsApprovalGate.classifyShellCommand("df -h; id").level == OpsApprovalGate.RiskLevel.L2_HIGH,
                "chained cmd L2");
        check(OpsApprovalGate.classifyShellCommand("echo hi > /tmp/a").level == OpsApprovalGate.RiskLevel.L2_HIGH,
                "redirect L2");
        check(OpsApprovalGate.classifyShellCommand("customtool --check").level == OpsApprovalGate.RiskLevel.L1_CHANGE,
                "unknown single cmd fail-closed L1");
    }

    private static void testUrlNormalizer() {
        check("https://api.openai.com/v1/chat/completions".equals(
                OpsAgentConfigStore.normalizeChatCompletionsUrl("https://api.openai.com/v1/")), "openai /v1/");
        check("https://api.deepseek.com/v1/chat/completions".equals(
                OpsAgentConfigStore.normalizeChatCompletionsUrl("https://api.deepseek.com")), "deepseek bare");
        check("http://192.168.31.200:11434/v1/chat/completions".equals(
                OpsAgentConfigStore.normalizeChatCompletionsUrl("http://192.168.31.200:11434/v1")), "ollama lan");
        check("https://proxy.example.com/v1/chat/completions".equals(
                OpsAgentConfigStore.normalizeChatCompletionsUrl("https://proxy.example.com/v1/chat/completions")),
                "already full");
        expectThrows(() -> OpsAgentConfigStore.normalizeChatCompletionsUrl("ftp://bad"), "ftp rejected");
        expectThrows(() -> OpsAgentConfigStore.normalizeChatCompletionsUrl(""), "empty rejected");
    }

    private static void testModelsUrlAndFetch() throws Exception {
        check("https://api.openai.com/v1/models".equals(
                OpsAgentConfigStore.normalizeModelsUrl("https://api.openai.com/v1/")), "models /v1/");
        check("https://api.deepseek.com/v1/models".equals(
                OpsAgentConfigStore.normalizeModelsUrl("https://api.deepseek.com")), "models bare");
        check("https://api.example.com/v1/models".equals(
                OpsAgentConfigStore.normalizeModelsUrl("https://api.example.com/v1/chat/completions")),
                "models from chat/completions");
        check("http://192.168.31.200:11434/v1/models".equals(
                OpsAgentConfigStore.normalizeModelsUrl("http://192.168.31.200:11434/v1")), "models ollama");
        java.io.File manifest = new java.io.File("app/src/main/AndroidManifest.xml");
        if (manifest.isFile()) {
            String xml = new String(java.nio.file.Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
            check(xml.contains("android:usesCleartextTraffic=\"true\""),
                    "AndroidManifest must allow cleartext HTTP for LAN LLM endpoints");
        }
        expectThrows(() -> OpsAgentConfigStore.normalizeModelsUrl("bad://url"), "invalid scheme");

        OpsAgentConfigStore.Config emptyModelCfg = new OpsAgentConfigStore.Config(
                "https://api.deepseek.com/v1", "", Collections.singletonList("deepseek-chat"),
                OpsApprovalGate.PolicyMode.STANDARD, true, 8, 0.2);
        check(emptyModelCfg.model.isEmpty() && emptyModelCfg.enabledModels.size() == 1,
                "config allows empty active model with enabledModels list");

        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/v1/models", ex -> {
            byte[] b = "{\"data\":[{\"id\":\"z-model\"},{\"id\":\"a-model\"},{\"id\":\"a-model\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        srv.createContext("/ollama/v1/models", ex -> {
            byte[] b = "{\"models\":[{\"name\":\"qwen2.5:7b\"},{\"name\":\"llama3.2:3b\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        srv.createContext("/err/v1/models", ex -> {
            byte[] b = "{\"error\":\"bad key sk-1234567890abcdef12345\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(401, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        srv.start();
        try {
            int port = srv.getAddress().getPort();
            OpsLlmClient client = new OpsLlmClient();
            List<String> oai = client.fetchModels("http://127.0.0.1:" + port + "/v1", "sk-test");
            check(oai.size() == 2 && "a-model".equals(oai.get(0)) && "z-model".equals(oai.get(1)),
                    "openai /v1/models dedup & sort: " + oai);
            List<String> oll = client.fetchModels("http://127.0.0.1:" + port + "/ollama/v1", "");
            check(oll.size() == 2 && "llama3.2:3b".equals(oll.get(0)) && "qwen2.5:7b".equals(oll.get(1)),
                    "ollama models[] parse: " + oll);
            boolean threwRedacted = false;
            try {
                client.fetchModels("http://127.0.0.1:" + port + "/err/v1", "sk-secret");
            } catch (java.io.IOException expected) {
                threwRedacted = expected.getMessage().contains("401")
                        && !expected.getMessage().contains("sk-1234567890abcdef");
            }
            check(threwRedacted, "HTTP 401 error redacts API key");
        } finally {
            srv.stop(0);
        }
    }

    private static void testOutputTruncation() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12000; i++) sb.append('A');
        String tr = OpsToolRegistry.truncateOutput(sb.toString(), OpsToolRegistry.MAX_OUTPUT_CHARS);
        check(tr.length() < 8300 && tr.contains("已省略"), "output truncated with marker: len=" + tr.length());
        check("short".equals(OpsToolRegistry.truncateOutput("short", 1000)), "short untouched");
    }

    private static void testMultiProviderAndDualEndpoint() {
        check("家中 Mint".equals(OpsAgentConfigStore.inferProviderName("http://mint:3425/v1")), "infer mint name");
        check("OpenAI".equals(OpsAgentConfigStore.inferProviderName("https://api.openai.com/v1")), "infer openai name");
        check("DeepSeek".equals(OpsAgentConfigStore.inferProviderName("https://api.deepseek.com/v1")), "infer deepseek name");

        OpsAgentConfigStore.ProviderProfile p1 = new OpsAgentConfigStore.ProviderProfile(
                "default", "家中 Mint", "http://mint:3425/v1", "https://ai.example.com/v1",
                "glm-5.3-flash", Collections.singletonList("glm-5.3-flash"));
        OpsAgentConfigStore.ProviderProfile p2 = new OpsAgentConfigStore.ProviderProfile(
                "p_openai", "OpenAI", "https://api.openai.com/v1", "",
                "gpt-4o-mini", Collections.singletonList("gpt-4o-mini"));
        List<OpsAgentConfigStore.ProviderProfile> src = new ArrayList<>();
        src.add(p1);
        src.add(p2);
        String json = OpsAgentConfigStore.serializeProviders(src);
        List<OpsAgentConfigStore.ProviderProfile> parsed = OpsAgentConfigStore.parseProviders(json);
        check(parsed.size() == 2, "2 providers parsed");
        check("default".equals(parsed.get(0).id)
                && "http://mint:3425/v1".equals(parsed.get(0).baseUrl)
                && "https://ai.example.com/v1".equals(parsed.get(0).remoteBaseUrl)
                && "glm-5.3-flash".equals(parsed.get(0).activeModel), "p1 round-trip");
        check("p_openai".equals(parsed.get(1).id)
                && "".equals(parsed.get(1).remoteBaseUrl)
                && "gpt-4o-mini".equals(parsed.get(1).activeModel), "p2 round-trip");

        // 1. Home LAN (!isAway) -> primary baseUrl
        OpsAgentConfigStore.ResolvedEndpoint rHome = OpsAgentConfigStore.resolveEndpoint(
                "http://mint:3425/v1", "https://ai.example.com/v1", false, false, "192.168.31.60", -1);
        check("http://mint:3425/v1".equals(rHome.url) && !rHome.usingRemote && !rHome.viaHomeGateway && !rHome.unreachableWarning,
                "home selects primary");

        // 2. Away + remoteBaseUrl set -> remoteBaseUrl
        OpsAgentConfigStore.ResolvedEndpoint rAwayRemote = OpsAgentConfigStore.resolveEndpoint(
                "http://mint:3425/v1", "https://ai.example.com/v1", true, false, "192.168.31.60", -1);
        check("https://ai.example.com/v1".equals(rAwayRemote.url) && rAwayRemote.usingRemote && !rAwayRemote.unreachableWarning,
                "away selects remoteBaseUrl");

        // 3. Away + no remoteBaseUrl + Home Gateway active -> primary via Home Gateway
        OpsAgentConfigStore.ResolvedEndpoint rAwayGw = OpsAgentConfigStore.resolveEndpoint(
                "http://mint:3425/v1", "", true, true, "192.168.31.60", 7897);
        check("http://mint:3425/v1".equals(rAwayGw.url) && !rAwayGw.usingRemote && rAwayGw.viaHomeGateway && !rAwayGw.unreachableWarning,
                "away uses home gateway proxy");

        // 4. Away + LAN baseUrl + no remoteBaseUrl + Home Gateway inactive -> warning
        OpsAgentConfigStore.ResolvedEndpoint rAwayWarn = OpsAgentConfigStore.resolveEndpoint(
                "http://mint:3425/v1", "", true, false, "192.168.31.60", -1);
        check(rAwayWarn.unreachableWarning && !rAwayWarn.viaHomeGateway, "away LAN without gateway warns");

        // 5. Away + public baseUrl + Home Gateway inactive -> direct public
        OpsAgentConfigStore.ResolvedEndpoint rAwayPub = OpsAgentConfigStore.resolveEndpoint(
                "https://api.openai.com/v1", "", true, false, "192.168.31.60", -1);
        check("https://api.openai.com/v1".equals(rAwayPub.url) && !rAwayPub.viaHomeGateway && !rAwayPub.unreachableWarning,
                "away public direct");

        OpsAgentConfigStore.Config dualCfg = new OpsAgentConfigStore.Config(
                "default", "家中 Mint", "http://mint:3425/v1", "https://ai.example.com/v1",
                "glm-5.3-flash", Collections.singletonList("glm-5.3-flash"),
                OpsApprovalGate.PolicyMode.STANDARD, true, 8, 0.2);
        check("http://mint:3425/v1".equals(dualCfg.effectiveBaseUrl(false)), "effective home url");
        check("https://ai.example.com/v1".equals(dualCfg.effectiveBaseUrl(true)), "effective away url");
    }

    private static void testMockSseAgentLoop() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/v1/chat/completions", ex -> {
            int n = callCount.incrementAndGet();
            String sse;
            if (n == 1) {
                // Chunked delta.tool_calls for L0 cluster_status
                sse = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"cluster_\",\"arguments\":\"\"}}]}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"status\",\"arguments\":\"{\\\"\"}}]}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"}\"}}]}}],\"finish_reason\":\"tool_calls\"}\n\n"
                        + "data: [DONE]\n\n";
            } else {
                // Final streamed text reply
                sse = "data: {\"choices\":[{\"delta\":{\"content\":\"集群状态\"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"正常：在线 1/1。\"}}],\"finish_reason\":\"stop\"}\n\n"
                        + "data: [DONE]\n\n";
            }
            byte[] b = sse.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        srv.start();
        try {
            int port = srv.getAddress().getPort();
            ClusterStateStore store = new ClusterStateStore();
            Arm64BuildWorkflow.BuildNode node = new Arm64BuildWorkflow.BuildNode(
                    "n-mock", "mock-lan", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                    "192.168.31.10", 22, "root", "", "amd64", false, "/opt", "");
            ClusterNodeState.RichTelemetry tel = new ClusterNodeState.RichTelemetry(
                    "mock-lan", "Debian 12", "6.1", "x86_64", "2d",
                    4, 15, 15.0, 10.0, 5.0, 0.0, "EPYC",
                    "0.2", "0.2", "0.1",
                    1024, 4096, 0, 0, "10/40G", 25,
                    0L, 0L, 0L, 0L, false,
                    "26", 3, 3, 0, Collections.emptyList(),
                    1000L, 850L, 100L, 50L, 0L, 1000L);
            store.putRuntime(node.id, new ClusterNodeState.NodeRuntime(
                    ClusterNodeState.ConnState.FINISHED, ClusterNodeState.ErrorKind.NONE, "", 20L, 100L, tel));

            OpsToolRegistry registry = new OpsToolRegistry(new OpsToolRegistry.RuntimeBridge() {
                @Override public ClusterStateStore clusterStateStore() { return store; }
                @Override public List<Arm64BuildWorkflow.BuildNode> allNodes() { return Collections.singletonList(node); }
                @Override public Arm64BuildWorkflow.BuildNode activeNode() { return node; }
                @Override public boolean isUmlRunning() { return false; }
                @Override public String umlSessionToken() { return ""; }
                @Override public PortForwardStore portForwardStore() { return null; }
                @Override public SshTunnelStore sshTunnelStore() { return null; }
                @Override public String toggleUml(boolean wantRunning) { return "ok"; }
                @Override public String navigateApp(String target, String nodeId) { return "nav:" + target; }
                @Override public void onAfterMutation(String nodeId, String toolName) { }
            });

            List<String> audits = new ArrayList<>();
            OpsAgentEngine engine = new OpsAgentEngine(new OpsLlmClient(), registry, new OpsApprovalGate(),
                    (nid, tool, risk, dec, sum) -> audits.add(tool + ":" + dec));

            StringBuilder streamed = new StringBuilder();
            String[] finishedTool = {""};
            String[] finalAns = {""};
            int[] approvals = {0};
            OpsAgentConfigStore.Config cfg = new OpsAgentConfigStore.Config(
                    "http://127.0.0.1:" + port + "/v1", "mock-model",
                    OpsApprovalGate.PolicyMode.STANDARD, true, 6, 0.0);
            engine.runTurn(cfg, "", "帮我查一下集群状态",
                    new OpsPageContext("CLUSTER", "服务器集群", "服务器集群", "n-mock", "mock-lan",
                            "192.168.31.10:22", "内网", false, "", "", "", "", "", Collections.emptyList()),
                    new OpsAgentEngine.TurnListener() {
                        @Override public void onTurnStart(String userText) { }
                        @Override public void onAssistantDelta(String delta) { streamed.append(delta); }
                        @Override public void onReasoningDelta(String delta) { }
                        @Override public void onToolPlanned(String callId, String toolName, String argsSummary, OpsApprovalGate.Assessment assessment) { }
                        @Override public void onApprovalNeeded(String callId, String toolName, String targetLabel, String detail, OpsApprovalGate.Assessment assessment, Consumer<OpsApprovalGate.Decision> responder) {
                            approvals[0]++;
                            responder.accept(OpsApprovalGate.Decision.DENY);
                        }
                        @Override public void onToolFinished(String callId, String toolName, boolean ok, String outputPreview) {
                            finishedTool[0] = toolName + ":" + ok + ":" + outputPreview.contains("mock-lan");
                        }
                        @Override public void onTurnComplete(String finalAssistantText, int stepsUsed) {
                            finalAns[0] = finalAssistantText + "#" + stepsUsed;
                        }
                        @Override public void onTurnError(String errorMessage) {
                            throw new AssertionError("Unexpected turn error: " + errorMessage);
                        }
                    });

            check(callCount.get() == 2, "expected 2 HTTP turns (tool + answer), got " + callCount.get());
            check(approvals[0] == 0, "L0 cluster_status must not prompt");
            check("cluster_status:true:true".equals(finishedTool[0]), "tool exec ok: " + finishedTool[0]);
            check("集群状态正常：在线 1/1。".equals(streamed.toString()), "streamed text: " + streamed);
            check("集群状态正常：在线 1/1。#2".equals(finalAns[0]), "final ans: " + finalAns[0]);
            check(audits.contains("cluster_status:AUTO"), "audit logged AUTO");
        } finally {
            srv.stop(0);
        }
    }

    private static void testMarkdownParser() {
        String md = "## 巡检结论\n"
                + "系统 **正常**，`local-uml` 负载低。\n\n"
                + "| 节点 | CPU | 内存 |\n"
                + "| --- | --- | --- |\n"
                + "| mint | 2.1% | 37% |\n"
                + "| cloud-shouer | 1.5% | 25% |\n\n"
                + "- 异常单元：`rc-local.service`\n"
                + "- 容器：10/10 正常\n\n"
                + "> 提示：先确认影响面\n\n"
                + "```bash\n"
                + "systemctl status rc-local.service\n"
                + "```\n";
        List<OpsMarkdownRenderer.MdBlock> blocks = OpsMarkdownRenderer.parseBlocks(md);
        check(blocks.size() == 6, "expected 6 markdown blocks, got " + blocks.size());
        check(blocks.get(0).kind == OpsMarkdownRenderer.BlockKind.HEADING && blocks.get(0).level == 2, "heading parsed");
        check(blocks.get(1).kind == OpsMarkdownRenderer.BlockKind.PARAGRAPH, "paragraph parsed");
        check(blocks.get(2).kind == OpsMarkdownRenderer.BlockKind.TABLE && blocks.get(2).rows.size() == 3, "table parsed");
        check("mint".equals(blocks.get(2).rows.get(1).get(0)), "table cell parsed");
        check(blocks.get(3).kind == OpsMarkdownRenderer.BlockKind.LIST && blocks.get(3).items.size() == 2, "list parsed");
        check(blocks.get(4).kind == OpsMarkdownRenderer.BlockKind.QUOTE, "quote parsed");
        check(blocks.get(5).kind == OpsMarkdownRenderer.BlockKind.CODE && "bash".equals(blocks.get(5).lang), "code block parsed");
        check(OpsMarkdownRenderer.isShellLang("bash") && !OpsMarkdownRenderer.isShellLang("yaml"), "isShellLang");
    }

    private static void testThreadStoreAndSkills() throws Exception {
        java.io.File tmp = java.nio.file.Files.createTempDirectory("u39-ops-threads-").toFile();
        try {
            OpsThreadStore store = new OpsThreadStore(tmp);
            OpsThreadStore.ThreadData td = store.createThread("mint");
            td.uiEntries.add(new OpsThreadStore.UiEntry("USER", "执行一次全集群深度巡检并总结异常服务", "", 100L));
            td.uiEntries.add(new OpsThreadStore.UiEntry("ASSISTANT", "## 完成", "", 200L));
            td.llmHistory.add(OpsLlmClient.LlmMessage.user("执行一次全集群深度巡检并总结异常服务"));
            store.saveThread(td);

            List<OpsThreadStore.ThreadSummary> list = store.listThreads();
            check(list.size() == 1 && list.get(0).messageCount == 2, "thread indexed");
            check(list.get(0).title.startsWith("执行一次全集群深度巡检"), "auto title: " + list.get(0).title);

            OpsThreadStore.ThreadData loaded = store.loadThread(td.summary.id);
            check(loaded != null && loaded.uiEntries.size() == 2 && loaded.llmHistory.size() == 1, "thread reloaded");

            store.deleteThread(td.summary.id);
            check(store.listThreads().isEmpty(), "thread deleted");

            List<OpsSkillCatalog.Skill> skills = new OpsSkillCatalog(tmp).listAll();
            check(skills.size() >= 6, "built-in 6+ skills expected");
        } finally {
            deleteRecursively(tmp);
        }
    }

    private static void testNewToolsAndIdentityHeaders() {
        check(OpsApprovalGate.classifyTool("probe_cluster", "all", true, "", "", "").level == OpsApprovalGate.RiskLevel.L0_READ,
                "probe_cluster is L0");
        check(OpsApprovalGate.classifyTool("fs_search", "n1", true, "/etc", "", "").level == OpsApprovalGate.RiskLevel.L0_READ,
                "fs_search is L0");
        check(OpsApprovalGate.classifyTool("app_navigate", "active", false, "", "", "").level == OpsApprovalGate.RiskLevel.L0_READ,
                "app_navigate is L0");

        ClusterStateStore st = new ClusterStateStore();
        Arm64BuildWorkflow.BuildNode remote = new Arm64BuildWorkflow.BuildNode(
                "n-unpolled", "mint", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.60", 22, "root", "", "amd64", false, "/opt", "");
        OpsToolRegistry reg = new OpsToolRegistry(new OpsToolRegistry.RuntimeBridge() {
            @Override public ClusterStateStore clusterStateStore() { return st; }
            @Override public List<Arm64BuildWorkflow.BuildNode> allNodes() { return Collections.singletonList(remote); }
            @Override public Arm64BuildWorkflow.BuildNode activeNode() { return remote; }
            @Override public boolean isUmlRunning() { return true; }
            @Override public String umlSessionToken() { return ""; }
            @Override public PortForwardStore portForwardStore() { return null; }
            @Override public SshTunnelStore sshTunnelStore() { return null; }
            @Override public String toggleUml(boolean wantRunning) { return "ok"; }
            @Override public String navigateApp(String target, String nodeId) { return "ok:" + target; }
            @Override public void onAfterMutation(String nodeId, String toolName) { }
        });
        OpsToolRegistry.ToolExecResult cs = reg.execute("cluster_status", new java.util.LinkedHashMap<>());
        check(cs.ok && cs.output.contains("未探活") && cs.output.contains("并非失联"),
                "cluster_status must distinguish unprobed from offline: " + cs.output);
        check(cs.output.contains("平板本机 UML"), "cluster_status distinguishes local UML");
    }

    private static void testWindowLayoutAndSlashCommands() {
        // Window clamp: out-of-bounds + oversized + undersized
        OpsWindowLayout.RectState st1 = OpsWindowLayout.clampWindow(
                -50, 9999, 200, 150, 1280, 800, 320, 320, 1200, 720, 8);
        check(st1.x == 8 && st1.width == 320 && st1.height == 320 && st1.y == 800 - 320 - 8,
                "window clamp min/edges: " + st1.x + "," + st1.y + "," + st1.width + "x" + st1.height);

        OpsWindowLayout.RectState st2 = OpsWindowLayout.clampWindow(
                1000, 20, 2000, 1200, 1280, 800, 320, 320, 1100, 700, 10);
        check(st2.width == 1100 && st2.height == 700 && st2.x == 170 && st2.y == 20,
                "window clamp max/right: " + st2.x + "," + st2.y + "," + st2.width + "x" + st2.height);

        // Bubble clamp
        int[] b1 = OpsWindowLayout.clampBubble(-20, 900, 120, 44, 1280, 800, 6);
        check(b1[0] == 6 && b1[1] == 800 - 44 - 6, "bubble clamp low/high");
        int[] b2 = OpsWindowLayout.clampBubble(2000, -10, 120, 44, 1280, 800, 6);
        check(b2[0] == 1280 - 120 - 6 && b2[1] == 6, "bubble clamp right/top");

        // Slash commands
        List<OpsWindowLayout.SlashCommand> cmds = OpsWindowLayout.slashCommands();
        check(cmds.size() == 6, "expected 6 slash commands, got " + cmds.size());
        check(OpsWindowLayout.matchSlash("/巡检") != null && !OpsWindowLayout.matchSlash("/巡检").prompt.isEmpty(),
                "/巡检 matched");
        check(OpsWindowLayout.matchSlash("/异常") != null, "/异常 matched");
        check(OpsWindowLayout.matchSlash("/容器") != null, "/容器 matched");
        check(OpsWindowLayout.matchSlash("/磁盘") != null, "/磁盘 matched");
        check(OpsWindowLayout.matchSlash("/网络") != null, "/网络 matched");
        check(OpsWindowLayout.matchSlash("/新对话") != null && OpsWindowLayout.matchSlash("/新对话").isNewThread,
                "/新对话 resets thread");
        check(OpsWindowLayout.matchSlash("普通提问") == null && OpsWindowLayout.matchSlash("/不存在") == null,
                "non-matching slash returns null");

        // Turn metrics formatting
        String m1 = OpsWindowLayout.formatTurnMeta(2, 4320L, 320);
        check("2 步 · 4.3s · ~320 字".equals(m1), "turn meta: " + m1);
        String m2 = OpsWindowLayout.formatTurnMeta(1, 15200L, 0);
        check("1 步 · 15s".equals(m2), "turn meta >=10s no chars: " + m2);
    }

    private static void testV103AlmaPolishHelpers() {
        // Magnetic edge snap
        int[] leftSnap = OpsWindowLayout.snapBubbleToEdge(300, 200, 120, 44, 1280, 800, 8);
        check(leftSnap[0] == 8 && leftSnap[1] == 200, "snap left: " + leftSnap[0] + "," + leftSnap[1]);
        int[] rightSnap = OpsWindowLayout.snapBubbleToEdge(600, 900, 120, 44, 1280, 800, 8);
        check(rightSnap[0] == 1280 - 120 - 8 && rightSnap[1] == 800 - 44 - 8,
                "snap right with Y clamp: " + rightSnap[0] + "," + rightSnap[1]);

        // IME avoidance geometry (never mutates saved)
        OpsWindowLayout.RectState saved = new OpsWindowLayout.RectState(700, 260, 460, 500);
        OpsWindowLayout.RectState shifted = OpsWindowLayout.adjustWindowForIme(
                saved, 1280, 800, 320, 320, 320, 1200, 720, 8);
        check(saved.y == 260 && saved.height == 500, "saved geometry immutable");
        check(shifted.y == 8 && shifted.height == 464,
                "IME shifts up & shrinks cleanly: y=" + shifted.y + " h=" + shifted.height);

        // Model display & namespace grouping
        OpsWindowLayout.ModelDisplay md1 = OpsWindowLayout.parseModelDisplay("auto/glm-5.3-flash");
        check("auto".equals(md1.providerTag) && "glm-5.3-flash".equals(md1.shortName)
                && "auto/glm-5.3-flash".equals(md1.fullId), "prefixed model display");
        OpsWindowLayout.ModelDisplay md2 = OpsWindowLayout.parseModelDisplay("gpt-4o-mini");
        check(md2.providerTag.isEmpty() && "gpt-4o-mini".equals(md2.shortName), "unprefixed model display");

        List<String> groups = OpsWindowLayout.extractModelGroups(
                java.util.Arrays.asList("auto/glm-5.3-flash", "gpt-4o-mini"),
                java.util.Arrays.asList("deepseek/deepseek-flash", "auto/qwen4-35b-a3b"));
        check(groups.size() == 4 && "全部".equals(groups.get(0)) && "auto".equals(groups.get(1))
                && "deepseek".equals(groups.get(2)) && "其他".equals(groups.get(3)),
                "model groups: " + groups);
        check(OpsWindowLayout.matchesModelGroup("auto/glm-5.3-flash", "auto"), "matches auto");
        check(OpsWindowLayout.matchesModelGroup("gpt-4o-mini", "其他"), "matches 其他");
        check(!OpsWindowLayout.matchesModelGroup("gpt-4o-mini", "auto"), "non-match");

        // Stream speed & turn meta
        check("".equals(OpsWindowLayout.formatStreamSpeed(10, 100L)), "short duration suppressed");
        check("100 字/s".equals(OpsWindowLayout.formatStreamSpeed(200, 2000L)), "stream speed");
        String ms = OpsWindowLayout.formatTurnMetaWithSpeed(2, 2000L, 200);
        check(ms.contains("2 步 · 2.0s · ~200 字 · 100 字/s"), "meta with speed: " + ms);

        // Context token water-level estimator
        List<OpsLlmClient.LlmMessage> smallHist = Collections.singletonList(
                OpsLlmClient.LlmMessage.user("你好世界 test"));
        OpsWindowLayout.ContextUsage uOk = OpsWindowLayout.estimateContextUsage(smallHist, 1000);
        check(uOk.level == 0 && uOk.usedTokens > 12, "usage OK: " + uOk.usedTokens);
        StringBuilder warnBuf = new StringBuilder();
        for (int i = 0; i < 750; i++) warnBuf.append('测');
        OpsWindowLayout.ContextUsage uWarn = OpsWindowLayout.estimateContextUsage(
                Collections.singletonList(OpsLlmClient.LlmMessage.user(warnBuf.toString())), 1000);
        check(uWarn.level == 1 && uWarn.percent >= 70 && uWarn.percent < 88, "usage WARN: " + uWarn.percent);
        StringBuilder highBuf = new StringBuilder();
        for (int i = 0; i < 920; i++) highBuf.append('测');
        OpsWindowLayout.ContextUsage uHigh = OpsWindowLayout.estimateContextUsage(
                Collections.singletonList(OpsLlmClient.LlmMessage.user(highBuf.toString())), 1000);
        check(uHigh.level == 2 && uHigh.percent >= 88, "usage HIGH: " + uHigh.percent);
        check("512".equals(OpsWindowLayout.formatTokenCount(512))
                && "2.4k".equals(OpsWindowLayout.formatTokenCount(2400)), "formatTokenCount");

        // Thread node filtering
        List<OpsThreadStore.ThreadSummary> ts = java.util.Arrays.asList(
                new OpsThreadStore.ThreadSummary("t1", "巡检", 10L, "mint", 4),
                new OpsThreadStore.ThreadSummary("t2", "日志", 20L, "cloud-shouer", 2),
                new OpsThreadStore.ThreadSummary("t3", "磁盘", 30L, "mint", 6));
        List<String> nodes = OpsWindowLayout.extractThreadNodes(ts, "cloud-shouer");
        check(nodes.size() == 3 && "全部".equals(nodes.get(0)) && "cloud-shouer".equals(nodes.get(1))
                && "mint".equals(nodes.get(2)), "thread nodes order: " + nodes);
        check(OpsWindowLayout.filterThreadsByNode(ts, "全部").size() == 3, "filter all");
        check(OpsWindowLayout.filterThreadsByNode(ts, "mint").size() == 2, "filter mint");
        check(OpsWindowLayout.filterThreadsByNode(ts, "cloud-shouer").size() == 1, "filter cloud-shouer");

        // Default quick phrases
        check(OpsAgentConfigStore.defaultQuickPhrases().size() >= 4, "default quick phrases >= 4");
    }

    private static void deleteRecursively(java.io.File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            java.io.File[] children = f.listFiles();
            if (children != null) {
                for (java.io.File c : children) deleteRecursively(c);
            }
        }
        f.delete();
    }
}
