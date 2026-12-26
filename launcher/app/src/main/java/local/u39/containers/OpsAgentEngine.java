package local.u39.containers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * v10.0.0 Pure-Java Multi-Step Ops Agent ReAct Engine.
 * - Orchestrates OpenAI streaming SSE tool-calling loop with bounded steps,
 *   cancel support, strict L0/L1/L2 approval latch, and audit callback.
 * - Keeps bounded conversation history across turns inside the floating window.
 */
final class OpsAgentEngine {
    static final int MAX_HISTORY_MESSAGES = 36;

    interface AuditSink {
        void record(String nodeId, String toolName, String riskLabel, String decision, String summary);
    }

    interface TurnListener {
        void onTurnStart(String userText);
        void onAssistantDelta(String delta);
        void onReasoningDelta(String delta);
        void onToolPlanned(String callId, String toolName, String argsSummary, OpsApprovalGate.Assessment assessment);
        void onApprovalNeeded(String callId,
                              String toolName,
                              String targetLabel,
                              String detail,
                              OpsApprovalGate.Assessment assessment,
                              Consumer<OpsApprovalGate.Decision> responder);
        void onToolFinished(String callId, String toolName, boolean ok, String outputPreview);
        void onTurnComplete(String finalAssistantText, int stepsUsed);
        void onTurnError(String errorMessage);
    }

    private final OpsLlmClient llmClient;
    private final OpsToolRegistry toolRegistry;
    private final OpsApprovalGate approvalGate;
    private final AuditSink auditSink;
    private volatile McpServerStore mcpServerStore;
    private volatile McpClient mcpClient;
    private volatile McpServerStore.TokenVault mcpTokenVault;

    private final List<OpsLlmClient.LlmMessage> history = new ArrayList<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private volatile CountDownLatch activeApprovalLatch;
    private volatile OpsApprovalGate.Decision[] activeApprovalHolder;

    OpsAgentEngine(OpsLlmClient llmClient, OpsToolRegistry toolRegistry, OpsApprovalGate approvalGate, AuditSink auditSink) {
        this.llmClient = llmClient == null ? new OpsLlmClient() : llmClient;
        this.toolRegistry = toolRegistry;
        this.approvalGate = approvalGate == null ? new OpsApprovalGate() : approvalGate;
        this.auditSink = auditSink;
    }

    void attachMcp(McpServerStore store, McpClient client, McpServerStore.TokenVault tokenVault) {
        this.mcpServerStore = store;
        this.mcpClient = client != null ? client : new McpClient();
        this.mcpTokenVault = tokenVault;
    }

    McpServerStore mcpServerStore() {
        return mcpServerStore;
    }

    McpClient mcpClient() {
        return mcpClient != null ? mcpClient : new McpClient();
    }

    OpsApprovalGate approvalGate() {
        return approvalGate;
    }

    boolean isRunning() {
        return running.get();
    }

    synchronized void clearConversation() {
        history.clear();
        approvalGate.clearSessionGrants();
    }

    synchronized List<OpsLlmClient.LlmMessage> snapshotHistory() {
        return new ArrayList<>(history);
    }

    synchronized void restoreHistory(List<OpsLlmClient.LlmMessage> msgs) {
        history.clear();
        approvalGate.clearSessionGrants();
        if (msgs != null) {
            history.addAll(msgs);
            trimHistoryLocked();
        }
    }

    void cancel() {
        cancelFlag.set(true);
        CountDownLatch latch = activeApprovalLatch;
        OpsApprovalGate.Decision[] holder = activeApprovalHolder;
        if (holder != null) holder[0] = OpsApprovalGate.Decision.DENY;
        if (latch != null) latch.countDown();
    }

    void runTurn(OpsAgentConfigStore.Config cfg,
                 String apiKey,
                 String userPrompt,
                 OpsPageContext pageCtx,
                 TurnListener listener) {
        runTurn(cfg, apiKey, userPrompt, pageCtx, null, listener);
    }

