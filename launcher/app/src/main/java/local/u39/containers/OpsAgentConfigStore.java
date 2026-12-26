package local.u39.containers;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * v10.0.0 Ops Agent Configuration, Hardware-Encrypted OpenAI API Key Vault & Audit Log.
 * - API key is encrypted with AndroidKeyStore AES-256-GCM (reusing SshCredentialVault helpers).
 * - Zero plaintext API keys ever hit SharedPreferences, TSV, logs, or LLM prompts.
 */
final class OpsAgentConfigStore {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "u39_ops_agent_key_v1";
    private static final String PREFS_NAME = "u39_ops_agent";
    private static final String PREF_BASE_URL = "base_url";
    private static final String PREF_REMOTE_BASE_URL = "remote_base_url";
    private static final String PREF_MODEL = "model";
    private static final String PREF_ENABLED_MODELS = "enabled_models";
    private static final String PREF_PROVIDERS_JSON = "providers_json";
    private static final String PREF_ACTIVE_PROVIDER_ID = "active_provider_id";
    static final String DEFAULT_PROVIDER_ID = "default";
    private static final String PREF_POLICY = "policy_mode";
    private static final String PREF_ATTACH_CTX = "attach_page_ctx";
    private static final String PREF_MAX_STEPS = "max_steps";
    private static final String PREF_ENC_KEY = "api_key_enc";
    private static final String PREF_WIN_GEO = "win_geometry";
    private static final String PREF_BUBBLE_POS = "bubble_pos";
    private static final String PREF_EDGE_SNAP = "edge_snap";
    private static final String PREF_IME_AVOID = "ime_avoid";
    private static final String PREF_QUICK_PHRASES = "quick_phrases";
    private static final String PREF_MCP_TOK_PREFIX = "mcp_tok_enc_";
    private static final String PREF_OPENWEBUI_LAN_URL = "openwebui_lan_url";
    private static final String PREF_OPENWEBUI_REMOTE_URL = "openwebui_remote_url";
    static final String DEFAULT_OPENWEBUI_LAN_URL = "http://192.168.31.60:3000";
    static final String DEFAULT_OPENWEBUI_REMOTE_URL = "http://10.144.144.13:3000";
    private static final String AUDIT_FILE = "ops_agent_audit.tsv";
    private static final int MAX_AUDIT_LINES = 200;

    static final class ProviderPreset {
        final String id;
        final String label;
        final String baseUrl;
        final String defaultModel;
        final boolean keyOptional;

        ProviderPreset(String id, String label, String baseUrl, String defaultModel, boolean keyOptional) {
            this.id = id;
            this.label = label;
            this.baseUrl = baseUrl;
            this.defaultModel = defaultModel;
            this.keyOptional = keyOptional;
        }
    }

