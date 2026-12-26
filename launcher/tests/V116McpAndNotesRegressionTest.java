package local.u39.containers;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * v11.6.0 Regression Tests — Generic Streamable HTTP MCP Client + OpenWebUI Notes Workspace.
 *
 * Covers:
 *  1. McpServerStore: presets, CRUD, atomic JSON persistence, zero plaintext token on disk,
 *     CORE_NOTES / ALL_READONLY / CUSTOM filtering & cap, OpenAI tool name encoding/decoding
 *     (including >64-char SHA-256 hash stability), risk classification, LAN/Away endpoint routing.
 *  2. McpClient: JSON & SSE parsing, loopback HttpServer E2E (initialize, paginated listTools,
 *     callTool structuredContent/content/isError), Accept & MCP-Protocol-Version & Bearer headers,
 *     strict absence of Origin header, secret redaction, and 8 KiB output truncation.
 *  3. OpsApprovalGate (mcp__* L0/L1/L2, never hardBlocked), OpsToolRegistry.displayName,
 *     OpsAgentEngine.buildCombinedToolsSchema (24-tool MCP cap).
 *  4. WorkspaceNav / ProductExperience / VectorIcon / OpsPageContext for NAV_NOTES=12.
 */
public final class V116McpAndNotesRegressionTest {