    void runTurn(OpsAgentConfigStore.Config cfg,
                 String apiKey,
                 String userPrompt,
                 OpsPageContext pageCtx,
                 String skillAddon,
                 TurnListener listener) {
        if (userPrompt == null || userPrompt.trim().isEmpty()) {
            if (listener != null) listener.onTurnError("请输入问题或运维指令");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            if (listener != null) listener.onTurnError("当前已有正在进行的任务，请等待完成或点击停止");
            return;
        }
        cancelFlag.set(false);
        final String prompt = userPrompt.trim();
        if (listener != null) listener.onTurnStart(prompt);

        try {
            synchronized (this) {
                history.add(OpsLlmClient.LlmMessage.user(prompt));
                trimHistoryLocked();
            }

            String systemPrompt = buildSystemPrompt(cfg, pageCtx, skillAddon, mcpServerStore);
            List<Object> toolsSchema = buildCombinedToolsSchema(mcpServerStore);
            int maxSteps = cfg != null ? Math.max(1, Math.min(12, cfg.maxSteps)) : 8;
            StringBuilder finalText = new StringBuilder();
            int stepsUsed = 0;

            for (int step = 0; step < maxSteps; step++) {
                if (cancelFlag.get()) {
                    if (listener != null) listener.onTurnError("已停止当前任务");
                    return;
                }
                stepsUsed = step + 1;

                List<OpsLlmClient.LlmMessage> reqMsgs = new ArrayList<>();
                reqMsgs.add(OpsLlmClient.LlmMessage.system(systemPrompt));
                synchronized (this) {
                    reqMsgs.addAll(history);
                }

                String effectiveUrl = resolveTurnBaseUrl(cfg);
                OpsLlmClient.StreamResponse resp = llmClient.chatStream(
                        effectiveUrl,
                        apiKey,
                        cfg.model,
                        cfg.temperature,
                        reqMsgs,
                        toolsSchema,
                        new OpsLlmClient.StreamListener() {
                            @Override public void onTextDelta(String delta) {
                                if (listener != null) listener.onAssistantDelta(delta);
                            }
                            @Override public void onReasoningDelta(String delta) {
                                if (listener != null) listener.onReasoningDelta(delta);
                            }
                            @Override public void onToolCallStart(String name) { }
                        },
                        cancelFlag);

                if (cancelFlag.get()) {
                    if (listener != null) listener.onTurnError("已停止当前任务");
                    return;
                }

                if (!resp.content.isEmpty()) {
                    if (finalText.length() > 0) finalText.append("\n");
                    finalText.append(resp.content);
                }

                synchronized (this) {
                    history.add(OpsLlmClient.LlmMessage.assistant(resp.content, resp.toolCalls));
                }

                if (resp.toolCalls.isEmpty()) {
                    if (listener != null) listener.onTurnComplete(finalText.toString(), stepsUsed);
                    return;
                }

                for (OpsLlmClient.ToolCall tc : resp.toolCalls) {
                    if (cancelFlag.get()) {
                        if (listener != null) listener.onTurnError("已停止当前任务");
                        return;
                    }
                    Map<String, Object> args;
                    try {
                        args = MiniJson.parseObject(tc.argumentsJson);
                    } catch (Exception ex) {
                        args = new LinkedHashMap<>();
                    }

                    boolean isMcpTool = tc.name.startsWith("mcp__");
                    String targetId;
                    String targetLabel;
                    boolean remote = false;
                    String pathArg = MiniJson.optString(args, "path", "");
                    String actionArg = MiniJson.optString(args, "action", "");
                    String shellArg = MiniJson.optString(args, "command", "");
                    if (isMcpTool) {
                        McpServerStore.ToolRef ref = McpServerStore.decodeOpenAiToolName(tc.name);
                        String srvId = ref != null ? ref.serverId : "mcp";
                        McpServerStore st = mcpServerStore;
                        McpServerStore.McpServerProfile prof = st != null ? st.get(srvId) : null;
                        targetId = "mcp:" + srvId;
                        targetLabel = prof != null ? prof.name : ("MCP:" + srvId);
                    } else {
                        Arm64BuildWorkflow.BuildNode node = toolRegistry.resolveNode(MiniJson.optString(args, "nodeId", "active"));
                        targetId = node != null ? node.id : MiniJson.optString(args, "nodeId", "unknown");
                        targetLabel = node != null ? node.name : targetId;
                        remote = node != null && ClusterContext.isRemote(node);
                    }
                    String argsSummary = compactArgsSummary(tc.name, targetLabel, args);

                    OpsApprovalGate.Assessment assess = OpsApprovalGate.classifyTool(
                            tc.name, targetId, remote, pathArg, actionArg, shellArg);
                    if (listener != null) listener.onToolPlanned(tc.id, tc.name, argsSummary, assess);

                    if (assess.hardBlocked) {
                        String denied = "安全策略硬拦截: " + assess.reason;
                        recordAudit(targetId, tc.name, assess.level.label, "BLOCKED", argsSummary);
                        if (listener != null) listener.onToolFinished(tc.id, tc.name, false, denied);
                        synchronized (this) {
                            history.add(OpsLlmClient.LlmMessage.toolResult(tc.id, tc.name, denied));
                        }
                        continue;
                    }

                    if (approvalGate.requiresPrompt(cfg.policyMode, assess)) {
                        OpsApprovalGate.Decision decision = awaitApproval(
                                tc.id, tc.name, targetLabel, argsSummary, assess, listener);
                        approvalGate.recordDecision(assess, decision);
                        if (decision == OpsApprovalGate.Decision.DENY) {
                            String denied = "用户已拒绝执行该操作 (" + tc.name + ")";
                            recordAudit(targetId, tc.name, assess.level.label, "DENY", argsSummary);
                            if (listener != null) listener.onToolFinished(tc.id, tc.name, false, denied);
                            synchronized (this) {
                                history.add(OpsLlmClient.LlmMessage.toolResult(tc.id, tc.name, denied));
                            }
                            continue;
                        }
                        recordAudit(targetId, tc.name, assess.level.label,
                                decision == OpsApprovalGate.Decision.ALLOW_SESSION ? "ALLOW_SESSION" : "ALLOW_ONCE",
                                argsSummary);
                    } else {
                        recordAudit(targetId, tc.name, assess.level.label, "AUTO", argsSummary);
                    }

                    OpsToolRegistry.ToolExecResult result = isMcpTool
                            ? executeMcpTool(tc.name, args)
                            : toolRegistry.execute(tc.name, args);
                    if (listener != null) listener.onToolFinished(tc.id, tc.name, result.ok, result.output);
                    synchronized (this) {
                        history.add(OpsLlmClient.LlmMessage.toolResult(tc.id, tc.name, result.output));
                    }
                }
            }

            if (listener != null) {
                listener.onTurnComplete(
                        finalText.length() > 0
                                ? (finalText.toString() + "\n\n（已达到单回合最大步数上限 " + maxSteps + " 步，如需继续请回复“继续”。）")
                                : ("已达到单回合最大步数上限 " + maxSteps + " 步。"),
                        stepsUsed);
            }
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            if (listener != null) listener.onTurnError(OpsPageContext.redactSecrets(msg));
        } finally {
            activeApprovalLatch = null;
            activeApprovalHolder = null;
            running.set(false);
        }
    }