    static List<ProviderPreset> presets() {
        List<ProviderPreset> out = new ArrayList<>();
        out.add(new ProviderPreset("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", false));
        out.add(new ProviderPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", false));
        out.add(new ProviderPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini", false));
        out.add(new ProviderPreset("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct", false));
        out.add(new ProviderPreset("ollama", "局域网 Ollama", "http://192.168.31.200:11434/v1", "qwen2.5:7b", true));
        out.add(new ProviderPreset("custom", "自定义", "", "", false));
        return out;
    }

    static final class ResolvedEndpoint {
        final String url;
        final String modeTag;
        final String detail;
        final boolean usingRemote;
        final boolean viaHomeGateway;
        final boolean unreachableWarning;

        ResolvedEndpoint(String url, String modeTag, String detail,
                         boolean usingRemote, boolean viaHomeGateway, boolean unreachableWarning) {
            this.url = url == null ? "" : url.trim();
            this.modeTag = modeTag == null ? "" : modeTag;
            this.detail = detail == null ? "" : detail;
            this.usingRemote = usingRemote;
            this.viaHomeGateway = viaHomeGateway;
            this.unreachableWarning = unreachableWarning;
        }
    }

    static final class ProviderProfile {
        final String id;
        final String name;
        final String baseUrl;
        final String remoteBaseUrl;
        final String activeModel;
        final List<String> enabledModels;

        ProviderProfile(String id, String name, String baseUrl, String remoteBaseUrl,
                        String activeModel, List<String> enabledModels) {
            this.id = (id == null || id.trim().isEmpty()) ? DEFAULT_PROVIDER_ID : id.trim();
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
            this.remoteBaseUrl = remoteBaseUrl == null ? "" : remoteBaseUrl.trim();
            this.activeModel = activeModel == null ? "" : activeModel.trim();
            this.name = (name == null || name.trim().isEmpty()) ? inferProviderName(this.baseUrl) : name.trim();
            Set<String> dedup = new LinkedHashSet<>();
            if (enabledModels != null) {
                for (String m : enabledModels) {
                    if (m != null && !m.trim().isEmpty()) dedup.add(m.trim());
                }
            }
            if (!this.activeModel.isEmpty()) dedup.add(this.activeModel);
            this.enabledModels = Collections.unmodifiableList(new ArrayList<>(dedup));
        }

        boolean isLocalEndpoint() {
            return isLocalUrl(baseUrl);
        }

        boolean hasRemoteUrl() {
            return !remoteBaseUrl.isEmpty();
        }

        ResolvedEndpoint resolveEndpoint(boolean isAway, boolean homeGatewayActive,
                                         String gatewayLanIp, int httpProxyPort) {
            return OpsAgentConfigStore.resolveEndpoint(
                    baseUrl, remoteBaseUrl, isAway, homeGatewayActive, gatewayLanIp, httpProxyPort);
        }

        ProviderProfile withDetails(String newName, String newBaseUrl, String newRemoteBaseUrl) {
            return new ProviderProfile(this.id, newName, newBaseUrl, newRemoteBaseUrl,
                    this.activeModel, this.enabledModels);
        }

        ProviderProfile withModels(List<String> newModels, String newActiveModel) {
            return new ProviderProfile(this.id, this.name, this.baseUrl, this.remoteBaseUrl,
                    newActiveModel, newModels);
        }
    }

    static boolean isLocalUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        String low = url.trim().toLowerCase(Locale.ROOT);
        if (low.contains("://127.0.0.1") || low.contains("://localhost")
                || low.contains("://192.168.") || low.contains("://10.")
                || low.matches("^https?://172\\.(1[6-9]|2[0-9]|3[01])\\..*")) {
            return true;
        }
        try {
            String host = java.net.URI.create(url.trim()).getHost();
            if (host == null) return false;
            String h = host.trim().toLowerCase(Locale.ROOT);
            return "mint".equals(h) || h.endsWith(".lan") || h.endsWith(".local");
        } catch (Exception ignored) {
            return false;
        }
    }

    static String inferProviderName(String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) return "默认服务商";
        String low = baseUrl.trim().toLowerCase(Locale.ROOT);
        if (low.contains("openai.com")) return "OpenAI";
        if (low.contains("deepseek")) return "DeepSeek";
        if (low.contains("openrouter")) return "OpenRouter";
        if (low.contains("siliconflow")) return "硅基流动";
        try {
            String host = java.net.URI.create(baseUrl.trim()).getHost();
            if (host != null && !host.trim().isEmpty()) {
                String h = host.trim();
                if ("mint".equalsIgnoreCase(h) || "192.168.31.60".equals(h) || "10.144.144.13".equals(h)) {
                    return "家中 Mint";
                }
                return h;
            }
        } catch (Exception ignored) { }
        return "默认服务商";
    }

    static ResolvedEndpoint resolveEndpoint(String baseUrl,
                                            String remoteBaseUrl,
                                            boolean isAway,
                                            boolean homeGatewayActive,
                                            String gatewayLanIp,
                                            int httpProxyPort) {
        String primary = baseUrl == null ? "" : baseUrl.trim();
        String remote = remoteBaseUrl == null ? "" : remoteBaseUrl.trim();
        if (!isAway) {
            String tag = isLocalUrl(primary) ? "在家 · 局域网直连" : "在家 · 直连";
            return new ResolvedEndpoint(primary, tag, primary, false, false, false);
        }
        if (!remote.isEmpty()) {
            boolean viaGw = HomeGatewayStore.shouldProxyUrl(remote, gatewayLanIp, true, homeGatewayActive);
            String tag = viaGw ? "在外 · 自动外网地址 (经回家代理)" : "在外 · 自动外网地址";
            String detail = (viaGw && httpProxyPort > 0)
                    ? (remote + " → 127.0.0.1:" + httpProxyPort)
                    : remote;
            return new ResolvedEndpoint(remote, tag, detail, true, viaGw, false);
        }
        boolean viaGw = HomeGatewayStore.shouldProxyUrl(primary, gatewayLanIp, true, homeGatewayActive);
        if (viaGw) {
            String detail = httpProxyPort > 0
                    ? (primary + " → 127.0.0.1:" + httpProxyPort)
                    : primary;
            return new ResolvedEndpoint(primary, "在外 · 经回家代理", detail, false, true, false);
        }
        if (isLocalUrl(primary)) {
            return new ResolvedEndpoint(primary, "在外 · 内网地址不可直达",
                    "请开启回家网关，或在下方填写外网备用地址", false, false, true);
        }
        return new ResolvedEndpoint(primary, "在外 · 直连公网", primary, false, false, false);
    }