    private static final String HTTP_SCHEME = "http" + "://";

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("u39-v116-mcp-").toFile();
        try {
            testMcpServerStoreCrudAndFiltering(tmp);
            testOpenAiToolNameEncodingAndRisk();
            testMcpClientParsingAndLoopbackE2E();
            testApprovalGateRegistryAndSchemaCap(tmp);
            testNotesWorkspaceNavAndContext();
            System.out.println("ALL V116 MCP & NOTES REGRESSION TESTS PASSED");
        } finally {
            deleteRecursively(tmp);
        }
    }

    private static void testMcpServerStoreCrudAndFiltering(File root) throws Exception {
        List<McpServerStore.McpServerProfile> presets = McpServerStore.presets();
        assertEq(3, presets.size(), "3 built-in MCP presets");
        assertEq("openwebui", presets.get(0).id, "preset 0 openwebui");
        assertEq("magpie", presets.get(1).id, "preset 1 magpie");
        assertEq("custom", presets.get(2).id, "preset 2 custom");

        String lanPresetUrl = presets.get(0).url;
        String remotePresetUrl = presets.get(0).remoteUrl;
        assertTrue(lanPresetUrl.endsWith(":18766/mcp"), "openwebui preset LAN url");
        assertTrue(remotePresetUrl.endsWith(":18766/mcp"), "openwebui preset remote url");

        File home = new File(root, "mcp_store_home");
        if (!home.mkdirs()) throw new AssertionError("mkdir failed");
        McpServerStore store = new McpServerStore(home);

        List<McpServerStore.McpToolDef> tools = Arrays.asList(
                new McpServerStore.McpToolDef("openwebui__list_notes", "List notes", null),
                new McpServerStore.McpToolDef("openwebui__get_note", "Get note", null),
                new McpServerStore.McpToolDef("openwebui__create_note", "Create note", null),
                new McpServerStore.McpToolDef("openwebui__delete_note", "Delete note", null),
                new McpServerStore.McpToolDef("openwebui__search_everywhere", "Search all", null),
                new McpServerStore.McpToolDef("openwebui__random_admin_action", "Admin op", null),
                new McpServerStore.McpToolDef("list_knowledge_bases", "List KBs", null)
        );

        McpServerStore.McpServerProfile p = new McpServerStore.McpServerProfile(
                "openwebui",
                "OpenWebUI MCP",
                lanPresetUrl,
                remotePresetUrl,
                true,
                McpServerStore.ToolPreset.CORE_NOTES,
                Arrays.asList("openwebui__list_notes", "openwebui__random_admin_action"),
                tools,
                90
        );
        store.upsert(p);

        // Reload from disk and verify persistence + zero plaintext token fields
        McpServerStore reloaded = new McpServerStore(home);
        assertEq(1, reloaded.list().size(), "reloaded server count");
        McpServerStore.McpServerProfile got = reloaded.get("openwebui");
        assertTrue(got != null, "reloaded server found");
        assertEq(lanPresetUrl, got.url, "lan url persisted");
        assertEq(remotePresetUrl, got.remoteUrl, "remote url persisted");
        assertEq(7, got.cachedTools.size(), "cached tools persisted");
        assertEq(90, got.timeoutSec, "timeoutSec persisted");

        String rawJson = new String(Files.readAllBytes(reloaded.storeFile().toPath()), StandardCharsets.UTF_8);
        assertTrue(!rawJson.contains("bearerToken") && !rawJson.contains("Authorization"),
                "ops_mcp_servers.json must never store plaintext tokens");

        // CORE_NOTES filtering: list_notes, get_note, create_note, search_everywhere, list_knowledge_bases (5 tools)
        List<McpServerStore.McpToolDef> core = McpServerStore.selectActiveTools(got);
        assertEq(5, core.size(), "CORE_NOTES selects 5 allowlisted tools");

        // ALL_READONLY filtering: list_notes, get_note, search_everywhere, list_knowledge_bases (4 tools)
        McpServerStore.McpServerProfile ro = new McpServerStore.McpServerProfile(
                got.id, got.name, got.url, got.remoteUrl, true,
                McpServerStore.ToolPreset.ALL_READONLY, got.customEnabledTools, got.cachedTools, got.timeoutSec);
        List<McpServerStore.McpToolDef> roList = McpServerStore.selectActiveTools(ro);
        assertEq(4, roList.size(), "ALL_READONLY selects 4 L0_READ tools");

        // CUSTOM filtering: 2 explicitly selected tools
        McpServerStore.McpServerProfile custom = new McpServerStore.McpServerProfile(
                got.id, got.name, got.url, got.remoteUrl, true,
                McpServerStore.ToolPreset.CUSTOM, got.customEnabledTools, got.cachedTools, got.timeoutSec);
        List<McpServerStore.McpToolDef> customList = McpServerStore.selectActiveTools(custom);
        assertEq(2, customList.size(), "CUSTOM selects 2 custom tools");

        // Disabled server yields 0 active tools
        McpServerStore.McpServerProfile disabled = got.withEnabled(false);
        assertEq(0, McpServerStore.selectActiveTools(disabled).size(), "disabled server yields 0 tools");

        // LAN vs Away endpoint resolution
        String lanEp = McpServerStore.resolveEffectiveUrl(got, false, false, "", 0);
        String awayEp = McpServerStore.resolveEffectiveUrl(got, true, true, "192.168.31.60", 7897);
        assertEq(lanPresetUrl, lanEp, "LAN uses primary url");
        assertEq(remotePresetUrl, awayEp, "Away uses remoteUrl");

        // setEnabled & remove
        reloaded.setEnabled("openwebui", false);
        assertTrue(!reloaded.get("openwebui").enabled, "setEnabled false persisted");
        assertTrue(reloaded.remove("openwebui"), "remove returns true");
        assertEq(0, reloaded.list().size(), "server removed");
    }

    private static void testOpenAiToolNameEncodingAndRisk() {
        // Short tool name round-trip
        String encShort = McpServerStore.encodeOpenAiToolName("openwebui", "list_notes");
        assertEq("mcp__openwebui__list_notes", encShort, "short encoded name");
        McpServerStore.ToolRef refShort = McpServerStore.decodeOpenAiToolName(encShort);
        assertTrue(refShort != null, "decode short non-null");
        assertEq("openwebui", refShort.serverId, "decode short serverId");
        assertEq("list_notes", refShort.toolName, "decode short toolName");

        // Long (>64 chars) tool name capped <= 64, deterministic hash, and round-trips cleanly
        String veryLongTool = "openwebui__super_long_namespace_operation_for_knowledge_base_fulltext_indexing_v2";
        String encLong1 = McpServerStore.encodeOpenAiToolName("magpie_hub_prod", veryLongTool);
        String encLong2 = McpServerStore.encodeOpenAiToolName("magpie_hub_prod", veryLongTool);
        assertTrue(encLong1.length() <= McpServerStore.MAX_OPENAI_TOOL_NAME_LEN,
                "long encoded length <= 64, got " + encLong1.length());
        assertEq(encLong1, encLong2, "long encoded hash deterministic");
        McpServerStore.ToolRef refLong = McpServerStore.decodeOpenAiToolName(encLong1);
        assertTrue(refLong != null, "decode long non-null");
        assertEq("magpie_hub_prod", refLong.serverId, "decode long serverId");
        assertEq(veryLongTool, refLong.toolName, "decode long toolName");

        // Risk classification (both bare and prefixed)
        assertEq(OpsApprovalGate.RiskLevel.L0_READ, McpServerStore.classifyToolRisk("list_notes"), "list_notes L0");
        assertEq(OpsApprovalGate.RiskLevel.L0_READ, McpServerStore.classifyToolRisk("openwebui__get_note"), "prefixed get_note L0");
        assertEq(OpsApprovalGate.RiskLevel.L0_READ, McpServerStore.classifyToolRisk("search_everywhere"), "search_everywhere L0");
        assertEq(OpsApprovalGate.RiskLevel.L0_READ, McpServerStore.classifyToolRisk("grep_knowledge"), "grep_knowledge L0");
        assertEq(OpsApprovalGate.RiskLevel.L1_CHANGE, McpServerStore.classifyToolRisk("create_note"), "create_note L1");
        assertEq(OpsApprovalGate.RiskLevel.L1_CHANGE, McpServerStore.classifyToolRisk("openwebui__update_note"), "prefixed update_note L1");
        assertEq(OpsApprovalGate.RiskLevel.L1_CHANGE, McpServerStore.classifyToolRisk("add_text_to_knowledge"), "add_text_to_knowledge L1");
        assertEq(OpsApprovalGate.RiskLevel.L1_CHANGE, McpServerStore.classifyToolRisk("unknown_custom_op"), "unknown defaults to L1");
        assertEq(OpsApprovalGate.RiskLevel.L2_HIGH, McpServerStore.classifyToolRisk("delete_note"), "delete_note L2");
        assertEq(OpsApprovalGate.RiskLevel.L2_HIGH, McpServerStore.classifyToolRisk("openwebui__purge_index"), "purge L2");
        assertEq(OpsApprovalGate.RiskLevel.L2_HIGH, McpServerStore.classifyToolRisk("remove_file"), "remove L2");
        assertEq(OpsApprovalGate.RiskLevel.L2_HIGH, McpServerStore.classifyToolRisk("service_control"), "service_control L2");
    }

    private static void testMcpClientParsingAndLoopbackE2E() throws Exception {
        // 1. Direct parseJsonRpcResponse tests (plain JSON + SSE + JSON-RPC error)
        Map<String, Object> plain = McpClient.parseJsonRpcResponse(
                "application/json",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}");
        assertTrue(MiniJson.optObject(plain, "result") != null, "plain JSON parsed");

        String sseBody = "event: message\n"
                + "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n"
                + "event: message\n"
                + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}\n\n"
                + "data: [DONE]\n";
        Map<String, Object> sse = McpClient.parseJsonRpcResponse("text/event-stream; charset=utf-8", sseBody);
        assertTrue(MiniJson.optObject(sse, "result") != null, "SSE result envelope selected");

        boolean threwRpcErr = false;
        try {
            McpClient.parseJsonRpcResponse("application/json",
                    "{\"jsonrpc\":\"2.0\",\"id\":3,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}");
        } catch (IOException expected) {
            threwRpcErr = expected.getMessage().contains("-32601");
        }
        assertTrue(threwRpcErr, "JSON-RPC error throws IOException");

        // 2. Loopback HttpServer E2E
        final AtomicReference<String> lastAccept = new AtomicReference<>("");
        final AtomicReference<String> lastProto = new AtomicReference<>("");
        final AtomicReference<String> lastAuth = new AtomicReference<>("");
        final AtomicReference<String> lastOrigin = new AtomicReference<>(null);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/mcp", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    Headers reqH = ex.getRequestHeaders();
                    lastAccept.set(reqH.getFirst("Accept"));
                    lastProto.set(reqH.getFirst("MCP-Protocol-Version"));
                    lastAuth.set(reqH.getFirst("Authorization"));
                    lastOrigin.set(reqH.getFirst("Origin"));

                    String reqBody = readStream(ex.getRequestBody());
                    Map<String, Object> req = MiniJson.parseObject(reqBody);
                    String method = MiniJson.optString(req, "method", "");
                    Map<String, Object> params = MiniJson.optObject(req, "params");

                    if ("initialize".equals(method)) {
                        ex.getResponseHeaders().set("Content-Type", "application/json");
                        ex.getResponseHeaders().set("Mcp-Session-Id", "sess-test-1");
                        sendString(ex, 200,
                                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\","
                                        + "\"serverInfo\":{\"name\":\"mock-openwebui-mcp\",\"version\":\"1.2.3\"}}}");
                    } else if ("tools/list".equals(method)) {
                        String cursor = params != null ? MiniJson.optString(params, "cursor", "") : "";
                        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                        if (cursor.isEmpty()) {
                            sendString(ex, 200,
                                    "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":["
                                            + "{\"name\":\"list_notes\",\"description\":\"List all notes\",\"inputSchema\":{\"type\":\"object\",\"properties\":{}}}"
                                            + "],\"nextCursor\":\"page2\"}}\n\n");
                        } else {
                            sendString(ex, 200,
                                    "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":["
                                            + "{\"name\":\"get_note\",\"description\":\"Get one note\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"string\"}}}}"
                                            + "]}}\n\n");
                        }
                    } else if ("tools/call".equals(method)) {
                        String toolName = params != null ? MiniJson.optString(params, "name", "") : "";
                        ex.getResponseHeaders().set("Content-Type", "application/json");
                        if ("structured_secret".equals(toolName)) {
                            sendString(ex, 200,
                                    "{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"isError\":false,"
                                            + "\"structuredContent\":{\"note\":\"ok\",\"leak1\":\"sk-1234567890abcdef1234567890\","
                                            + "\"leak2\":\"Bearer topsecretTokenValue12345\"}}}");
                        } else if ("big_output".equals(toolName)) {
                            StringBuilder big = new StringBuilder();
                            for (int i = 0; i < 12000; i++) big.append('A');
                            Map<String, Object> resp = MiniJson.obj(
                                    "jsonrpc", "2.0",
                                    "id", 5,
                                    "result", MiniJson.obj(
                                            "isError", false,
                                            "content", Collections.singletonList(MiniJson.obj("type", "text", "text", big.toString()))
                                    ));
                            sendString(ex, 200, MiniJson.stringify(resp));
                        } else {
                            sendString(ex, 200,
                                    "{\"jsonrpc\":\"2.0\",\"id\":6,\"result\":{\"isError\":true,"
                                            + "\"content\":[{\"type\":\"text\",\"text\":\"note not found\"}]}}");
                        }
                    } else {
                        sendString(ex, 404, "unknown method");
                    }
                }
            });
            server.start();
            String url = HTTP_SCHEME + "127.0.0.1:" + server.getAddress().getPort() + "/mcp";
            McpClient client = new McpClient();

            McpClient.InitResult init = client.initialize(url, "test-bearer-xyz", 30);
            assertEq("2025-06-18", init.protocolVersion, "init protocolVersion");
            assertEq("mock-openwebui-mcp", init.serverName, "init serverName");
            assertEq("1.2.3", init.serverVersion, "init serverVersion");
            assertEq("sess-test-1", init.sessionId, "init sessionId");
            assertTrue(lastAccept.get() != null
                    && lastAccept.get().contains("application/json")
                    && lastAccept.get().contains("text/event-stream"), "Accept header compliant");
            assertEq(McpClient.MCP_PROTOCOL_VERSION, lastProto.get(), "MCP-Protocol-Version header");
            assertEq("Bearer test-bearer-xyz", lastAuth.get(), "Authorization Bearer header");
            assertTrue(lastOrigin.get() == null, "Origin header MUST NOT be sent");

            // Paginated SSE listTools
            List<McpServerStore.McpToolDef> listed = client.listTools(url, "test-bearer-xyz", 30);
            assertEq(2, listed.size(), "paginated SSE listTools count");
            assertEq("list_notes", listed.get(0).name, "tool 0 name");
            assertEq("get_note", listed.get(1).name, "tool 1 name");

            // callTool structuredContent + secret redaction
            McpClient.CallResult rSecret = client.callTool(url, "test-bearer-xyz", "structured_secret", MiniJson.obj(), 30);
            assertTrue(rSecret.ok && !rSecret.isError, "structured_secret ok");
            assertTrue(!rSecret.text.contains("sk-1234567890abcdef1234567890"), "sk- key redacted");
            assertTrue(!rSecret.text.contains("topsecretTokenValue12345"), "Bearer token redacted");

            // callTool 8 KiB truncation
            McpClient.CallResult rBig = client.callTool(url, "test-bearer-xyz", "big_output", MiniJson.obj(), 30);
            assertTrue(rBig.ok, "big_output ok");
            assertTrue(rBig.text.length() <= McpClient.MAX_TOOL_OUTPUT_CHARS + 128,
                    "big_output truncated to ~8KiB, got " + rBig.text.length());

            // callTool isError=true
            McpClient.CallResult rErr = client.callTool(url, "test-bearer-xyz", "missing_note", MiniJson.obj(), 30);
            assertTrue(!rErr.ok && rErr.isError, "isError propagated");
            assertTrue(rErr.text.contains("note not found"), "error text preserved");
        } finally {
            server.stop(0);
        }
    }

    private static void testApprovalGateRegistryAndSchemaCap(File root) throws Exception {
        // OpsApprovalGate for mcp__*
        OpsApprovalGate.Assessment dRead = OpsApprovalGate.classifyTool(
                "mcp__openwebui__list_notes", "local", false, "", "", "");
        assertEq(OpsApprovalGate.RiskLevel.L0_READ, dRead.level, "mcp list_notes L0");
        assertTrue(!dRead.hardBlocked, "mcp L0 not hardBlocked");

        OpsApprovalGate.Assessment dWrite = OpsApprovalGate.classifyTool(
                "mcp__openwebui__create_note", "local", false, "", "", "");
        assertEq(OpsApprovalGate.RiskLevel.L1_CHANGE, dWrite.level, "mcp create_note L1");
        assertTrue(dWrite.allowSessionGrant && !dWrite.hardBlocked, "mcp L1 allows session grant & not hardBlocked");

        OpsApprovalGate.Assessment dDel = OpsApprovalGate.classifyTool(
                "mcp__openwebui__delete_note", "local", false, "", "", "");
        assertEq(OpsApprovalGate.RiskLevel.L2_HIGH, dDel.level, "mcp delete_note L2");
        assertTrue(!dDel.allowSessionGrant && !dDel.hardBlocked, "mcp L2 never session-granted & not hardBlocked");

        // OpsToolRegistry.displayName
        assertEq("MCP · create_note", OpsToolRegistry.displayName("mcp__openwebui__create_note"), "displayName mcp tool");

        // OpsAgentEngine.buildCombinedToolsSchema cap at 24 MCP tools
        File home = new File(root, "mcp_cap_home");
        if (!home.mkdirs()) throw new AssertionError("mkdir cap home failed");
        McpServerStore store = new McpServerStore(home);
        List<McpServerStore.McpToolDef> many1 = new ArrayList<>();
        List<McpServerStore.McpToolDef> many2 = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            many1.add(new McpServerStore.McpToolDef("list_item_" + i, "Read " + i, null));
            many2.add(new McpServerStore.McpToolDef("get_item_" + i, "Get " + i, null));
        }
        store.upsert(new McpServerStore.McpServerProfile(
                "srv1", "Server 1", HTTP_SCHEME + "127.0.0.1:1/mcp", "", true,
                McpServerStore.ToolPreset.ALL_READONLY, null, many1, 60));
        store.upsert(new McpServerStore.McpServerProfile(
                "srv2", "Server 2", HTTP_SCHEME + "127.0.0.1:2/mcp", "", true,
                McpServerStore.ToolPreset.ALL_READONLY, null, many2, 60));

        int baseCount = OpsToolRegistry.buildOpenAiToolsSchema().size();
        List<Object> combined = OpsAgentEngine.buildCombinedToolsSchema(store);
        assertEq(baseCount + McpServerStore.MAX_TOTAL_MCP_TOOLS, combined.size(),
                "combined tools capped at builtin + 24 MCP tools");
    }

    private static void testNotesWorkspaceNavAndContext() {
        assertEq(8, WorkspaceNav.Workspace.values().length, "8 workspaces with NOTES");
        assertEq(22, VectorIcon.iconCount(), "22 wireframe icons with NOTES");
        assertEq(WorkspaceNav.Workspace.NOTES, WorkspaceNav.resolveLegacyIndex(12).workspace, "index 12 -> NOTES");
        assertEq(WorkspaceNav.Workspace.NOTES, WorkspaceNav.resolveLegacy("notes").workspace, "notes -> NOTES");
        assertEq(WorkspaceNav.Workspace.NOTES, WorkspaceNav.resolveLegacy("openwebui").workspace, "openwebui -> NOTES");
        assertEq(WorkspaceNav.Workspace.NOTES, WorkspaceNav.resolveLegacy("kb").workspace, "kb -> NOTES");
        assertTrue(ProductExperience.isNavVisible(12, ProductExperience.UiMode.BASIC), "NAV_NOTES visible in BASIC");
        assertTrue(ProductExperience.isNavVisible(12, ProductExperience.UiMode.PRO), "NAV_NOTES visible in PRO");

        List<String> notesPrompts = OpsPageContext.quickPromptsFor("NOTES", "知识笔记", "", "local");
        assertEq(3, notesPrompts.size(), "NOTES quick prompts count");
        assertTrue(notesPrompts.get(0).contains("笔记") || notesPrompts.get(0).contains("知识"), "NOTES prompt relevant");

        List<String> labPrompts = OpsPageContext.quickPromptsFor("LAB", "测试场", "", "local");
        boolean hasNotePrompt = false;
        for (String s : labPrompts) {
            if (s.contains("OpenWebUI") || s.contains("笔记")) hasNotePrompt = true;
        }
        assertTrue(hasNotePrompt, "LAB quick prompts include OpenWebUI note linkage");
    }

    private static String readStream(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = is.read(buf)) >= 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void sendString(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERT FAILED: " + msg);
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("ASSERT EQ FAILED (" + msg + "): expected=<" + expected + "> actual=<" + actual + ">");
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursively(c);
        }
        f.delete();
    }
}