    private OpsApprovalGate.Decision awaitApproval(String callId,
                                                   String toolName,
                                                   String targetLabel,
                                                   String detail,
                                                   OpsApprovalGate.Assessment assess,
                                                   TurnListener listener) throws InterruptedException {
        if (listener == null) return OpsApprovalGate.Decision.DENY;
        CountDownLatch latch = new CountDownLatch(1);
        OpsApprovalGate.Decision[] holder = {OpsApprovalGate.Decision.DENY};
        activeApprovalLatch = latch;
        activeApprovalHolder = holder;
        listener.onApprovalNeeded(callId, toolName, targetLabel, detail, assess, decision -> {
            holder[0] = decision == null ? OpsApprovalGate.Decision.DENY : decision;
            latch.countDown();
        });
        while (!latch.await(250, TimeUnit.MILLISECONDS)) {
            if (cancelFlag.get()) return OpsApprovalGate.Decision.DENY;
        }
        return holder[0];
    }

    private void recordAudit(String nodeId, String tool, String risk, String decision, String summary) {
        if (auditSink != null) {
            try { auditSink.record(nodeId, tool, risk, decision, summary); } catch (Throwable ignored) { }
        }
    }

    private void trimHistoryLocked() {
        while (history.size() > MAX_HISTORY_MESSAGES) {
            history.remove(0);
        }
        // Keep history starting at a user message so tool_call pairs stay valid
        while (!history.isEmpty() && !"user".equals(history.get(0).role)) {
            history.remove(0);
        }
    }