    static String serializeProviders(List<ProviderProfile> list) {
        List<Object> arr = new ArrayList<>();
        if (list != null) {
            for (ProviderProfile pr : list) {
                if (pr == null) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", pr.id);
                m.put("name", pr.name);
                m.put("baseUrl", pr.baseUrl);
                m.put("remoteBaseUrl", pr.remoteBaseUrl);
                m.put("activeModel", pr.activeModel);
                m.put("enabledModels", new ArrayList<>(pr.enabledModels));
                arr.add(m);
            }
        }
        return MiniJson.stringify(arr);
    }

    @SuppressWarnings("unchecked")
    static List<ProviderProfile> parseProviders(String json) {
        List<ProviderProfile> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            Object parsed = MiniJson.parse(json);
            if (!(parsed instanceof List)) return out;
            Set<String> seenIds = new LinkedHashSet<>();
            for (Object item : (List<Object>) parsed) {
                if (!(item instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) item;
                String id = MiniJson.optString(m, "id", "").trim();
                if (id.isEmpty()) id = "p_" + UUID.randomUUID().toString().substring(0, 8);
                if (!seenIds.add(id)) continue;
                String name = MiniJson.optString(m, "name", "");
                String baseUrl = MiniJson.optString(m, "baseUrl", "");
                String remoteBaseUrl = MiniJson.optString(m, "remoteBaseUrl", "");
                String activeModel = MiniJson.optString(m, "activeModel", "");
                List<String> enabled = new ArrayList<>();
                List<Object> emArr = MiniJson.optArray(m, "enabledModels");
                if (emArr != null) {
                    for (Object eo : emArr) {
                        if (eo instanceof String && !((String) eo).trim().isEmpty()) {
                            enabled.add(((String) eo).trim());
                        }
                    }
                }
                out.add(new ProviderProfile(id, name, baseUrl, remoteBaseUrl, activeModel, enabled));
            }
        } catch (Exception ignored) { }
        return out;
    }

    static final class Config {
        final String providerId;
        final String providerName;
        final String baseUrl;
        final String remoteBaseUrl;
        final String model;
        final List<String> enabledModels;
        final OpsApprovalGate.PolicyMode policyMode;
        final boolean attachPageContext;
        final int maxSteps;
        final double temperature;

        Config(String baseUrl,
               String model,
               OpsApprovalGate.PolicyMode policyMode,
               boolean attachPageContext,
               int maxSteps,
               double temperature) {
            this(DEFAULT_PROVIDER_ID, inferProviderName(baseUrl), baseUrl, "",
                    model, Collections.emptyList(), policyMode, attachPageContext, maxSteps, temperature);
        }

        Config(String baseUrl,
               String model,
               List<String> enabledModels,
               OpsApprovalGate.PolicyMode policyMode,
               boolean attachPageContext,
               int maxSteps,
               double temperature) {
            this(DEFAULT_PROVIDER_ID, inferProviderName(baseUrl), baseUrl, "",
                    model, enabledModels, policyMode, attachPageContext, maxSteps, temperature);
        }

        Config(String providerId,
               String providerName,
               String baseUrl,
               String remoteBaseUrl,
               String model,
               List<String> enabledModels,
               OpsApprovalGate.PolicyMode policyMode,
               boolean attachPageContext,
               int maxSteps,
               double temperature) {
            this.providerId = (providerId == null || providerId.trim().isEmpty()) ? DEFAULT_PROVIDER_ID : providerId.trim();
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
            this.remoteBaseUrl = remoteBaseUrl == null ? "" : remoteBaseUrl.trim();
            this.providerName = (providerName == null || providerName.trim().isEmpty())
                    ? inferProviderName(this.baseUrl) : providerName.trim();
            this.model = model == null ? "" : model.trim();
            Set<String> dedup = new LinkedHashSet<>();
            if (enabledModels != null) {
                for (String m : enabledModels) {
                    if (m != null && !m.trim().isEmpty()) dedup.add(m.trim());
                }
            }
            if (!this.model.isEmpty()) dedup.add(this.model);
            this.enabledModels = Collections.unmodifiableList(new ArrayList<>(dedup));
            this.policyMode = policyMode == null ? OpsApprovalGate.PolicyMode.STANDARD : policyMode;
            this.attachPageContext = attachPageContext;
            this.maxSteps = Math.max(1, Math.min(12, maxSteps));
            this.temperature = temperature;
        }

