package local.u39.containers;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * v11.6.0 Pure-Java MCP Server Configuration Store & Tool Curator.
 * - Zero android.* / org.json.* dependencies (uses MiniJson for atomic JSON persistence).
 * - Never persists plaintext Bearer Tokens; tokens are delegated to an injectable TokenVault
 *   (backed by AndroidKeyStore AES-256-GCM on Android).
 * - Curates active tools per preset (CORE_NOTES / ALL_READONLY / CUSTOM) to prevent context explosion.
 */
final class McpServerStore {

    static final String FILE_NAME = "ops_mcp_servers.json";
    static final int DEFAULT_TIMEOUT_SEC = 120;
    static final int MIN_TIMEOUT_SEC = 15;
    static final int MAX_TIMEOUT_SEC = 300;
    static final int DEFAULT_MAX_TOOLS_PER_SERVER = 20;
    static final int MAX_TOTAL_MCP_TOOLS = 24;
    static final int MAX_OPENAI_TOOL_NAME_LEN = 64;

    static final Set<String> CORE_NOTES_ALLOWLIST = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "list_notes",
            "get_note",
            "search_notes",
            "create_note",
            "update_note",
            "list_knowledge_bases",
            "get_knowledge",
            "search_knowledge",
            "grep_knowledge",
            "read_file_content",
            "add_text_to_knowledge",
            "edit_knowledge_file",
            "search_everywhere"
    )));

    interface TokenVault {
        boolean hasToken(String serverId);
        String getToken(String serverId);
        void setToken(String serverId, String token);
        void clearToken(String serverId);
    }

    enum ToolPreset {
        CORE_NOTES("核心笔记组 (~12)"),
        ALL_READONLY("全部只读"),
        CUSTOM("自定义勾选");

        final String label;

        ToolPreset(String label) {
            this.label = label;
        }

        static ToolPreset fromString(String raw) {
            if (raw == null) return CORE_NOTES;
            String s = raw.trim().toUpperCase(Locale.ROOT);
            for (ToolPreset p : values()) {
                if (p.name().equals(s)) return p;
            }
            return CORE_NOTES;
        }
    }

    static final class McpToolDef {
        final String name;
        final String description;
        final Map<String, Object> inputSchema;

        McpToolDef(String name, String description, Map<String, Object> inputSchema) {
            this.name = name == null ? "" : name.trim();
            this.description = description == null ? "" : description.trim();
            this.inputSchema = inputSchema == null
                    ? Collections.unmodifiableMap(MiniJson.obj("type", "object", "properties", MiniJson.obj()))
                    : Collections.unmodifiableMap(new LinkedHashMap<>(inputSchema));
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("description", description);
            m.put("inputSchema", inputSchema);
            return m;
        }

        @SuppressWarnings("unchecked")
        static McpToolDef fromMap(Map<String, Object> m) {
            if (m == null) return null;
            String name = MiniJson.optString(m, "name", "").trim();
            if (name.isEmpty()) return null;
            String desc = MiniJson.optString(m, "description", "");
            Map<String, Object> schema = MiniJson.optObject(m, "inputSchema");
            if (schema == null) {
                schema = MiniJson.optObject(m, "input_schema");
            }
            return new McpToolDef(name, desc, schema);
        }
    }

    static final class McpServerProfile {
        final String id;
        final String name;
        final String url;
        final String remoteUrl;
        final boolean enabled;
        final ToolPreset preset;
        final List<String> customEnabledTools;
        final List<McpToolDef> cachedTools;
        final int timeoutSec;

        McpServerProfile(String id,
                         String name,
                         String url,
                         String remoteUrl,
                         boolean enabled,
                         ToolPreset preset,
                         List<String> customEnabledTools,
                         List<McpToolDef> cachedTools,
                         int timeoutSec) {
            this.id = sanitizeSlug(id);
            this.name = (name == null || name.trim().isEmpty()) ? this.id : name.trim();
            this.url = url == null ? "" : url.trim();
            this.remoteUrl = remoteUrl == null ? "" : remoteUrl.trim();
            this.enabled = enabled;
            this.preset = preset == null ? ToolPreset.CORE_NOTES : preset;
            this.customEnabledTools = customEnabledTools == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(new LinkedHashSet<>(customEnabledTools)));
            this.cachedTools = cachedTools == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(cachedTools));
            this.timeoutSec = clampTimeout(timeoutSec);
        }

        McpServerProfile withEnabled(boolean nextEnabled) {
            return new McpServerProfile(id, name, url, remoteUrl, nextEnabled, preset,
                    customEnabledTools, cachedTools, timeoutSec);
        }

        McpServerProfile withCachedTools(List<McpToolDef> tools) {
            return new McpServerProfile(id, name, url, remoteUrl, enabled, preset,
                    customEnabledTools, tools, timeoutSec);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", name);
            m.put("url", url);
            m.put("remoteUrl", remoteUrl);
            m.put("enabled", enabled);
            m.put("preset", preset.name());
            m.put("customEnabledTools", new ArrayList<Object>(customEnabledTools));
            List<Object> toolsArr = new ArrayList<>();
            for (McpToolDef t : cachedTools) {
                toolsArr.add(t.toMap());
            }
            m.put("cachedTools", toolsArr);
            m.put("timeoutSec", timeoutSec);
            return m;
        }

        @SuppressWarnings("unchecked")
        static McpServerProfile fromMap(Map<String, Object> m) {
            if (m == null) return null;
            String id = sanitizeSlug(MiniJson.optString(m, "id", ""));
            if (id.isEmpty()) return null;
            String name = MiniJson.optString(m, "name", id);
            String url = MiniJson.optString(m, "url", "");
            String remoteUrl = MiniJson.optString(m, "remoteUrl", "");
            boolean enabled = !(m.get("enabled") instanceof Boolean) || (Boolean) m.get("enabled");
            ToolPreset preset = ToolPreset.fromString(MiniJson.optString(m, "preset", ToolPreset.CORE_NOTES.name()));
            List<String> custom = new ArrayList<>();
            List<Object> rawCustom = MiniJson.optArray(m, "customEnabledTools");
            if (rawCustom != null) {
                for (Object o : rawCustom) {
                    if (o instanceof String && !((String) o).trim().isEmpty()) {
                        custom.add(((String) o).trim());
                    }
                }
            }
            List<McpToolDef> cached = new ArrayList<>();
            List<Object> rawCached = MiniJson.optArray(m, "cachedTools");
            if (rawCached != null) {
                for (Object o : rawCached) {
                    if (o instanceof Map) {
                        McpToolDef td = McpToolDef.fromMap((Map<String, Object>) o);
                        if (td != null) cached.add(td);
                    }
                }
            }
            int timeout = clampTimeout(MiniJson.optInt(m, "timeoutSec", DEFAULT_TIMEOUT_SEC));
            return new McpServerProfile(id, name, url, remoteUrl, enabled, preset, custom, cached, timeout);
        }
    }

    static final class ToolRef {
        final String serverId;
        final String toolName;

        ToolRef(String serverId, String toolName) {
            this.serverId = serverId == null ? "" : serverId;
            this.toolName = toolName == null ? "" : toolName;
        }
    }

    private static final Map<String, ToolRef> ENCODED_NAME_REVERSE = new ConcurrentHashMap<>();

    private final File file;
    private final Object lock = new Object();
    private final List<McpServerProfile> servers = new ArrayList<>();

    McpServerStore(File homeDir) {
        if (homeDir == null) throw new IllegalArgumentException("homeDir required");
        if (!homeDir.exists()) homeDir.mkdirs();
        this.file = new File(homeDir, FILE_NAME);
        load();
    }

    File storeFile() {
        return file;
    }

    static List<McpServerProfile> presets() {
        List<McpServerProfile> list = new ArrayList<>();
        list.add(new McpServerProfile(
                "openwebui",
                "OpenWebUI MCP（Mint :18766）",
                "http://192.168.31.60:18766/mcp",
                "http://10.144.144.13:18766/mcp",
                true,
                ToolPreset.CORE_NOTES,
                Collections.emptyList(),
                Collections.emptyList(),
                DEFAULT_TIMEOUT_SEC
        ));
        list.add(new McpServerProfile(
                "magpie",
                "Magpie MCP Hub（Mint :3425）",
                "http://192.168.31.60:3425/mcp/magpie/hub",
                "http://10.144.144.13:3425/mcp/magpie/hub",
                true,
                ToolPreset.CORE_NOTES,
                Collections.emptyList(),
                Collections.emptyList(),
                DEFAULT_TIMEOUT_SEC
        ));
        list.add(new McpServerProfile(
                "custom",
                "自定义 Streamable HTTP MCP",
                "",
                "",
                true,
                ToolPreset.ALL_READONLY,
                Collections.emptyList(),
                Collections.emptyList(),
                DEFAULT_TIMEOUT_SEC
        ));
        return Collections.unmodifiableList(list);
    }

    static int clampTimeout(int sec) {
        if (sec <= 0) return DEFAULT_TIMEOUT_SEC;
        return Math.max(MIN_TIMEOUT_SEC, Math.min(MAX_TIMEOUT_SEC, sec));
    }

    static String sanitizeSlug(String raw) {
        if (raw == null) return "";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            } else if (c == ' ' || c == '.' || c == '/') {
                sb.append('_');
            }
        }
        String res = sb.toString().replaceAll("_+", "_").replaceAll("^_+|_+$", "");
        if (res.length() > 24) res = res.substring(0, 24);
        return res;
    }

    static String stripToolPrefix(String rawToolName) {
        if (rawToolName == null) return "";
        String s = rawToolName.trim();
        if (s.startsWith("mcp__")) {
            ToolRef ref = decodeOpenAiToolName(s);
            if (ref != null && !ref.toolName.isEmpty()) {
                s = ref.toolName;
            } else {
                int second = s.indexOf("__", 5);
                if (second > 5 && second + 2 < s.length()) {
                    s = s.substring(second + 2);
                }
            }
        }
        int sep = s.indexOf("__");
        if (sep > 0 && sep + 2 < s.length()) {
            return s.substring(sep + 2);
        }
        return s;
    }

    static boolean isCoreNotesTool(String rawToolName) {
        String bare = stripToolPrefix(rawToolName).toLowerCase(Locale.ROOT);
        return CORE_NOTES_ALLOWLIST.contains(bare);
    }

    static OpsApprovalGate.RiskLevel classifyToolRisk(String rawToolName) {
        String bare = stripToolPrefix(rawToolName).toLowerCase(Locale.ROOT);
        if (bare.isEmpty()) return OpsApprovalGate.RiskLevel.L1_CHANGE;

        if (bare.startsWith("delete_")
                || bare.startsWith("purge_")
                || bare.startsWith("remove_")
                || "service_control".equals(bare)) {
            return OpsApprovalGate.RiskLevel.L2_HIGH;
        }
        if (bare.startsWith("list_")
                || bare.startsWith("get_")
                || bare.startsWith("search_")
                || bare.startsWith("read_")
                || bare.startsWith("grep_")
                || bare.startsWith("diff_")
                || bare.startsWith("check_")) {
            return OpsApprovalGate.RiskLevel.L0_READ;
        }
        if (bare.startsWith("create_")
                || bare.startsWith("update_")
                || bare.startsWith("edit_")
                || bare.startsWith("insert_")
                || bare.startsWith("replace_")
                || bare.startsWith("add_")
                || bare.startsWith("upload_")
                || bare.startsWith("move_")
                || bare.startsWith("rename_")
                || bare.startsWith("restore_")
                || bare.startsWith("capture")
                || bare.startsWith("reindex_")
                || "transcribe".equals(bare)) {
            return OpsApprovalGate.RiskLevel.L1_CHANGE;
        }
        return OpsApprovalGate.RiskLevel.L1_CHANGE;
    }

    static List<McpToolDef> selectActiveTools(McpServerProfile server) {
        return selectActiveTools(server, DEFAULT_MAX_TOOLS_PER_SERVER);
    }

    static List<McpToolDef> selectActiveTools(McpServerProfile server, int maxTools) {
        if (server == null || !server.enabled || server.cachedTools.isEmpty()) {
            return Collections.emptyList();
        }
        int cap = maxTools > 0 ? maxTools : DEFAULT_MAX_TOOLS_PER_SERVER;
        Set<String> customSet = server.preset == ToolPreset.CUSTOM
                ? new LinkedHashSet<>(server.customEnabledTools)
                : Collections.emptySet();
        List<McpToolDef> out = new ArrayList<>();
        for (McpToolDef t : server.cachedTools) {
            if (t == null || t.name.isEmpty()) continue;
            boolean keep;
            switch (server.preset) {
                case CORE_NOTES:
                    keep = isCoreNotesTool(t.name);
                    break;
                case ALL_READONLY:
                    keep = classifyToolRisk(t.name) == OpsApprovalGate.RiskLevel.L0_READ;
                    break;
                case CUSTOM:
                    keep = customSet.contains(t.name);
                    break;
                default:
                    keep = false;
            }
            if (keep) {
                out.add(t);
                if (out.size() >= cap) break;
            }
        }
        return Collections.unmodifiableList(out);
    }

    static String encodeOpenAiToolName(String serverId, String toolName) {
        String sId = sanitizeSlug(serverId);
        if (sId.isEmpty()) sId = "srv";
        String rawTool = toolName == null ? "" : toolName.trim();
        String safeTool = rawTool.replaceAll("[^A-Za-z0-9_-]", "_");
        if (safeTool.isEmpty()) safeTool = "tool";

        String candidate = "mcp__" + sId + "__" + safeTool;
        boolean exactChars = safeTool.equals(rawTool);
        String encoded;
        if (candidate.length() <= MAX_OPENAI_TOOL_NAME_LEN && exactChars) {
            encoded = candidate;
        } else {
            String hash = shortHashHex(sId + "\0" + rawTool, 8);
            int maxPrefix = MAX_OPENAI_TOOL_NAME_LEN - 1 - hash.length();
            String prefix = candidate.length() > maxPrefix ? candidate.substring(0, maxPrefix) : candidate;
            while (prefix.endsWith("_") && prefix.length() > 6) {
                prefix = prefix.substring(0, prefix.length() - 1);
            }
            encoded = prefix + "_" + hash;
        }
        ENCODED_NAME_REVERSE.put(encoded, new ToolRef(sId, rawTool));
        return encoded;
    }

    static ToolRef decodeOpenAiToolName(String fnName) {
        if (fnName == null) return null;
        String key = fnName.trim();
        ToolRef mapped = ENCODED_NAME_REVERSE.get(key);
        if (mapped != null) return mapped;
        if (!key.startsWith("mcp__")) return null;
        int sep = key.indexOf("__", 5);
        if (sep <= 5 || sep + 2 >= key.length()) return null;
        String srv = key.substring(5, sep);
        String tool = key.substring(sep + 2);
        return new ToolRef(srv, tool);
    }

    static String resolveEffectiveUrl(McpServerProfile s,
                                      boolean isAway,
                                      boolean homeGatewayActive,
                                      String gatewayLanIp,
                                      int httpProxyPort) {
        if (s == null) return "";
        OpsAgentConfigStore.ResolvedEndpoint ep = OpsAgentConfigStore.resolveEndpoint(
                s.url, s.remoteUrl, isAway, homeGatewayActive, gatewayLanIp, httpProxyPort);
        return ep == null ? "" : ep.url;
    }

    static String shortHashHex(String input, int hexLen) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
                if (sb.length() >= hexLen) break;
            }
            return sb.substring(0, Math.min(hexLen, sb.length()));
        } catch (Exception ex) {
            return String.format(Locale.ROOT, "%08x", input.hashCode());
        }
    }

    List<McpServerProfile> list() {
        synchronized (lock) {
            return Collections.unmodifiableList(new ArrayList<>(servers));
        }
    }

    McpServerProfile get(String id) {
        if (id == null) return null;
        String key = sanitizeSlug(id);
        synchronized (lock) {
            for (McpServerProfile s : servers) {
                if (s.id.equals(key)) return s;
            }
            return null;
        }
    }

    McpServerProfile upsert(McpServerProfile profile) {
        if (profile == null) throw new IllegalArgumentException("profile required");
        String id = profile.id.isEmpty() ? ("mcp_" + shortHashHex(profile.name + ":" + profile.url, 6)) : profile.id;
        McpServerProfile norm = new McpServerProfile(
                id, profile.name, profile.url, profile.remoteUrl,
                profile.enabled, profile.preset, profile.customEnabledTools,
                profile.cachedTools, profile.timeoutSec);
        synchronized (lock) {
            boolean replaced = false;
            for (int i = 0; i < servers.size(); i++) {
                if (servers.get(i).id.equals(norm.id)) {
                    servers.set(i, norm);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) servers.add(norm);
            saveLocked();
        }
        return norm;
    }

    boolean remove(String id) {
        if (id == null) return false;
        String key = sanitizeSlug(id);
        synchronized (lock) {
            boolean removed = servers.removeIf(s -> s.id.equals(key));
            if (removed) saveLocked();
            return removed;
        }
    }

    McpServerProfile setEnabled(String id, boolean enabled) {
        String key = sanitizeSlug(id);
        synchronized (lock) {
            for (int i = 0; i < servers.size(); i++) {
                McpServerProfile cur = servers.get(i);
                if (cur.id.equals(key)) {
                    McpServerProfile upd = cur.withEnabled(enabled);
                    servers.set(i, upd);
                    saveLocked();
                    return upd;
                }
            }
            return null;
        }
    }

    McpServerProfile updateCachedTools(String id, List<McpToolDef> tools) {
        String key = sanitizeSlug(id);
        synchronized (lock) {
            for (int i = 0; i < servers.size(); i++) {
                McpServerProfile cur = servers.get(i);
                if (cur.id.equals(key)) {
                    McpServerProfile upd = cur.withCachedTools(tools);
                    servers.set(i, upd);
                    saveLocked();
                    return upd;
                }
            }
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private void load() {
        synchronized (lock) {
            servers.clear();
            if (!file.exists()) return;
            try {
                String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                Map<String, Object> root = MiniJson.parseObject(json);
                List<Object> arr = MiniJson.optArray(root, "servers");
                if (arr != null) {
                    for (Object o : arr) {
                        if (o instanceof Map) {
                            McpServerProfile p = McpServerProfile.fromMap((Map<String, Object>) o);
                            if (p != null) servers.add(p);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Corrupt file falls back cleanly to empty list
            }
        }
    }

    private void saveLocked() {
        List<Object> arr = new ArrayList<>();
        for (McpServerProfile s : servers) {
            arr.add(s.toMap());
        }
        Map<String, Object> root = MiniJson.obj("version", 1, "servers", arr);
        String payload = MiniJson.stringify(root);
        File tmp = new File(file.getParentFile(), FILE_NAME + ".tmp");
        try {
            Files.write(tmp.toPath(), payload.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // Keep in-memory state intact even if disk write fails
        }
    }
}
