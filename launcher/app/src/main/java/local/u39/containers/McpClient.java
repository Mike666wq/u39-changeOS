package local.u39.containers;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * v11.6.0 Pure-Java Stateless Streamable HTTP MCP JSON-RPC 2.0 Client.
 * - Zero android.* / org.json.* dependencies (JDK HttpURLConnection + MiniJson).
 * - Reuses OpsLlmClient.shouldUseHomeGatewayProxy / openSmartConnection for LAN direct +
 *   Away EasyTier SOCKS5 (:10808) / HTTP (:7897) proxy routing.
 * - Sends Accept: application/json, text/event-stream and MCP-Protocol-Version: 2025-06-18.
 * - NEVER sends an Origin header (open-webui-mcp rejects requests with Origin as 401).
 */
final class McpClient {

    static final String MCP_PROTOCOL_VERSION = "2025-06-18";
    static final int MAX_TOOL_OUTPUT_CHARS = 8192;
    private static final int MAX_HTTP_BODY_CHARS = 512 * 1024;
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

    static final class InitResult {
        final String protocolVersion;
        final String serverName;
        final String serverVersion;
        final String sessionId;

        InitResult(String protocolVersion, String serverName, String serverVersion, String sessionId) {
            this.protocolVersion = protocolVersion == null ? "" : protocolVersion;
            this.serverName = serverName == null ? "" : serverName;
            this.serverVersion = serverVersion == null ? "" : serverVersion;
            this.sessionId = sessionId == null ? "" : sessionId;
        }
    }

    static final class CallResult {
        final boolean ok;
        final boolean isError;
        final String text;

        CallResult(boolean ok, boolean isError, String text) {
            this.ok = ok;
            this.isError = isError;
            this.text = text == null ? "" : text;
        }
    }

    InitResult initialize(String endpointUrl, String bearerToken, int timeoutSec) throws IOException {
        Map<String, Object> params = MiniJson.obj(
                "protocolVersion", MCP_PROTOCOL_VERSION,
                "capabilities", MiniJson.obj(),
                "clientInfo", MiniJson.obj("name", "u39-containers-xiao-a", "version", "11.6.0")
        );
        RpcHttpReply reply = postJsonRpc(endpointUrl, bearerToken, "initialize", params, timeoutSec, null);
        Map<String, Object> result = MiniJson.optObject(reply.envelope, "result");
        String proto = result != null ? MiniJson.optString(result, "protocolVersion", MCP_PROTOCOL_VERSION) : MCP_PROTOCOL_VERSION;
        Map<String, Object> info = result != null ? MiniJson.optObject(result, "serverInfo") : null;
        String srvName = info != null ? MiniJson.optString(info, "name", "") : "";
        String srvVer = info != null ? MiniJson.optString(info, "version", "") : "";
        return new InitResult(proto, srvName, srvVer, reply.sessionId);
    }