        Config withProvider(String newBaseUrl, OpsApprovalGate.PolicyMode newPolicy, boolean newAttachCtx) {
            return new Config(this.providerId, this.providerName, newBaseUrl, this.remoteBaseUrl,
                    this.model, this.enabledModels, newPolicy, newAttachCtx, this.maxSteps, this.temperature);
        }

        Config withProviderDetails(String newName, String newBaseUrl, String newRemoteBaseUrl,
                                   OpsApprovalGate.PolicyMode newPolicy, boolean newAttachCtx) {
            return new Config(this.providerId, newName, newBaseUrl, newRemoteBaseUrl,
                    this.model, this.enabledModels, newPolicy, newAttachCtx, this.maxSteps, this.temperature);
        }

        Config withActiveModel(String newModel) {
            String m = newModel == null ? "" : newModel.trim();
            List<String> next = new ArrayList<>(this.enabledModels);
            if (!m.isEmpty() && !next.contains(m)) next.add(m);
            return new Config(this.providerId, this.providerName, this.baseUrl, this.remoteBaseUrl,
                    m, next, this.policyMode, this.attachPageContext, this.maxSteps, this.temperature);
        }

        Config withModels(List<String> newModels, String newActiveModel) {
            return new Config(this.providerId, this.providerName, this.baseUrl, this.remoteBaseUrl,
                    newActiveModel, newModels, this.policyMode, this.attachPageContext, this.maxSteps, this.temperature);
        }

        String effectiveBaseUrl(boolean isAway) {
            return (isAway && !remoteBaseUrl.isEmpty()) ? remoteBaseUrl : baseUrl;
        }

        ResolvedEndpoint resolveEndpoint(boolean isAway, boolean homeGatewayActive,
                                         String gatewayLanIp, int httpProxyPort) {
            return OpsAgentConfigStore.resolveEndpoint(
                    baseUrl, remoteBaseUrl, isAway, homeGatewayActive, gatewayLanIp, httpProxyPort);
        }

        ProviderProfile toProviderProfile() {
            return new ProviderProfile(providerId, providerName, baseUrl, remoteBaseUrl, model, enabledModels);
        }

        boolean isLocalEndpoint() {
            return isLocalUrl(baseUrl);
        }
    }