    private static String resolveTurnBaseUrl(OpsAgentConfigStore.Config cfg) {
        if (cfg == null) return "";
        boolean isAway = false;
        try {
            isAway = HomeGatewayManager.shared().presence() == HomeGatewayManager.Presence.AWAY;
        } catch (Throwable ignored) { }
        return cfg.effectiveBaseUrl(isAway);
    }

    static List<Object> buildCombinedToolsSchema(McpServerStore store) {
        List<Object> tools = new ArrayList<>(OpsToolRegistry.buildOpenAiToolsSchema());
        if (store == null) return tools;
        int mcpAdded = 0;
        for (McpServerStore.McpServerProfile srv : store.list()) {
            if (srv == null || !srv.enabled) continue;
            int remaining = McpServerStore.MAX_TOTAL_MCP_TOOLS - mcpAdded;
            if (remaining <= 0) break;
            List<McpServerStore.McpToolDef> active = McpServerStore.selectActiveTools(
                    srv, Math.min(McpServerStore.DEFAULT_MAX_TOOLS_PER_SERVER, remaining));
            for (McpServerStore.McpToolDef td : active) {
                String fnName = McpServerStore.encodeOpenAiToolName(srv.id, td.name);
                String desc = "[MCP:" + srv.name + "] " + (td.description.isEmpty() ? td.name : td.description);
                Map<String, Object> params = td.inputSchema;
                if (params == null || params.isEmpty()) {
                    params = MiniJson.obj("type", "object", "properties", MiniJson.obj());
                }
                tools.add(MiniJson.obj("type", "function", "function",
                        MiniJson.obj("name", fnName, "description", desc, "parameters", params)));
                if (++mcpAdded >= McpServerStore.MAX_TOTAL_MCP_TOOLS) break;
            }
        }
        return tools;
    }

