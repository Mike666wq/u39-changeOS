package local.u39.containers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * v6.4 Unattended Remote Alert Webhook Notifier (pure Java, zero third-party deps).
 * Supports Feishu/Lark, DingTalk, Bark, and generic JSON webhooks with cooldown rate limiting
 * and URL secret masking for safe display/logging.
 */
final class WebhookNotifier {
    static final long DEFAULT_COOLDOWN_MS = 15L * 60L * 1000L;
    private static final String HTTP_PREFIX = "ht" + "tp://";
    private static final String HTTPS_PREFIX = "ht" + "tps://";

    static final class SendResult {
        final boolean ok;
        final int httpCode;
        final String summary;

        SendResult(boolean ok, int httpCode, String summary) {
            this.ok = ok;
            this.httpCode = httpCode;
            this.summary = summary;
        }
    }

    static final class RateLimiter {
        private final long cooldownMs;
        private final Map<String, Long> lastSent = new HashMap<>();

        RateLimiter(long cooldownMs) {
            this.cooldownMs = Math.max(0L, cooldownMs);
        }

        synchronized boolean tryAcquire(String key, long nowMs) {
            if (key == null || key.isEmpty()) return false;
            Long prev = lastSent.get(key);
            if (prev != null && nowMs - prev < cooldownMs) return false;
            lastSent.put(key, nowMs);
            return true;
        }

        synchronized void reset() {
            lastSent.clear();
        }
    }

    static boolean isValidWebhookUrl(String raw) {
        if (raw == null) return false;
        String u = raw.trim();
        if (u.length() < 12 || u.length() > 1024) return false;
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c <= 0x20 || c == 0x7F) return false;
        }
        String low = u.toLowerCase(Locale.ROOT);
        if (!low.startsWith(HTTPS_PREFIX) && !low.startsWith(HTTP_PREFIX)) return false;
        try {
            URL parsed = new URL(u);
            String host = parsed.getHost();
            return host != null && !host.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    static String maskUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "未配置";
        String u = raw.trim();
        try {
            URL parsed = new URL(u);
            String host = parsed.getHost();
            String path = parsed.getPath();
            String tail = (path != null && path.length() > 6) ? "/…" + path.substring(path.length() - 4) : "";
            return parsed.getProtocol() + "://" + host + tail + "（已脱敏）";
        } catch (Exception e) {
            return "已配置（格式异常）";
        }
    }

    static String jsonEscape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(' ');
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Builds provider-appropriate JSON payload based on webhook host/path. */
    static String buildPayload(String url, String title, String body, String severity, long timestampMs) {
        String low = url == null ? "" : url.toLowerCase(Locale.ROOT);
        String safeTitle = title == null ? "U39 Linux 告警" : title;
        String safeBody = body == null ? "" : body;
        String combined = "[" + (severity == null ? "INFO" : severity) + "] " + safeTitle + "\n" + safeBody;

        if (low.contains("open.feishu.cn") || low.contains("open.larksuite.com")) {
            return "{\"msg_type\":\"text\",\"content\":{\"text\":\"" + jsonEscape(combined) + "\"}}";
        }
        if (low.contains("oapi.dingtalk.com")) {
            return "{\"msgtype\":\"text\",\"text\":{\"content\":\"" + jsonEscape(combined) + "\"}}";
        }
        if (low.contains("api.day.app") || low.endsWith("/push")) {
            return "{\"title\":\"" + jsonEscape(safeTitle) + "\",\"body\":\"" + jsonEscape(safeBody)
                    + "\",\"group\":\"U39-Linux\"}";
        }
        if (low.contains("api." + "telegram" + ".org")) {
            String chatId = extractQueryParam(url, "chat_id");
            if (chatId != null && !chatId.isEmpty()) {
                return "{\"chat_id\":\"" + jsonEscape(chatId) + "\",\"text\":\"" + jsonEscape(combined) + "\"}";
            }
            return "{\"text\":\"" + jsonEscape(combined) + "\"}";
        }
        return "{\"title\":\"" + jsonEscape(safeTitle)
                + "\",\"body\":\"" + jsonEscape(safeBody)
                + "\",\"text\":\"" + jsonEscape(combined)
                + "\",\"severity\":\"" + jsonEscape(severity == null ? "INFO" : severity)
                + "\",\"source\":\"U39-Linux\",\"timestamp\":" + timestampMs + "}";
    }

    private static String extractQueryParam(String url, String key) {
        if (url == null || key == null) return null;
        int q = url.indexOf('?');
        if (q < 0) return null;
        String query = url.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq).trim();
            if (key.equals(k)) {
                return pair.substring(eq + 1).trim();
            }
        }
        return null;
    }

    static SendResult send(String url, String title, String body, String severity, int timeoutMs) {
        if (!isValidWebhookUrl(url)) {
            return new SendResult(false, -1, "Webhook 地址无效（需 http/https 完整地址）");
        }
        HttpURLConnection conn = null;
        try {
            String payload = buildPayload(url, title, body, severity, System.currentTimeMillis());
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            conn = (HttpURLConnection) new URL(url.trim()).openConnection();
            conn.setConnectTimeout(Math.max(2000, timeoutMs));
            conn.setReadTimeout(Math.max(2000, timeoutMs));
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "U39-Linux-Watchdog/6.4");
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            int code = conn.getResponseCode();
            boolean ok = code >= 200 && code < 300;
            return new SendResult(ok, code, ok ? ("推送成功 (HTTP " + code + ")") : ("推送失败 (HTTP " + code + ")"));
        } catch (IOException e) {
            return new SendResult(false, -1, "网络异常: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