    /** Pure-Java URL normalizer supporting /v1, bare host, or full /chat/completions. */
    static String normalizeChatCompletionsUrl(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Base URL 不能为空");
        }
        String u = rawBaseUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        String low = u.toLowerCase(Locale.ROOT);
        if (!low.startsWith("http://") && !low.startsWith("https://")) {
            throw new IllegalArgumentException("Base URL 必须以 http:// 或 https:// 开头");
        }
        if (low.endsWith("/chat/completions")) return u;
        if (low.endsWith("/models")) return u.substring(0, u.length() - "/models".length()) + "/chat/completions";
        if (low.endsWith("/v1") || low.matches(".*/v\\d+$")) return u + "/chat/completions";
        return u + "/v1/chat/completions";
    }

    /** Pure-Java URL normalizer for OpenAI-compatible GET /models discovery. */
    static String normalizeModelsUrl(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Base URL 不能为空");
        }
        String u = rawBaseUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        String low = u.toLowerCase(Locale.ROOT);
        if (!low.startsWith("http://") && !low.startsWith("https://")) {
            throw new IllegalArgumentException("Base URL 必须以 http:// 或 https:// 开头");
        }
        if (low.endsWith("/models")) return u;
        if (low.endsWith("/chat/completions")) {
            return u.substring(0, u.length() - "/chat/completions".length()) + "/models";
        }
        if (low.endsWith("/v1") || low.matches(".*/v\\d+$")) return u + "/models";
        return u + "/v1/models";
    }

    private final SharedPreferences prefs;
    private final File auditFile;
    private volatile String lastError = "";

    OpsAgentConfigStore(Context context, File homeDir) {
        this.prefs = context != null ? context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) : null;
        this.auditFile = homeDir != null ? new File(homeDir, AUDIT_FILE) : null;
    }

    String lastError() {
        return lastError;
    }

    private static String keyPrefFor(String providerId) {
        if (providerId == null || providerId.trim().isEmpty() || DEFAULT_PROVIDER_ID.equals(providerId.trim())) {
            return PREF_ENC_KEY;
        }
        return PREF_ENC_KEY + "_" + providerId.trim();
    }

    String activeProviderId() {
        if (prefs == null) return DEFAULT_PROVIDER_ID;
        String id = prefs.getString(PREF_ACTIVE_PROVIDER_ID, DEFAULT_PROVIDER_ID);
        return (id == null || id.trim().isEmpty()) ? DEFAULT_PROVIDER_ID : id.trim();
    }

    List<ProviderProfile> loadProviders() {
        if (prefs == null) {
            return Collections.singletonList(new ProviderProfile(
                    DEFAULT_PROVIDER_ID, "OpenAI", "https://api.openai.com/v1", "", "", Collections.emptyList()));
        }
        String rawJson = prefs.getString(PREF_PROVIDERS_JSON, "");
        List<ProviderProfile> parsed = parseProviders(rawJson);
        if (!parsed.isEmpty()) return parsed;

        String rawEnabled = prefs.getString(PREF_ENABLED_MODELS, "");
        List<String> enabled = new ArrayList<>();
        if (rawEnabled != null && !rawEnabled.isEmpty()) {
            for (String line : rawEnabled.split("\\r?\\n")) {
                String t = line.trim();
                if (!t.isEmpty()) enabled.add(t);
            }
        }
        String baseUrl = prefs.getString(PREF_BASE_URL, "https://api.openai.com/v1");
        String remoteUrl = prefs.getString(PREF_REMOTE_BASE_URL, "");
        String model = prefs.getString(PREF_MODEL, "");
        ProviderProfile migrated = new ProviderProfile(
                DEFAULT_PROVIDER_ID, inferProviderName(baseUrl), baseUrl, remoteUrl, model, enabled);
        return new ArrayList<>(Collections.singletonList(migrated));
    }

    void saveProviders(List<ProviderProfile> list, String activeId) {
        if (prefs == null || list == null || list.isEmpty()) return;
        ProviderProfile active = list.get(0);
        for (ProviderProfile pr : list) {
            if (pr.id.equals(activeId)) {
                active = pr;
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String m : active.enabledModels) {
            if (m != null && !m.trim().isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(m.trim());
            }
        }
        prefs.edit()
                .putString(PREF_PROVIDERS_JSON, serializeProviders(list))
                .putString(PREF_ACTIVE_PROVIDER_ID, active.id)
                .putString(PREF_BASE_URL, active.baseUrl)
                .putString(PREF_REMOTE_BASE_URL, active.remoteBaseUrl)
                .putString(PREF_MODEL, active.activeModel)
                .putString(PREF_ENABLED_MODELS, sb.toString())
                .apply();
    }

    ProviderProfile addNewProvider(String name, String baseUrl, String remoteBaseUrl) {
        String id = "p_" + UUID.randomUUID().toString().substring(0, 8);
        ProviderProfile np = new ProviderProfile(id, name, baseUrl, remoteBaseUrl, "", Collections.emptyList());
        upsertProvider(np, true);
        return np;
    }

    void upsertProvider(ProviderProfile profile, boolean makeActive) {
        if (profile == null) return;
        List<ProviderProfile> list = new ArrayList<>(loadProviders());
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(profile.id)) {
                list.set(i, profile);
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(profile);
        String nextActive = makeActive ? profile.id : activeProviderId();
        saveProviders(list, nextActive);
    }

    void setActiveProvider(String providerId) {
        List<ProviderProfile> list = loadProviders();
        for (ProviderProfile pr : list) {
            if (pr.id.equals(providerId)) {
                saveProviders(list, pr.id);
                return;
            }
        }
    }

    boolean deleteProvider(String providerId) {
        List<ProviderProfile> list = new ArrayList<>(loadProviders());
        if (list.size() <= 1) return false;
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(providerId)) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return false;
        list.remove(idx);
        clearApiKey(providerId);
        String curActive = activeProviderId();
        String nextActive = curActive.equals(providerId) ? list.get(0).id : curActive;
        saveProviders(list, nextActive);
        return true;
    }

    Config loadConfig() {
        if (prefs == null) {
            return new Config(DEFAULT_PROVIDER_ID, "OpenAI", "https://api.openai.com/v1", "", "",
                    Collections.emptyList(),
                    OpsApprovalGate.PolicyMode.STANDARD, true, 8, 0.2);
        }
        List<ProviderProfile> list = loadProviders();
        String activeId = activeProviderId();
        ProviderProfile active = list.get(0);
        for (ProviderProfile pr : list) {
            if (pr.id.equals(activeId)) {
                active = pr;
                break;
            }
        }
        return new Config(
                active.id,
                active.name,
                active.baseUrl,
                active.remoteBaseUrl,
                active.activeModel,
                active.enabledModels,
                OpsApprovalGate.PolicyMode.fromId(prefs.getString(PREF_POLICY, "standard")),
                prefs.getBoolean(PREF_ATTACH_CTX, true),
                prefs.getInt(PREF_MAX_STEPS, 8),
                0.2);
    }

    void saveConfig(Config cfg) {
        if (prefs == null || cfg == null) return;
        upsertProvider(cfg.toProviderProfile(), true);
        prefs.edit()
                .putString(PREF_POLICY, cfg.policyMode == OpsApprovalGate.PolicyMode.STRICT ? "strict" : "standard")
                .putBoolean(PREF_ATTACH_CTX, cfg.attachPageContext)
                .putInt(PREF_MAX_STEPS, cfg.maxSteps)
                .apply();
    }

    boolean hasApiKey() {
        return hasApiKey(activeProviderId());
    }

    boolean hasApiKey(String providerId) {
        return prefs != null && !prefs.getString(keyPrefFor(providerId), "").trim().isEmpty();
    }

    boolean isProviderConfigured(Config cfg) {
        if (cfg == null || cfg.baseUrl.isEmpty()) return false;
        return hasApiKey(cfg.providerId) || cfg.isLocalEndpoint();
    }

    boolean isReady(Config cfg) {
        return isProviderConfigured(cfg) && !cfg.model.isEmpty();
    }

    private SecretKey getOrCreateKey(boolean forceRecreate) throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        if (forceRecreate) {
            try { if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS); } catch (Exception ignored) { }
        } else {
            KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();
        kg.init(spec);
        return kg.generateKey();
    }

    boolean saveApiKey(char[] apiKey) {
        return saveApiKey(activeProviderId(), apiKey);
    }

    boolean saveApiKey(String providerId, char[] apiKey) {
        if (prefs == null) {
            lastError = "存储不可用";
            return false;
        }
        if (apiKey == null || apiKey.length == 0) {
            clearApiKey(providerId);
            return true;
        }
        byte[] plain = null;
        try {
            plain = SshCredentialVault.charsToUtf8(apiKey);
            SecretKey key;
            byte[] enc;
            try {
                key = getOrCreateKey(false);
                enc = SshCredentialVault.encryptWithKey(key, plain);
            } catch (Exception first) {
                key = getOrCreateKey(true);
                enc = SshCredentialVault.encryptWithKey(key, plain);
            }
            byte[] verify = SshCredentialVault.decryptWithKey(key, enc);
            boolean match = Arrays.equals(plain, verify);
            Arrays.fill(verify, (byte) 0);
            if (!match) {
                lastError = "加密回环校验失败";
                return false;
            }
            String b64 = SshCredentialVault.encodeBlob(enc);
            boolean ok = prefs.edit().putString(keyPrefFor(providerId), b64).commit();
            lastError = ok ? "" : "SharedPreferences 落盘失败";
            return ok;
        } catch (Exception ex) {
            lastError = ex.getClass().getSimpleName() + ": " + (ex.getMessage() == null ? "" : ex.getMessage());
            return false;
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    String loadApiKey() {
        return loadApiKey(activeProviderId());
    }

    String loadApiKey(String providerId) {
        if (prefs == null) return "";
        String b64 = prefs.getString(keyPrefFor(providerId), "").trim();
        if (b64.isEmpty()) return "";
        byte[] dec = null;
        try {
            SecretKey key = getOrCreateKey(false);
            dec = SshCredentialVault.decryptWithKey(key, SshCredentialVault.decodeBlob(b64));
            return new String(dec, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            lastError = ex.getClass().getSimpleName();
            return "";
        } finally {
            if (dec != null) Arrays.fill(dec, (byte) 0);
        }
    }

    void clearApiKey() {
        clearApiKey(activeProviderId());
    }

    void clearApiKey(String providerId) {
        if (prefs != null) prefs.edit().remove(keyPrefFor(providerId)).commit();
    }

    private static String mcpTokenPrefFor(String serverId) {
        String slug = McpServerStore.sanitizeSlug(serverId);
        return PREF_MCP_TOK_PREFIX + (slug.isEmpty() ? "default" : slug);
    }

    boolean hasMcpToken(String serverId) {
        return prefs != null && !prefs.getString(mcpTokenPrefFor(serverId), "").trim().isEmpty();
    }

    boolean setMcpToken(String serverId, String token) {
        if (prefs == null) {
            lastError = "存储不可用";
            return false;
        }
        if (token == null || token.trim().isEmpty()) {
            clearMcpToken(serverId);
            return true;
        }
        char[] chars = token.trim().toCharArray();
        byte[] plain = null;
        try {
            plain = SshCredentialVault.charsToUtf8(chars);
            SecretKey key;
            byte[] enc;
            try {
                key = getOrCreateKey(false);
                enc = SshCredentialVault.encryptWithKey(key, plain);
            } catch (Exception first) {
                key = getOrCreateKey(true);
                enc = SshCredentialVault.encryptWithKey(key, plain);
            }
            byte[] verify = SshCredentialVault.decryptWithKey(key, enc);
            boolean match = Arrays.equals(plain, verify);
            Arrays.fill(verify, (byte) 0);
            if (!match) {
                lastError = "MCP Token 加密回环校验失败";
                return false;
            }
            String b64 = SshCredentialVault.encodeBlob(enc);
            boolean ok = prefs.edit().putString(mcpTokenPrefFor(serverId), b64).commit();
            lastError = ok ? "" : "MCP Token 落盘失败";
            return ok;
        } catch (Exception ex) {
            lastError = ex.getClass().getSimpleName() + ": " + (ex.getMessage() == null ? "" : ex.getMessage());
            return false;
        } finally {
            Arrays.fill(chars, '\0');
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    String getMcpToken(String serverId) {
        if (prefs == null) return "";
        String b64 = prefs.getString(mcpTokenPrefFor(serverId), "").trim();
        if (b64.isEmpty()) return "";
        byte[] dec = null;
        try {
            SecretKey key = getOrCreateKey(false);
            dec = SshCredentialVault.decryptWithKey(key, SshCredentialVault.decodeBlob(b64));
            return new String(dec, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            lastError = ex.getClass().getSimpleName();
            return "";
        } finally {
            if (dec != null) Arrays.fill(dec, (byte) 0);
        }
    }

    void clearMcpToken(String serverId) {
        if (prefs != null) prefs.edit().remove(mcpTokenPrefFor(serverId)).commit();
    }

    McpServerStore.TokenVault asMcpTokenVault() {
        return new McpServerStore.TokenVault() {
            @Override public boolean hasToken(String serverId) { return hasMcpToken(serverId); }
            @Override public String getToken(String serverId) { return getMcpToken(serverId); }
            @Override public void setToken(String serverId, String token) { setMcpToken(serverId, token); }
            @Override public void clearToken(String serverId) { clearMcpToken(serverId); }
        };
    }

    String getOpenWebUiLanUrl() {
        if (prefs == null) return DEFAULT_OPENWEBUI_LAN_URL;
        String u = prefs.getString(PREF_OPENWEBUI_LAN_URL, DEFAULT_OPENWEBUI_LAN_URL);
        return (u == null || u.trim().isEmpty()) ? DEFAULT_OPENWEBUI_LAN_URL : u.trim();
    }

    void setOpenWebUiLanUrl(String url) {
        if (prefs == null) return;
        String clean = (url == null || url.trim().isEmpty()) ? DEFAULT_OPENWEBUI_LAN_URL : url.trim();
        prefs.edit().putString(PREF_OPENWEBUI_LAN_URL, clean).apply();
    }

    String getOpenWebUiRemoteUrl() {
        if (prefs == null) return DEFAULT_OPENWEBUI_REMOTE_URL;
        String u = prefs.getString(PREF_OPENWEBUI_REMOTE_URL, DEFAULT_OPENWEBUI_REMOTE_URL);
        return (u == null || u.trim().isEmpty()) ? DEFAULT_OPENWEBUI_REMOTE_URL : u.trim();
    }

    void setOpenWebUiRemoteUrl(String url) {
        if (prefs == null) return;
        String clean = (url == null || url.trim().isEmpty()) ? DEFAULT_OPENWEBUI_REMOTE_URL : url.trim();
        prefs.edit().putString(PREF_OPENWEBUI_REMOTE_URL, clean).apply();
    }

    void saveWindowGeometry(int x, int y, int width, int height) {
        if (prefs == null) return;
        prefs.edit().putString(PREF_WIN_GEO, x + "," + y + "," + width + "," + height).apply();
    }

    int[] loadWindowGeometry() {
        if (prefs == null) return null;
        String raw = prefs.getString(PREF_WIN_GEO, "");
        if (raw == null || raw.trim().isEmpty()) return null;
        String[] parts = raw.trim().split(",");
        if (parts.length != 4) return null;
        try {
            return new int[]{
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()),
                    Integer.parseInt(parts[3].trim())
            };
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    void saveBubblePos(int x, int y) {
        if (prefs == null) return;
        prefs.edit().putString(PREF_BUBBLE_POS, x + "," + y).apply();
    }

    int[] loadBubblePos() {
        if (prefs == null) return null;
        String raw = prefs.getString(PREF_BUBBLE_POS, "");
        if (raw == null || raw.trim().isEmpty()) return null;
        String[] parts = raw.trim().split(",");
        if (parts.length != 2) return null;
        try {
            return new int[]{
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim())
            };
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    void clearWindowAndBubbleGeometry() {
        if (prefs == null) return;
        prefs.edit().remove(PREF_WIN_GEO).remove(PREF_BUBBLE_POS).apply();
    }

    boolean isEdgeSnapEnabled() {
        return prefs == null || prefs.getBoolean(PREF_EDGE_SNAP, true);
    }

    void setEdgeSnapEnabled(boolean enabled) {
        if (prefs != null) prefs.edit().putBoolean(PREF_EDGE_SNAP, enabled).apply();
    }

    boolean isImeAvoidEnabled() {
        return prefs == null || prefs.getBoolean(PREF_IME_AVOID, true);
    }

    void setImeAvoidEnabled(boolean enabled) {
        if (prefs != null) prefs.edit().putBoolean(PREF_IME_AVOID, enabled).apply();
    }

    static List<String> defaultQuickPhrases() {
        List<String> list = new ArrayList<>();
        list.add("巡检当前节点负载、内存与磁盘水位");
        list.add("查看最近异常退出的容器及日志");
        list.add("排查当前节点 failed systemd 单元原因");
        list.add("总结当前页面信息并给出优化建议");
        return list;
    }

    List<String> loadQuickPhrases() {
        if (prefs == null || !prefs.contains(PREF_QUICK_PHRASES)) {
            return defaultQuickPhrases();
        }
        String raw = prefs.getString(PREF_QUICK_PHRASES, "");
        if (raw == null || raw.trim().isEmpty()) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    void saveQuickPhrases(List<String> phrases) {
        if (prefs == null) return;
        StringBuilder sb = new StringBuilder();
        if (phrases != null) {
            for (String p : phrases) {
                if (p == null) continue;
                String t = p.replace('\n', ' ').replace('\r', ' ').trim();
                if (t.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(t);
            }
        }
        prefs.edit().putString(PREF_QUICK_PHRASES, sb.toString()).apply();
    }

    synchronized void appendAudit(String nodeId, String toolName, String riskLabel, String decision, String summary) {
        if (auditFile == null) return;
        try {
            File parent = auditFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
            String clean = OpsPageContext.redactSecrets(summary == null ? "" : summary)
                    .replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
            if (clean.length() > 180) clean = clean.substring(0, 180) + "…";
            String line = ts + "\t" + safeCell(nodeId) + "\t" + safeCell(toolName)
                    + "\t" + safeCell(riskLabel) + "\t" + safeCell(decision) + "\t" + clean + "\n";
            List<String> lines = auditFile.isFile()
                    ? new ArrayList<>(Files.readAllLines(auditFile.toPath(), StandardCharsets.UTF_8))
                    : new ArrayList<>();
            lines.add(line.trim());
            while (lines.size() > MAX_AUDIT_LINES) lines.remove(0);
            StringBuilder out = new StringBuilder();
            for (String l : lines) out.append(l).append('\n');
            Files.write(auditFile.toPath(), out.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (Exception ignored) { }
    }

    synchronized List<String> recentAudit(int limit) {
        if (auditFile == null || !auditFile.isFile()) return Collections.emptyList();
        try {
            List<String> all = Files.readAllLines(auditFile.toPath(), StandardCharsets.UTF_8);
            int max = Math.max(1, limit);
            int start = Math.max(0, all.size() - max);
            List<String> out = new ArrayList<>();
            for (int i = all.size() - 1; i >= start; i--) {
                String l = all.get(i).trim();
                if (!l.isEmpty()) out.add(l.replace('\t', ' '));
            }
            return out;
        } catch (Exception ex) {
            return Collections.emptyList();
        }
    }

    private static String safeCell(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }
}