    private OpsToolRegistry.ToolExecResult executeMcpTool(String fnName, Map<String, Object> args) {
        McpServerStore store = this.mcpServerStore;
        if (store == null) {
            return new OpsToolRegistry.ToolExecResult(false, "MCP 客户端尚未配置");
        }
        McpServerStore.ToolRef ref = McpServerStore.decodeOpenAiToolName(fnName);
        if (ref == null || ref.serverId.isEmpty() || ref.toolName.isEmpty()) {
            return new OpsToolRegistry.ToolExecResult(false, "无效的 MCP 工具名: " + fnName);
        }
        McpServerStore.McpServerProfile srv = store.get(ref.serverId);
        if (srv == null || !srv.enabled) {
            return new OpsToolRegistry.ToolExecResult(false, "MCP 服务器不存在或未启用: " + ref.serverId);
        }
        boolean isAway = false;
        boolean gwActive = false;
        String gwLanIp = "";
        int httpPort = 0;
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            isAway = hgm.presence() == HomeGatewayManager.Presence.AWAY;
            gwActive = hgm.isRunning();
            gwLanIp = hgm.config().gatewayLanIp;
            httpPort = hgm.activeHttpProxyPort();
        } catch (Throwable ignored) { }
        String endpoint = McpServerStore.resolveEffectiveUrl(srv, isAway, gwActive, gwLanIp, httpPort);
        if (endpoint.isEmpty()) {
            return new OpsToolRegistry.ToolExecResult(false, "MCP 服务器未配置有效地址: " + srv.name);
        }
        String token = (mcpTokenVault != null) ? mcpTokenVault.getToken(srv.id) : "";
        try {
            McpClient client = this.mcpClient != null ? this.mcpClient : new McpClient();
            McpClient.CallResult res = client.callTool(endpoint, token, ref.toolName, args, srv.timeoutSec);
            String header = "[MCP: " + srv.name + " / " + ref.toolName + "]\n";
            return new OpsToolRegistry.ToolExecResult(res.ok, header + res.text);
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            return new OpsToolRegistry.ToolExecResult(false,
                    "[MCP: " + srv.name + " / " + ref.toolName + "] 调用失败: " + OpsPageContext.redactSecrets(msg));
        }
    }

    private static String buildSystemPrompt(OpsAgentConfigStore.Config cfg, OpsPageContext ctx, String skillAddon, McpServerStore mcpStore) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是「小 A」（U39 Linux 集群运维助手，设计灵感源自 Alma），运行在用户的 Android 平板控制台内部。\n");
        sb.append("你的职责：基于当前页面上下文与真实工具调用，诊断并维护【平板本机 UML (local-uml)】以及已纳管的【内网/公网远端 Linux 服务器】。\n");
        sb.append("严格规则：\n");
        sb.append("1. 绝不混淆目标：每个工具结果首行会标注 `[目标: <name> (id=<id>, <类型>)]`；`local-uml` 才是平板本机虚拟机，其余均为远端 SSH 主机。\n");
        sb.append("2. 绝不误报失联：若 `cluster_status` 显示节点为「未探活」，说明本轮尚未检测，禁止说它失联，必须先调用 `probe_cluster` 实时探测！\n");
        sb.append("3. 做变更（重启容器/服务、写配置、执行写命令）前先查清根因，简洁说明影响面。\n");
        sb.append("4. 输出格式：使用清晰的中文 Markdown（`##` 标题、简洁表格、列表和带语言标记的代码块 ```bash），结论先行、避免冗长套话。\n");
        sb.append("5. 严禁尝试读取或索要密码、私钥、API Key。\n");
        if (mcpStore != null) {
            List<String> mounted = new ArrayList<>();
            for (McpServerStore.McpServerProfile srv : mcpStore.list()) {
                if (srv == null || !srv.enabled) continue;
                List<McpServerStore.McpToolDef> active = McpServerStore.selectActiveTools(srv);
                if (!active.isEmpty()) {
                    mounted.add(srv.name + "(" + active.size() + "个工具)");
                }
            }
            if (!mounted.isEmpty()) {
                sb.append("6. 已挂载外部 MCP 服务器：").append(String.join("、", mounted))
                        .append("。可通过 `mcp__*` 工具直接检索/读取/新建/更新 OpenWebUI 笔记与知识库，实现排错记录一键沉淀。\n");
            }
        }
        if (skillAddon != null && !skillAddon.trim().isEmpty()) {
            sb.append('\n').append(skillAddon.trim()).append('\n');
        }
        if (cfg != null && cfg.attachPageContext && ctx != null) {
            sb.append('\n').append(ctx.toPromptBlock());
        }
        return sb.toString();
    }

    private static String compactArgsSummary(String tool, String targetLabel, Map<String, Object> args) {
        StringBuilder sb = new StringBuilder(targetLabel);
        if (args.containsKey("container")) sb.append(" · ").append(MiniJson.optString(args, "container", ""));
        if (args.containsKey("unit")) sb.append(" · ").append(MiniJson.optString(args, "unit", ""));
        if (args.containsKey("action")) sb.append(" · ").append(MiniJson.optString(args, "action", ""));
        if (args.containsKey("path")) sb.append(" · ").append(MiniJson.optString(args, "path", ""));
        if (args.containsKey("command")) sb.append(" · ").append(MiniJson.optString(args, "command", ""));
        if (args.containsKey("title")) sb.append(" · ").append(MiniJson.optString(args, "title", ""));
        if (args.containsKey("query")) sb.append(" · ").append(MiniJson.optString(args, "query", ""));
        if (args.containsKey("content")) sb.append(" (").append(MiniJson.optString(args, "content", "").length()).append(" chars)");
        return sb.toString();
    }
}