    @SuppressWarnings("unchecked")
    List<McpServerStore.McpToolDef> listTools(String endpointUrl, String bearerToken, int timeoutSec) throws IOException {
        List<McpServerStore.McpToolDef> all = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            Map<String, Object> params = cursor == null
                    ? MiniJson.obj()
                    : MiniJson.obj("cursor", cursor);
            RpcHttpReply reply = postJsonRpc(endpointUrl, bearerToken, "tools/list", params, timeoutSec, null);
            Map<String, Object> result = MiniJson.optObject(reply.envelope, "result");
            if (result == null) break;
            List<Object> arr = MiniJson.optArray(result, "tools");
            if (arr != null) {
                for (Object item : arr) {
                    if (item instanceof Map) {
                        McpServerStore.McpToolDef def = McpServerStore.McpToolDef.fromMap((Map<String, Object>) item);
                        if (def != null) all.add(def);
                    }
                }
            }
            String next = MiniJson.optString(result, "nextCursor", "").trim();
            cursor = next.isEmpty() ? null : next;
        } while (cursor != null && ++guard < 8);
        return Collections.unmodifiableList(all);
    }

    CallResult callTool(String endpointUrl,
                        String bearerToken,
                        String toolName,
                        Map<String, Object> arguments,
                        int timeoutSec) throws IOException {
        if (toolName == null || toolName.trim().isEmpty()) {
            throw new IOException("MCP 工具名不能为空");
        }
        Map<String, Object> safeArgs = arguments == null ? MiniJson.obj() : arguments;
        Map<String, Object> params = MiniJson.obj(
                "name", toolName.trim(),
                "arguments", safeArgs
        );
        RpcHttpReply reply = postJsonRpc(endpointUrl, bearerToken, "tools/call", params, timeoutSec, null);
        return extractCallResult(reply.envelope);
    }

    @SuppressWarnings("unchecked")
    static CallResult extractCallResult(Map<String, Object> rpcEnvelope) {
        Map<String, Object> result = rpcEnvelope != null ? MiniJson.optObject(rpcEnvelope, "result") : null;
        if (result == null) {
            return new CallResult(false, true, "(MCP 响应缺少 result 字段)");
        }
        boolean isError = Boolean.TRUE.equals(result.get("isError"));
        String rawText = "";
        Object structured = result.get("structuredContent");
        if (structured != null) {
            rawText = (structured instanceof String) ? (String) structured : MiniJson.stringify(structured);
        } else {
            List<Object> content = MiniJson.optArray(result, "content");
            if (content != null && !content.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (Object item : content) {
                    if (item instanceof Map) {
                        Map<String, Object> block = (Map<String, Object>) item;
                        String text = MiniJson.optString(block, "text", "");
                        if (!text.isEmpty()) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(text);
                        } else if (block.get("data") != null) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(String.valueOf(block.get("data")));
                        }
                    } else if (item instanceof String) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append((String) item);
                    }
                }
                rawText = sb.toString();
            }
        }
        if (rawText.isEmpty()) {
            rawText = isError ? "(MCP 工具返回错误，无详细信息)" : "(无输出)";
        }
        String sanitized = OpsToolRegistry.truncateOutput(
                OpsPageContext.redactSecrets(rawText), MAX_TOOL_OUTPUT_CHARS);
        return new CallResult(!isError, isError, sanitized);
    }

    static Map<String, Object> parseJsonRpcResponse(String contentType, String body) throws IOException {
        if (body == null || body.trim().isEmpty()) {
            throw new IOException("MCP 响应体为空");
        }
        String trimmed = body.trim();
        boolean isSse = (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream"))
                || trimmed.startsWith("data:")
                || trimmed.startsWith("event:");

        Map<String, Object> chosen = null;
        if (isSse) {
            String[] lines = body.split("\\r?\\n");
            StringBuilder eventData = new StringBuilder();
            List<Map<String, Object>> candidates = new ArrayList<>();
            for (String line : lines) {
                if (line.startsWith("data:")) {
                    String piece = line.substring(5).trim();
                    if (piece.isEmpty() || "[DONE]".equals(piece)) continue;
                    if (eventData.length() > 0) eventData.append('\n');
                    eventData.append(piece);
                } else if (line.trim().isEmpty()) {
                    if (eventData.length() > 0) {
                        tryParseCandidate(eventData.toString(), candidates);
                        eventData.setLength(0);
                    }
                }
            }
            if (eventData.length() > 0) {
                tryParseCandidate(eventData.toString(), candidates);
            }
            for (Map<String, Object> c : candidates) {
                if (c.containsKey("result") || c.containsKey("error")) {
                    chosen = c;
                } else if (chosen == null) {
                    chosen = c;
                }
            }
            if (chosen == null) {
                throw new IOException("无法从 SSE 响应解析 JSON-RPC: " + safeSnippet(trimmed));
            }
        } else {
            try {
                chosen = MiniJson.parseObject(trimmed);
            } catch (Exception ex) {
                throw new IOException("无法解析 MCP JSON 响应: " + safeSnippet(trimmed));
            }
        }

        Map<String, Object> err = MiniJson.optObject(chosen, "error");
        if (err != null) {
            int code = MiniJson.optInt(err, "code", -1);
            String msg = OpsPageContext.redactSecrets(MiniJson.optString(err, "message", "未知 JSON-RPC 错误"));
            throw new IOException("MCP JSON-RPC 错误 (" + code + "): " + msg);
        }
        return chosen;
    }

    private static void tryParseCandidate(String json, List<Map<String, Object>> out) {
        try {
            Map<String, Object> obj = MiniJson.parseObject(json);
            if (obj != null) out.add(obj);
        } catch (Exception ignored) {
            // Skip non-JSON SSE control frames
        }
    }

    private static final class RpcHttpReply {
        final Map<String, Object> envelope;
        final String sessionId;

        RpcHttpReply(Map<String, Object> envelope, String sessionId) {
            this.envelope = envelope;
            this.sessionId = sessionId == null ? "" : sessionId;
        }
    }

    private RpcHttpReply postJsonRpc(String endpointUrl,
                                     String bearerToken,
                                     String method,
                                     Map<String, Object> params,
                                     int timeoutSec,
                                     String sessionId) throws IOException {
        String ep = endpointUrl == null ? "" : endpointUrl.trim();
        if (ep.isEmpty()) throw new IOException("MCP 服务器地址不能为空");

        int timeoutMs = McpServerStore.clampTimeout(timeoutSec) * 1000;
        URL url = new URL(ep);
        boolean viaHomeGw = OpsLlmClient.shouldUseHomeGatewayProxy(ep);
        HttpURLConnection conn = OpsLlmClient.openSmartConnection(url, ep, viaHomeGw);
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(Math.min(15_000, timeoutMs));
        conn.setReadTimeout(timeoutMs);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json, text/event-stream");
        conn.setRequestProperty("MCP-Protocol-Version", MCP_PROTOCOL_VERSION);
        conn.setRequestProperty("Connection", "close");
        conn.setRequestProperty("User-Agent", "U39-McpClient/11.6");
        if (bearerToken != null && !bearerToken.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken.trim());
        }
        if (sessionId != null && !sessionId.trim().isEmpty()) {
            conn.setRequestProperty("Mcp-Session-Id", sessionId.trim());
        }
        // Explicitly never send Origin header (open-webui-mcp rejects Origin with 401).

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("jsonrpc", "2.0");
        req.put("id", NEXT_ID.getAndIncrement());
        req.put("method", method);
        req.put("params", params == null ? MiniJson.obj() : params);

        byte[] payload = MiniJson.stringify(req).getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
            os.flush();
        }

        int code = conn.getResponseCode();
        String respContentType = conn.getContentType();
        String respSessionId = conn.getHeaderField("Mcp-Session-Id");
        if (code < 200 || code >= 300) {
            String errText = readAllSafe(conn.getErrorStream());
            conn.disconnect();
            String safeErr = safeSnippet(errText);
            String hint = (code == 502 && viaHomeGw) ? "（经回家代理，请检查家中目标服务或节点连通性）" : "";
            throw new IOException("MCP HTTP " + code + hint + (safeErr.isEmpty() ? "" : (": " + safeErr)));
        }

        String body;
        try (InputStream is = conn.getInputStream()) {
            body = readAllSafe(is);
        } finally {
            conn.disconnect();
        }
        Map<String, Object> envelope = parseJsonRpcResponse(respContentType, body);
        return new RpcHttpReply(envelope, respSessionId);
    }

    private static String safeSnippet(String text) {
        String s = OpsPageContext.redactSecrets(text == null ? "" : text).trim();
        if (s.length() > 360) return s.substring(0, 360) + "…";
        return s;
    }

    private static String readAllSafe(InputStream is) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) >= 0) {
                sb.append(buf, 0, n);
                if (sb.length() > MAX_HTTP_BODY_CHARS) break;
            }
        } catch (Exception ignored) { }
        return sb.toString();
    }
}
