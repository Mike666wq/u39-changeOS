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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
    private static final String PREF_MODEL = "model";
    private static final String PREF_ENABLED_MODELS = "enabled_models";
    private static final String PREF_POLICY = "policy_mode";
    private static final String PREF_ATTACH_CTX = "attach_page_ctx";
    private static final String PREF_MAX_STEPS = "max_steps";
    private static final String PREF_ENC_KEY = "api_key_enc";
    private static final String PREF_WIN_GEO = "win_geometry";
    private static final String PREF_BUBBLE_POS = "bubble_pos";
    private static final String PREF_EDGE_SNAP = "edge_snap";
    private static final String PREF_IME_AVOID = "ime_avoid";
    private static final String PREF_QUICK_PHRASES = "quick_phrases";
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

    static final class Config {
        final String baseUrl;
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
            this(baseUrl, model, Collections.emptyList(), policyMode, attachPageContext, maxSteps, temperature);
        }

        Config(String baseUrl,
               String model,
               List<String> enabledModels,
               OpsApprovalGate.PolicyMode policyMode,
               boolean attachPageContext,
               int maxSteps,
               double temperature) {
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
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
            return new Config(newBaseUrl, this.model, this.enabledModels, newPolicy, newAttachCtx, this.maxSteps, this.temperature);
        }

        Config withActiveModel(String newModel) {
            String m = newModel == null ? "" : newModel.trim();
            List<String> next = new ArrayList<>(this.enabledModels);
            if (!m.isEmpty() && !next.contains(m)) next.add(m);
            return new Config(this.baseUrl, m, next, this.policyMode, this.attachPageContext, this.maxSteps, this.temperature);
        }

        Config withModels(List<String> newModels, String newActiveModel) {
            return new Config(this.baseUrl, newActiveModel, newModels, this.policyMode, this.attachPageContext, this.maxSteps, this.temperature);
        }

        boolean isLocalEndpoint() {
            String low = baseUrl.toLowerCase(Locale.ROOT);
            return low.contains("://127.0.0.1") || low.contains("://localhost")
                    || low.contains("://192.168.") || low.contains("://10.")
                    || low.matches("^https?://172\\.(1[6-9]|2[0-9]|3[01])\\..*");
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

    Config loadConfig() {
        if (prefs == null) {
            return new Config("https://api.openai.com/v1", "",
                    Collections.emptyList(),
                    OpsApprovalGate.PolicyMode.STANDARD, true, 8, 0.2);
        }
        String rawEnabled = prefs.getString(PREF_ENABLED_MODELS, "");
        List<String> enabled = new ArrayList<>();
        if (rawEnabled != null && !rawEnabled.isEmpty()) {
            for (String line : rawEnabled.split("\\r?\\n")) {
                String t = line.trim();
                if (!t.isEmpty()) enabled.add(t);
            }
        }
        return new Config(
                prefs.getString(PREF_BASE_URL, "https://api.openai.com/v1"),
                prefs.getString(PREF_MODEL, ""),
                enabled,
                OpsApprovalGate.PolicyMode.fromId(prefs.getString(PREF_POLICY, "standard")),
                prefs.getBoolean(PREF_ATTACH_CTX, true),
                prefs.getInt(PREF_MAX_STEPS, 8),
                0.2);
    }

    void saveConfig(Config cfg) {
        if (prefs == null || cfg == null) return;
        StringBuilder sb = new StringBuilder();
        for (String m : cfg.enabledModels) {
            if (m != null && !m.trim().isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(m.trim());
            }
        }
        prefs.edit()
                .putString(PREF_BASE_URL, cfg.baseUrl)
                .putString(PREF_MODEL, cfg.model)
                .putString(PREF_ENABLED_MODELS, sb.toString())
                .putString(PREF_POLICY, cfg.policyMode == OpsApprovalGate.PolicyMode.STRICT ? "strict" : "standard")
                .putBoolean(PREF_ATTACH_CTX, cfg.attachPageContext)
                .putInt(PREF_MAX_STEPS, cfg.maxSteps)
                .apply();
    }

    boolean hasApiKey() {
        return prefs != null && !prefs.getString(PREF_ENC_KEY, "").trim().isEmpty();
    }

    boolean isProviderConfigured(Config cfg) {
        if (cfg == null || cfg.baseUrl.isEmpty()) return false;
        return hasApiKey() || cfg.isLocalEndpoint();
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
        if (prefs == null) {
            lastError = "存储不可用";
            return false;
        }
        if (apiKey == null || apiKey.length == 0) {
            clearApiKey();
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
            boolean ok = prefs.edit().putString(PREF_ENC_KEY, b64).commit();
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
        if (prefs == null) return "";
        String b64 = prefs.getString(PREF_ENC_KEY, "").trim();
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
        if (prefs != null) prefs.edit().remove(PREF_ENC_KEY).commit();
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
