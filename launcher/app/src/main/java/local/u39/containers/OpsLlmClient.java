package local.u39.containers;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v10.0.0 Pure-Java OpenAI-Compatible Chat Completions Streaming SSE Client.
 * - Zero external/Android dependencies (JDK HttpURLConnection + MiniJson).
 * - Supports SSE streaming delta.content, delta.reasoning_content, and chunked delta.tool_calls
 *   assembly by index, plus non-streaming JSON fallback.
 * - Uses Proxy.NO_PROXY for local/LAN endpoints (Ollama/vLLM).
 */
final class OpsLlmClient {

    static final class ToolCall {
        final String id;
        final String name;
        final String argumentsJson;

        ToolCall(String id, String name, String argumentsJson) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.argumentsJson = (argumentsJson == null || argumentsJson.trim().isEmpty()) ? "{}" : argumentsJson;
        }
    }

    static final class LlmMessage {
        final String role; // system | user | assistant | tool
        final String content;
        final List<ToolCall> toolCalls;
        final String toolCallId;
        final String toolName;

        LlmMessage(String role, String content, List<ToolCall> toolCalls, String toolCallId, String toolName) {
            this.role = role == null ? "user" : role;
            this.content = content == null ? "" : content;
            this.toolCalls = toolCalls == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(toolCalls));
            this.toolCallId = toolCallId == null ? "" : toolCallId;
            this.toolName = toolName == null ? "" : toolName;
        }

        static LlmMessage system(String content) { return new LlmMessage("system", content, null, null, null); }
        static LlmMessage user(String content) { return new LlmMessage("user", content, null, null, null); }
        static LlmMessage assistant(String content, List<ToolCall> calls) { return new LlmMessage("assistant", content, calls, null, null); }
        static LlmMessage toolResult(String callId, String name, String content) { return new LlmMessage("tool", content, null, callId, name); }

        Map<String, Object> toMap() {
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("role", role);
            if ("tool".equals(role)) {
                obj.put("tool_call_id", toolCallId);
                if (!toolName.isEmpty()) obj.put("name", toolName);
                obj.put("content", content);
            } else if ("assistant".equals(role) && !toolCalls.isEmpty()) {
                obj.put("content", content.isEmpty() ? null : content);
                List<Object> arr = new ArrayList<>();
                for (ToolCall tc : toolCalls) {
                    Map<String, Object> fn = MiniJson.obj("name", tc.name, "arguments", tc.argumentsJson);
                    arr.add(MiniJson.obj("id", tc.id, "type", "function", "function", fn));
                }
                obj.put("tool_calls", arr);
            } else {
                obj.put("content", content);
            }
            return obj;
        }
    }

    static final class StreamResponse {
        final String content;
        final String reasoning;
        final List<ToolCall> toolCalls;
        final String finishReason;
        final int promptTokens;
        final int completionTokens;

        StreamResponse(String content, String reasoning, List<ToolCall> toolCalls,
                       String finishReason, int promptTokens, int completionTokens) {
            this.content = content == null ? "" : content;
            this.reasoning = reasoning == null ? "" : reasoning;
            this.toolCalls = toolCalls == null ? Collections.emptyList() : Collections.unmodifiableList(toolCalls);
            this.finishReason = finishReason == null ? "" : finishReason;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
        }
    }

    interface StreamListener {
        void onTextDelta(String delta);
        void onReasoningDelta(String delta);
        void onToolCallStart(String name);
    }

    private static final class PartialCall {
        String id = "";
        String name = "";
        boolean announced = false;
        final StringBuilder args = new StringBuilder();
    }

    private static boolean shouldUseHomeGatewayProxy(String endpoint) {
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            return hgm.shouldProxyXiaoA(endpoint)
                    && (hgm.activeHttpProxyPort() > 0 || hgm.activeSocks5Port() > 0);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static HttpURLConnection openSmartConnection(URL url, String endpoint, boolean viaHomeGw) throws IOException {
        if (viaHomeGw) {
            try {
                HomeGatewayManager hgm = HomeGatewayManager.shared();
                // Direct EasyTier virtual IP endpoints (e.g. 10.144.144.13:3425) bypass Mint Mihomo's
                // wlo1 outbound binding when routed through the local EasyTier SOCKS5 listener.
                int socksPort = hgm.activeSocks5Port();
                if (socksPort > 0 && hgm.isRunning()
                        && HomeGatewayStore.isIpLiteral(url.getHost())
                        && HomeGatewayStore.isSameIpv4Slash24(url.getHost(), hgm.config().gatewayEtIp)) {
                    return (HttpURLConnection) url.openConnection(
                            new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", socksPort)));
                }
                int port = hgm.activeHttpProxyPort();
                if (port > 0) {
                    return (HttpURLConnection) url.openConnection(
                            new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port)));
                }
            } catch (Throwable ignored) { }
        }
        boolean isLocal = ClusterStateStore.classifyHost(url.getHost()) != ClusterStateStore.NetworkScope.PUBLIC;
        return (HttpURLConnection) (isLocal
                ? url.openConnection(Proxy.NO_PROXY)
                : url.openConnection());
    }

    List<String> fetchModels(String baseUrl, String apiKey) throws IOException {
        String endpoint = OpsAgentConfigStore.normalizeModelsUrl(baseUrl);
        URL url = new URL(endpoint);
        boolean viaHomeGw = shouldUseHomeGatewayProxy(endpoint);
        HttpURLConnection conn = openSmartConnection(url, endpoint, viaHomeGw);
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Connection", "close");
        conn.setRequestProperty("User-Agent", "U39-OpsAgent/10.0");
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
        }
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            String errText = readAllSafe(conn.getErrorStream());
            String safeErr = OpsPageContext.redactSecrets(errText);
            if (safeErr.length() > 360) safeErr = safeErr.substring(0, 360) + "…";
            conn.disconnect();
            String hint = (code == 502 && viaHomeGw) ? "（经回家代理，请检查家中目标服务或节点连通性）" : "";
            throw new IOException("获取模型失败 HTTP " + code + hint + (safeErr.isEmpty() ? "" : (": " + safeErr)));
        }
        String jsonText;
        try (InputStream is = conn.getInputStream()) {
            jsonText = readAllSafe(is);
        } finally {
            conn.disconnect();
        }
        return parseModelsResponse(jsonText);
    }

    @SuppressWarnings("unchecked")
    static List<String> parseModelsResponse(String jsonText) throws IOException {
        Object parsed;
        try {
            parsed = MiniJson.parse(jsonText);
        } catch (Exception ex) {
            throw new IOException("无法解析模型列表 JSON: " + OpsPageContext.redactSecrets(jsonText));
        }
        List<Object> arr = null;
        if (parsed instanceof Map) {
            Map<String, Object> root = (Map<String, Object>) parsed;
            arr = MiniJson.optArray(root, "data");
            if (arr == null) arr = MiniJson.optArray(root, "models");
        } else if (parsed instanceof List) {
            arr = (List<Object>) parsed;
        }
        Set<String> ids = new LinkedHashSet<>();
        if (arr != null) {
            for (Object item : arr) {
                if (item instanceof String) {
                    String s = ((String) item).trim();
                    if (!s.isEmpty()) ids.add(s);
                } else if (item instanceof Map) {
                    Map<String, Object> m = (Map<String, Object>) item;
                    String id = MiniJson.optString(m, "id", "").trim();
                    if (id.isEmpty()) id = MiniJson.optString(m, "name", "").trim();
                    if (id.isEmpty()) id = MiniJson.optString(m, "model", "").trim();
                    if (!id.isEmpty()) ids.add(id);
                }
            }
        }
        List<String> sorted = new ArrayList<>(ids);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return sorted;
    }

    StreamResponse chatStream(String baseUrl,
                              String apiKey,
                              String model,
                              double temperature,
                              List<LlmMessage> messages,
                              List<Object> toolsSchema,
                              StreamListener listener,
                              AtomicBoolean cancelFlag) throws IOException {
        String endpoint = OpsAgentConfigStore.normalizeChatCompletionsUrl(baseUrl);
        if (model == null || model.trim().isEmpty()) {
            throw new IOException("模型名称不能为空");
        }
        URL url = new URL(endpoint);
        boolean viaHomeGw = shouldUseHomeGatewayProxy(endpoint);
        HttpURLConnection conn = openSmartConnection(url, endpoint, viaHomeGw);
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(90_000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "text/event-stream, application/json");
        conn.setRequestProperty("Connection", "close");
        conn.setRequestProperty("User-Agent", "U39-OpsAgent/10.0");
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
        }

        List<Object> msgsArr = new ArrayList<>();
        for (LlmMessage m : messages) msgsArr.add(m.toMap());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model.trim());
        body.put("temperature", temperature);
        body.put("stream", true);
        body.put("messages", msgsArr);
        if (toolsSchema != null && !toolsSchema.isEmpty()) {
            body.put("tools", toolsSchema);
            body.put("tool_choice", "auto");
        }

        byte[] payload = MiniJson.stringify(body).getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
            os.flush();
        }

        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            String errText = readAllSafe(conn.getErrorStream());
            String safeErr = OpsPageContext.redactSecrets(errText);
            if (safeErr.length() > 400) safeErr = safeErr.substring(0, 400) + "…";
            conn.disconnect();
            String hint = (code == 502 && viaHomeGw) ? "（经回家代理，请检查家中目标服务或节点连通性）" : "";
            throw new IOException("LLM API HTTP " + code + hint + (safeErr.isEmpty() ? "" : (": " + safeErr)));
        }

        String contentType = conn.getContentType();
        boolean isSse = contentType != null && contentType.toLowerCase().contains("text/event-stream");
        try (InputStream is = conn.getInputStream()) {
            if (!isSse) {
                String jsonText = readAllSafe(is);
                return parseNonStreamingJson(jsonText, listener);
            }
            return parseSseStream(is, listener, cancelFlag);
        } finally {
            conn.disconnect();
        }
    }

    @SuppressWarnings("unchecked")
    private static StreamResponse parseSseStream(InputStream is,
                                                 StreamListener listener,
                                                 AtomicBoolean cancelFlag) throws IOException {
        StringBuilder contentBuf = new StringBuilder();
        StringBuilder reasoningBuf = new StringBuilder();
        Map<Integer, PartialCall> partials = new TreeMap<>();
        String finishReason = "";
        int promptTokens = 0;
        int completionTokens = 0;

        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new IOException("已取消生成");
                }
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty()) continue;
                if ("[DONE]".equals(data)) break;
                Map<String, Object> chunk;
                try {
                    chunk = MiniJson.parseObject(data);
                } catch (Exception ignored) {
                    continue;
                }
                Map<String, Object> usage = MiniJson.optObject(chunk, "usage");
                if (usage != null) {
                    promptTokens = MiniJson.optInt(usage, "prompt_tokens", promptTokens);
                    completionTokens = MiniJson.optInt(usage, "completion_tokens", completionTokens);
                }
                List<Object> choices = MiniJson.optArray(chunk, "choices");
                if (choices == null || choices.isEmpty() || !(choices.get(0) instanceof Map)) continue;
                Map<String, Object> c0 = (Map<String, Object>) choices.get(0);
                String fr = MiniJson.optString(c0, "finish_reason", "");
                if (!fr.isEmpty()) finishReason = fr;

                Map<String, Object> delta = MiniJson.optObject(c0, "delta");
                if (delta == null) continue;
                String rDelta = MiniJson.optString(delta, "reasoning_content", "");
                if (!rDelta.isEmpty()) {
                    reasoningBuf.append(rDelta);
                    if (listener != null) listener.onReasoningDelta(rDelta);
                }
                String tDelta = MiniJson.optString(delta, "content", "");
                if (!tDelta.isEmpty()) {
                    contentBuf.append(tDelta);
                    if (listener != null) listener.onTextDelta(tDelta);
                }
                List<Object> tcArr = MiniJson.optArray(delta, "tool_calls");
                if (tcArr != null) {
                    for (int i = 0; i < tcArr.size(); i++) {
                        Object rawItem = tcArr.get(i);
                        if (!(rawItem instanceof Map)) continue;
                        Map<String, Object> item = (Map<String, Object>) rawItem;
                        int idx = MiniJson.optInt(item, "index", i);
                        PartialCall pc = partials.computeIfAbsent(idx, k -> new PartialCall());
                        String id = MiniJson.optString(item, "id", "");
                        if (!id.isEmpty()) pc.id = id;
                        Map<String, Object> fn = MiniJson.optObject(item, "function");
                        if (fn != null) {
                            String name = MiniJson.optString(fn, "name", "");
                            if (!name.isEmpty()) {
                                pc.name += name;
                                if (!pc.announced && listener != null) {
                                    pc.announced = true;
                                    listener.onToolCallStart(pc.name);
                                }
                            }
                            String args = MiniJson.optString(fn, "arguments", "");
                            if (!args.isEmpty()) pc.args.append(args);
                        }
                    }
                }
            }
        }

        List<ToolCall> calls = new ArrayList<>();
        for (Map.Entry<Integer, PartialCall> e : partials.entrySet()) {
            PartialCall pc = e.getValue();
            if (pc.name.trim().isEmpty()) continue;
            String id = pc.id.trim().isEmpty() ? ("call_" + e.getKey()) : pc.id.trim();
            calls.add(new ToolCall(id, pc.name.trim(), pc.args.toString()));
        }
        return new StreamResponse(contentBuf.toString(), reasoningBuf.toString(), calls,
                finishReason, promptTokens, completionTokens);
    }

    @SuppressWarnings("unchecked")
    private static StreamResponse parseNonStreamingJson(String jsonText, StreamListener listener) throws IOException {
        Map<String, Object> root;
        try {
            root = MiniJson.parseObject(jsonText);
        } catch (Exception ex) {
            throw new IOException("无法解析 LLM 响应: " + OpsPageContext.redactSecrets(jsonText));
        }
        Map<String, Object> usage = MiniJson.optObject(root, "usage");
        int pt = usage != null ? MiniJson.optInt(usage, "prompt_tokens", 0) : 0;
        int ct = usage != null ? MiniJson.optInt(usage, "completion_tokens", 0) : 0;
        List<Object> choices = MiniJson.optArray(root, "choices");
        if (choices == null || choices.isEmpty() || !(choices.get(0) instanceof Map)) {
            return new StreamResponse("", "", Collections.emptyList(), "", pt, ct);
        }
        Map<String, Object> c0 = (Map<String, Object>) choices.get(0);
        String fr = MiniJson.optString(c0, "finish_reason", "");
        Map<String, Object> msg = MiniJson.optObject(c0, "message");
        String content = msg != null ? MiniJson.optString(msg, "content", "") : "";
        String reasoning = msg != null ? MiniJson.optString(msg, "reasoning_content", "") : "";
        if (!reasoning.isEmpty() && listener != null) listener.onReasoningDelta(reasoning);
        if (!content.isEmpty() && listener != null) listener.onTextDelta(content);
        List<ToolCall> calls = new ArrayList<>();
        if (msg != null) {
            List<Object> tcArr = MiniJson.optArray(msg, "tool_calls");
            if (tcArr != null) {
                for (int i = 0; i < tcArr.size(); i++) {
                    Object rawItem = tcArr.get(i);
                    if (!(rawItem instanceof Map)) continue;
                    Map<String, Object> item = (Map<String, Object>) rawItem;
                    String id = MiniJson.optString(item, "id", "");
                    if (id.isEmpty()) id = "call_" + i;
                    Map<String, Object> fn = MiniJson.optObject(item, "function");
                    if (fn == null) continue;
                    String name = MiniJson.optString(fn, "name", "");
                    String args = MiniJson.optString(fn, "arguments", "");
                    if (!name.isEmpty()) {
                        if (listener != null) listener.onToolCallStart(name);
                        calls.add(new ToolCall(id, name, args));
                    }
                }
            }
        }
        return new StreamResponse(content, reasoning, calls, fr, pt, ct);
    }

    private static String readAllSafe(InputStream is) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) >= 0) {
                sb.append(buf, 0, n);
                if (sb.length() > 32_768) break;
            }
        } catch (Exception ignored) { }
        return sb.toString();
    }
}
