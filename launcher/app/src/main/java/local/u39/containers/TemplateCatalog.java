package local.u39.containers;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * 2.0 Versioned ARM64 Compose Template Ecosystem.
 * Ships curated ARM64 templates with explicit version, memory estimate, and SHA-256,
 * plus user-saved versioned templates (auto-incrementing v1 -> v2 -> v3).
 */
final class TemplateCatalog {
    static final class TemplateEntry {
        final String id;
        final String version;
        final String name;
        final String category;
        final String arch;
        final int minMemMb;
        final String summary;
        final String yaml;
        final String sha256;
        final boolean builtin;

        TemplateEntry(String id, String version, String name, String category, String arch,
                      int minMemMb, String summary, String yaml, boolean builtin) {
            this.id = id;
            this.version = version;
            this.name = name;
            this.category = category;
            this.arch = arch;
            this.minMemMb = minMemMb;
            this.summary = summary;
            this.yaml = yaml;
            this.sha256 = FileGuard.sha256Hex(yaml.getBytes(StandardCharsets.UTF_8));
            this.builtin = builtin;
        }
    }

    /** v6.7.3 Structured environment variable specification for guided template setup. */
    static final class EnvVarSpec {
        final String key;
        final String label;
        final boolean required;
        final boolean secret;
        final String defaultValue;
        final String howToGet;

        EnvVarSpec(String key, String label, boolean required, boolean secret,
                   String defaultValue, String howToGet) {
            this.key = key;
            this.label = label;
            this.required = required;
            this.secret = secret;
            this.defaultValue = defaultValue == null ? "" : defaultValue;
            this.howToGet = howToGet == null ? "" : howToGet;
        }
    }

    private static final Map<String, EnvVarSpec> KNOWN_ENV_SPECS = buildKnownEnvSpecs();

    private static Map<String, EnvVarSpec> buildKnownEnvSpecs() {
        Map<String, EnvVarSpec> m = new LinkedHashMap<>();
        m.put("TUNNEL_TOKEN", new EnvVarSpec(
                "TUNNEL_TOKEN", "Cloudflare 隧道令牌", true, true, "",
                "获取方式：登录 Cloudflare Zero Trust 控制台 → Networks → Tunnels → 创建隧道，复制安装命令里 --token 后面的长字符串（eyJ...）。"));
        m.put("TS_AUTHKEY", new EnvVarSpec(
                "TS_AUTHKEY", "Tailscale 预授权密钥", true, true, "",
                "获取方式：登录 Tailscale Admin Console → Settings → Keys → Generate auth key（形如 tskey-auth-...），建议勾选 Reusable。"));
        m.put("CODE_SERVER_PASSWORD", new EnvVarSpec(
                "CODE_SERVER_PASSWORD", "VS Code 网页登录密码", false, true, "u39dev",
                "作用：浏览器访问 code-server（默认端口 18080）时的登录密码；留空则使用默认密码 u39dev，建议改为自定义密码。"));
        m.put("WEBDAV_USER", new EnvVarSpec(
                "WEBDAV_USER", "WebDAV 登录用户名", false, false, "u39",
                "作用：MT 管理器 / 文件 App 连接本地 127.0.0.1:18085 时使用的账号名，默认 u39。"));
        m.put("WEBDAV_PASS", new EnvVarSpec(
                "WEBDAV_PASS", "WebDAV 登录密码", false, true, "change-me",
                "作用：MT 管理器 / 文件 App 连接本地 WebDAV 时的密码，默认 change-me，建议改为自己的密码。"));
        m.put("OPENAI_API_KEY", new EnvVarSpec(
                "OPENAI_API_KEY", "OpenAI / 兼容中转 API Key", false, true, "",
                "获取方式：OpenAI 平台（platform.openai.com）或兼容中转站生成的 sk-... 密钥；留空可在进入容器后补填。"));
        m.put("ANTHROPIC_API_KEY", new EnvVarSpec(
                "ANTHROPIC_API_KEY", "Anthropic Claude API Key", false, true, "",
                "获取方式：Anthropic Console（console.anthropic.com）生成的 sk-ant-... 密钥，或填写兼容中转密钥。"));
        m.put("DEEPSEEK_API_KEY", new EnvVarSpec(
                "DEEPSEEK_API_KEY", "DeepSeek API Key", false, true, "",
                "获取方式：DeepSeek 开放平台（platform.deepseek.com）→ API Keys 创建并复制 sk-... 密钥。"));
        m.put("GEMINI_API_KEY", new EnvVarSpec(
                "GEMINI_API_KEY", "Google Gemini API Key", false, true, "",
                "获取方式：Google AI Studio（aistudio.google.com/apikey）创建免费/付费 API Key（AIza...）。"));
        m.put("DASHSCOPE_API_KEY", new EnvVarSpec(
                "DASHSCOPE_API_KEY", "阿里百炼 / 通义千问 API Key", false, true, "",
                "获取方式：阿里云百炼控制台（bailian.console.aliyun.com）→ API-KEY 管理创建并复制 sk-... 密钥。"));
        m.put("API_BASE_URL", new EnvVarSpec(
                "API_BASE_URL", "自定义 API 中转地址", false, false, "",
                "作用：使用官方接口时直接留空；若使用第三方兼容中转站，填写类似 https://your-proxy.example/v1 的地址。"));
        m.put("MODEL_NAME", new EnvVarSpec(
                "MODEL_NAME", "默认模型名称", false, false, "",
                "作用：指定 Agent 默认调用的模型 ID（如 gpt-4.1-mini、deepseek-chat、claude-sonnet-4-20250514），可随时修改。"));
        m.put("TZ", new EnvVarSpec(
                "TZ", "容器时区", false, false, "Asia/Shanghai",
                "作用：决定容器日志与定时任务的本地时间，国内建议保持 Asia/Shanghai。"));
        m.put("PUID", new EnvVarSpec(
                "PUID", "容器运行用户 UID", false, false, "1000",
                "作用：LinuxServer.io 系列镜像用于映射挂载目录文件属主，默认 1000 即可。"));
        m.put("PGID", new EnvVarSpec(
                "PGID", "容器运行用户组 GID", false, false, "1000",
                "作用：LinuxServer.io 系列镜像用于映射挂载目录属组，默认 1000 即可。"));
        m.put("POSTGRES_PASSWORD", new EnvVarSpec(
                "POSTGRES_PASSWORD", "PostgreSQL 数据库密码", true, true, "",
                "作用：PostgreSQL 首次初始化时的超级用户密码，建议点击「随机密码」生成 16 位强密码。"));
        m.put("MYSQL_ROOT_PASSWORD", new EnvVarSpec(
                "MYSQL_ROOT_PASSWORD", "MySQL / MariaDB Root 密码", true, true, "",
                "作用：数据库首次初始化时的 root 密码，建议点击「随机密码」生成强密码。"));
        m.put("REDIS_PASSWORD", new EnvVarSpec(
                "REDIS_PASSWORD", "Redis 访问密码", false, true, "",
                "作用：为 Redis 设置认证密码（requirepass），防止局域网未授权访问。"));
        m.put("ADMIN_TOKEN", new EnvVarSpec(
                "ADMIN_TOKEN", "Vaultwarden 管理后台令牌", false, true, "",
                "作用：用于登录 /admin 管理页控制注册与邮件设置；留空则关闭管理页，建议点「随机强密码」生成并妥善保存。"));
        m.put("SIGNUPS_ALLOWED", new EnvVarSpec(
                "SIGNUPS_ALLOWED", "是否允许新用户注册", false, false, "true",
                "作用：首次使用保持 true 以便注册自己的主账号；注册完成后可改为 false 防止他人注册。"));
        m.put("ND_SCANSCHEDULE", new EnvVarSpec(
                "ND_SCANSCHEDULE", "Navidrome 曲库扫描周期", false, false, "1h",
                "作用：自动扫描 /persist/music 新增歌曲的频率，默认 1h（每小时），可改为 30m 或 0（仅手动扫描）。"));
        m.put("ND_LOGLEVEL", new EnvVarSpec(
                "ND_LOGLEVEL", "Navidrome 日志级别", false, false, "info",
                "作用：可选 error / warn / info / debug，日常运行保持 info 即可。"));
        m.put("USER_UID", new EnvVarSpec(
                "USER_UID", "Gitea 容器运行用户 UID", false, false, "1000",
                "作用：映射 /persist/gitea 数据目录的文件属主 UID，默认 1000。"));
        m.put("USER_GID", new EnvVarSpec(
                "USER_GID", "Gitea 容器运行用户组 GID", false, false, "1000",
                "作用：映射 /persist/gitea 数据目录的文件属组 GID，默认 1000。"));
        m.put("REGISTRY_PORT", new EnvVarSpec(
                "REGISTRY_PORT", "私有镜像仓库客体监听端口", false, false, "5000",
                "作用：registry:2 在 UML 虚拟机内监听的端口，默认 5000（本机 127.0.0.1:5000 免 HTTPS 可直接推拉）。"));
        m.put("REGISTRY_STORAGE_DELETE_ENABLED", new EnvVarSpec(
                "REGISTRY_STORAGE_DELETE_ENABLED", "允许删除仓库镜像标签", false, false, "true",
                "作用：开启后支持在「私有仓库」标签页按 Digest 删除镜像并配合 GC 回收磁盘空间。"));
        m.put("BUILDER_EXTRA_PKGS", new EnvVarSpec(
                "BUILDER_EXTRA_PKGS", "编译环境容器预装工具包", false, false, "git curl bash jq ca-certificates",
                "作用：u39-arm64-builder 启动时通过 apk 安装的基础工具，可按需追加 go、nodejs、npm、python3 等。"));
        return Collections.unmodifiableMap(m);
    }

    /** Generate a URL- and shell-safe random strong password (no ambiguous 0/O/1/l/I). */
    static String generateStrongPassword(int len) {
        final String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
        int n = Math.max(8, Math.min(64, len));
        java.security.SecureRandom rng = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(alphabet.charAt(rng.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /** Return required variable keys whose submitted values (and defaults) are empty. */
    static List<String> findMissingRequired(List<EnvVarSpec> specs, Map<String, String> values) {
        List<String> missing = new ArrayList<>();
        if (specs == null) return missing;
        for (EnvVarSpec s : specs) {
            if (!s.required) continue;
            String v = values == null ? null : values.get(s.key);
            if ((v == null || v.trim().isEmpty()) && s.defaultValue.isEmpty()) {
                missing.add(s.key);
            }
        }
        return missing;
    }

    /** Append only newly detected YAML env vars to an existing .env without overwriting existing entries. */
    static String mergeMissingEnvVars(String existingEnv, String templateName, List<EnvVarSpec> specs) {
        String base = existingEnv == null ? "" : existingEnv.replace("\r\n", "\n").replace('\r', '\n');
        if (specs == null || specs.isEmpty()) return base;
        Set<String> present = new HashSet<>();
        for (String line : base.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int eq = t.indexOf('=');
            if (eq > 0) present.add(t.substring(0, eq).trim());
        }
        List<EnvVarSpec> missing = new ArrayList<>();
        for (EnvVarSpec s : specs) {
            if (!present.contains(s.key)) missing.add(s);
        }
        if (missing.isEmpty()) return base;
        StringBuilder sb = new StringBuilder(base);
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
        if (sb.length() > 0) sb.append('\n');
        sb.append(buildEnvContent(templateName, missing, null));
        return sb.toString();
    }

    /** Collect distinct template categories prefixed with "全部" for UI filtering. */
    static List<String> collectCategories(List<TemplateEntry> list) {
        List<String> cats = new ArrayList<>();
        cats.add("全部");
        if (list == null) return cats;
        Set<String> seen = new LinkedHashSet<>();
        for (TemplateEntry e : list) {
            if (e != null && e.category != null && !e.category.trim().isEmpty()) {
                seen.add(e.category.trim());
            }
        }
        cats.addAll(seen);
        return cats;
    }

    /** Extract ${VAR} or ${VAR:-default} placeholders from any Compose YAML and enrich with Chinese guides. */
    static List<EnvVarSpec> extractYamlEnvSpecs(String yaml) {
        List<EnvVarSpec> out = new ArrayList<>();
        if (yaml == null || yaml.isEmpty()) return out;
        Set<String> seen = new LinkedHashSet<>();
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)(?::-([^}]*))?\\}")
                .matcher(yaml);
        while (matcher.find()) {
            String key = matcher.group(1);
            String yamlDef = matcher.group(2);
            if (!seen.add(key)) continue;
            EnvVarSpec known = KNOWN_ENV_SPECS.get(key);
            if (known != null) {
                String defVal = (yamlDef != null && !yamlDef.isEmpty()) ? yamlDef : known.defaultValue;
                out.add(new EnvVarSpec(known.key, known.label, known.required, known.secret, defVal, known.howToGet));
            } else {
                boolean hasDef = yamlDef != null && !yamlDef.isEmpty();
                boolean looksSecret = key.contains("TOKEN") || key.contains("KEY") || key.contains("PASS") || key.contains("SECRET");
                out.add(new EnvVarSpec(
                        key, key, !hasDef, looksSecret, hasDef ? yamlDef : "",
                        hasDef ? ("模板自定义变量（默认值：" + yamlDef + "，按需修改）。")
                                : "模板自定义变量，请根据镜像文档填写对应值。"));
            }
        }
        return Collections.unmodifiableList(out);
    }

    static List<EnvVarSpec> envSpecsForTemplate(TemplateEntry entry) {
        return entry == null ? Collections.emptyList() : extractYamlEnvSpecs(entry.yaml);
    }

    static String summarizeEnvRequirements(TemplateEntry entry) {
        List<EnvVarSpec> specs = envSpecsForTemplate(entry);
        if (specs.isEmpty()) return "环境变量：无需配置（开箱即用）";
        StringBuilder sb = new StringBuilder("环境变量：");
        for (int i = 0; i < specs.size(); i++) {
            EnvVarSpec s = specs.get(i);
            if (i > 0) sb.append("、");
            sb.append(s.key).append(s.required ? "（必填）"
                    : (s.defaultValue.isEmpty() ? "（可选）" : "（默认 " + s.defaultValue + "）"));
        }
        return sb.toString();
    }

    static String buildEnvContent(String templateName, List<EnvVarSpec> specs, Map<String, String> values) {
        if (specs == null || specs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(templateName == null ? "模板" : templateName).append(" 环境变量配置（chmod 600 隔离保存）\n");
        for (EnvVarSpec s : specs) {
            sb.append("# ").append(s.label).append(s.required ? " [必填]" : " [可选]");
            if (!s.howToGet.isEmpty()) sb.append(" - ").append(s.howToGet);
            sb.append("\n");
            String v = values == null ? null : values.get(s.key);
            if (v == null || v.trim().isEmpty()) v = s.defaultValue;
            else v = v.trim();
            sb.append(s.key).append("=").append(v).append("\n");
        }
        return sb.toString();
    }

    static String buildEnvGuideText(List<EnvVarSpec> specs) {
        if (specs == null || specs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("当前 YAML 检测到以下环境变量：\n");
        for (EnvVarSpec s : specs) {
            sb.append("• ").append(s.key).append("（").append(s.label)
              .append(s.required ? " · 必填" : (s.defaultValue.isEmpty() ? " · 可选" : " · 默认 " + s.defaultValue))
              .append("）：").append(s.howToGet).append("\n");
        }
        return sb.toString().trim();
    }

    private final File templatesDir;
    private final File registryFile;

    TemplateCatalog(File home) {
        this.templatesDir = new File(home, "templates");
        this.registryFile = new File(templatesDir, "registry.tsv");
    }

    static List<TemplateEntry> builtinTemplates() {
        List<TemplateEntry> list = new ArrayList<>();
        list.add(new TemplateEntry(
                "nginx-static", "v2.0.0", "Nginx 静态站点（命名卷）", "Web", "linux/arm64", 64,
                "离线可用，内置 nginx:alpine 映射到 18080，数据保存在命名卷 site_html",
                "services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports: [\"18080:80\"]\n    volumes: [\"site_html:/usr/share/nginx/html\"]\nvolumes:\n  site_html: {}\n",
                true));
        list.add(new TemplateEntry(
                "nginx-bind-www", "v2.0.0", "Nginx 静态站点（/persist/www）", "Web", "linux/arm64", 64,
                "直接托管持久盘 /persist/www 目录，可在数据卷文件管理器实时编辑 HTML",
                "services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports: [\"18080:80\"]\n    volumes: [\"/persist/www:/usr/share/nginx/html\"]\n",
                true));
        list.add(new TemplateEntry(
                "busybox-http", "v2.0.0", "BusyBox 轻量 HTTP 测试", "工具", "linux/arm64", 32,
                "极低内存占用（约 32 MiB），适合快速验证多端口与网络转发",
                "services:\n  httpd:\n    image: busybox:1.37.0\n    restart: unless-stopped\n    command: [\"httpd\", \"-f\", \"-p\", \"8080\", \"-h\", \"/www\"]\n    ports: [\"18080:8080\"]\n    volumes: [\"/persist/www:/www\"]\n",
                true));
        list.add(new TemplateEntry(
                "memos-notes", "v2.0.0", "Memos 轻量个人笔记", "笔记", "linux/arm64", 192,
                "GitHub 热门 ARM64 笔记服务（需联网拉取 ghcr.io/usememos/memos:stable）",
                "services:\n  memos:\n    image: ghcr.io/usememos/memos:stable\n    restart: unless-stopped\n    ports: [\"18080:5230\"]\n    volumes: [\"/persist/memos:/var/opt/memos\"]\n",
                true));
        list.add(new TemplateEntry(
                "uptime-kuma", "v2.0.0", "Uptime Kuma 服务状态监控", "监控", "linux/arm64", 256,
                "自托管网站/端口可用性监控面板（需联网拉取 louislam/uptime-kuma:1）",
                "services:\n  uptime-kuma:\n    image: louislam/uptime-kuma:1\n    restart: unless-stopped\n    ports: [\"18080:3001\"]\n    volumes: [\"/persist/uptime-kuma:/app/data\"]\n",
                true));
        list.add(new TemplateEntry(
                "filebrowser", "v2.0.0", "FileBrowser 网页文件管理", "文件", "linux/arm64", 128,
                "浏览器访问 /persist 文件目录（需联网拉取 filebrowser/filebrowser:latest）",
                "services:\n  filebrowser:\n    image: filebrowser/filebrowser:latest\n    restart: unless-stopped\n    ports: [\"18080:80\"]\n    volumes: [\"/persist:/srv\"]\n",
                true));
        list.add(new TemplateEntry(
                "cloudflare-tunnel", "v6.4.0", "Cloudflare Tunnel 安全外网穿透", "远程访问", "linux/arm64", 64,
                "无需公网 IP 安全暴露本机 Memos/FileBrowser，请在环境变量或 .env 中填入 TUNNEL_TOKEN",
                "services:\n  cloudflared:\n    image: cloudflare/cloudflared:latest\n    restart: unless-stopped\n    network_mode: host\n    command: [\"tunnel\", \"--no-autoupdate\", \"run\"]\n    environment:\n      - TUNNEL_TOKEN=${TUNNEL_TOKEN:-}\n",
                true));
        list.add(new TemplateEntry(
                "tailscale-node", "v6.4.0", "Tailscale 异地组网（用户态免 TUN）", "远程访问", "linux/arm64", 96,
                "以 TS_USERSPACE=true 用户态运行（适配免 Root UML 内核），需提供 TS_AUTHKEY",
                "services:\n  tailscale:\n    image: tailscale/tailscale:stable\n    restart: unless-stopped\n    network_mode: host\n    environment:\n      - TS_USERSPACE=true\n      - TS_STATE_DIR=/var/lib/tailscale\n      - TS_AUTHKEY=${TS_AUTHKEY:-}\n    volumes: [\"/persist/tailscale:/var/lib/tailscale\"]\n",
                true));
        list.add(new TemplateEntry(
                "code-server-ide", "v6.5.0", "code-server 浏览器 VS Code IDE", "开发", "linux/arm64", 384,
                "ARM64 浏览器端 VS Code，挂载 /persist/workspace 并预设 512m/2.0核 限额，可在 .env 设置 CODE_SERVER_PASSWORD",
                "services:\n  code-server:\n    image: lscr.io/linuxserver/code-server:latest\n    restart: unless-stopped\n    mem_limit: 512m\n    cpus: 2.0\n    ports: [\"18080:8443\"]\n    environment:\n      - PUID=1000\n      - PGID=1000\n      - TZ=Asia/Shanghai\n      - PASSWORD=${CODE_SERVER_PASSWORD:-u39dev}\n    volumes:\n      - /persist/workspace:/config/workspace\n      - /persist/apps/code-server:/config\n",
                true));
        list.add(new TemplateEntry(
                "local-webdav-bridge", "v6.7.0", "本地 WebDAV 文件桥接（仅回环）", "文件互通", "linux/arm64", 96,
                "仅绑定 127.0.0.1:18085，供 Android 文件/MT 管理器直连读写 /persist，不暴露局域网",
                LocalBridgeCatalog.webDavComposeYaml(LocalBridgeCatalog.DEFAULT_WEBDAV_PORT, "/persist"),
                true));
        list.add(new TemplateEntry(
                "local-filebrowser-bridge", "v6.7.0", "本地 FileBrowser 桥接（仅回环）", "文件互通", "linux/arm64", 128,
                "仅绑定 127.0.0.1:18086，浏览器管理 /persist 数据盘，不暴露局域网",
                LocalBridgeCatalog.fileBrowserBridgeComposeYaml(LocalBridgeCatalog.DEFAULT_FILEBROWSER_PORT, "/persist"),
                true));
        list.add(new TemplateEntry(
                "vaultwarden", "v6.7.5", "Vaultwarden 私有密码库（Bitwarden 兼容）", "安全", "linux/arm64", 96,
                "Rust 轻量 Bitwarden 服务端，兼容全平台客户端；映射 :18081，数据持久化在 /persist/vaultwarden",
                "services:\n  vaultwarden:\n    image: vaultwarden/server:latest\n    restart: unless-stopped\n    mem_limit: 192m\n    cpus: 1.0\n    ports: [\"18081:80\"]\n    environment:\n      - TZ=${TZ:-Asia/Shanghai}\n      - SIGNUPS_ALLOWED=${SIGNUPS_ALLOWED:-true}\n      - ADMIN_TOKEN=${ADMIN_TOKEN:-}\n    volumes: [\"/persist/vaultwarden:/data\"]\n",
                true));
        list.add(new TemplateEntry(
                "syncthing", "v6.7.5", "Syncthing 跨设备 P2P 文件同步", "文件互通", "linux/arm64", 128,
                "无中心服务器的局域网/公网端到端文件同步，Web 控制台 :18384，同步目录挂载 /persist/syncthing/data",
                "services:\n  syncthing:\n    image: lscr.io/linuxserver/syncthing:latest\n    restart: unless-stopped\n    mem_limit: 256m\n    cpus: 1.5\n    ports:\n      - \"18384:8384\"\n      - \"22000:22000/tcp\"\n      - \"22000:22000/udp\"\n    environment:\n      - PUID=${PUID:-1000}\n      - PGID=${PGID:-1000}\n      - TZ=${TZ:-Asia/Shanghai}\n    volumes:\n      - /persist/syncthing/config:/config\n      - /persist/syncthing/data:/data1\n",
                true));
        list.add(new TemplateEntry(
                "navidrome", "v6.7.5", "Navidrome 私有音乐服务器（Subsonic）", "影音", "linux/arm64", 96,
                "极低内存 Go 音乐流媒体服务器，兼容音流/Symfonium 等 Subsonic 客户端；Web :14533，曲库目录 /persist/music",
                "services:\n  navidrome:\n    image: deluan/navidrome:latest\n    restart: unless-stopped\n    mem_limit: 192m\n    cpus: 1.0\n    ports: [\"14533:4533\"]\n    environment:\n      - ND_SCANSCHEDULE=${ND_SCANSCHEDULE:-1h}\n      - ND_LOGLEVEL=${ND_LOGLEVEL:-info}\n    volumes:\n      - /persist/navidrome/data:/data\n      - /persist/music:/music:ro\n",
                true));
        list.add(new TemplateEntry(
                "freshrss", "v6.7.5", "FreshRSS 轻量个人 RSS 阅读器", "阅读", "linux/arm64", 128,
                "自托管 RSS/Atom 信息聚合阅读器，支持 Fever/Google Reader API 同步；Web 端口 :18082",
                "services:\n  freshrss:\n    image: lscr.io/linuxserver/freshrss:latest\n    restart: unless-stopped\n    mem_limit: 256m\n    cpus: 1.0\n    ports: [\"18082:80\"]\n    environment:\n      - PUID=${PUID:-1000}\n      - PGID=${PGID:-1000}\n      - TZ=${TZ:-Asia/Shanghai}\n    volumes: [\"/persist/freshrss:/config\"]\n",
                true));
        list.add(new TemplateEntry(
                "it-tools", "v6.7.5", "IT-Tools 开发者在线工具箱", "工具", "linux/arm64", 48,
                "开箱即用的 80+ 开发小工具（JSON/JWT/Base64/Cron/正则/哈希/二维码），约 22MB 极轻镜像；端口 :18083",
                "services:\n  it-tools:\n    image: corentinth/it-tools:latest\n    restart: unless-stopped\n    mem_limit: 128m\n    cpus: 0.5\n    ports: [\"18083:80\"]\n",
                true));
        list.add(new TemplateEntry(
                "gitea", "v6.7.5", "Gitea 轻量自托管 Git 代码仓库", "开发", "linux/arm64", 192,
                "内置 SQLite 开箱即用的私有 Git 服务，配合 code-server 与 AI Agent 沙箱协作；Web :13000，SSH :12222",
                "services:\n  gitea:\n    image: gitea/gitea:latest\n    restart: unless-stopped\n    mem_limit: 384m\n    cpus: 1.5\n    ports:\n      - \"13000:3000\"\n      - \"12222:22\"\n    environment:\n      - USER_UID=${USER_UID:-1000}\n      - USER_GID=${USER_GID:-1000}\n      - TZ=${TZ:-Asia/Shanghai}\n    volumes: [\"/persist/gitea:/data\"]\n",
                true));
        list.add(new TemplateEntry(
                "local-registry", "v7.1.0", "本地容器镜像仓库 (Registry v2)", "镜像与构建", "linux/arm64", 64,
                "官方 registry:2，数据持久化在 /persist/registry，默认 127.0.0.1:5000，可一键开放局域网 :39505 供其他机器推拉",
                LocalRegistryClient.buildRegistryComposeYaml(),
                true));
        list.add(new TemplateEntry(
                "arm64-builder", "v7.1.0", "ARM64 源码编译环境 (Builder)", "镜像与构建", "linux/arm64", 384,
                "非特权隔离编译工作区容器（不挂载 docker.sock），挂载 /persist/builder 并预装 git/curl/bash/jq，配合「源码构建」工作流使用",
                Arm64BuildWorkflow.buildBuilderComposeYaml(),
                true));
        return list;
    }

    synchronized List<TemplateEntry> listAll() throws IOException {
        List<TemplateEntry> out = new ArrayList<>(builtinTemplates());
        out.addAll(loadUserTemplates());
        return out;
    }

    synchronized TemplateEntry saveUserTemplate(String slug, String name, String category,
                                                int minMemMb, String summary, String yaml) throws IOException {
        if (yaml == null || yaml.trim().isEmpty()) throw new IOException("模板 YAML 不能为空");
        byte[] clean = GuestFiles.stripLegacyPaddingChecked(yaml.getBytes(StandardCharsets.UTF_8));
        String cleanYaml = new String(clean, StandardCharsets.UTF_8);

        String safeSlug = sanitizeSlug(slug);
        String safeName = InstanceStore.sanitizeName(name);
        String safeCat = (category == null || category.trim().isEmpty()) ? "自定义" : category.trim().replaceAll("[\\t\\r\\n]+", " ");
        String safeSum = (summary == null || summary.trim().isEmpty()) ? "用户保存的版本化模板" : summary.trim().replaceAll("[\\t\\r\\n]+", " ");
        int safeMem = Math.max(32, Math.min(1024, minMemMb));

        List<TemplateEntry> userList = loadUserTemplates();
        int maxVer = 0;
        for (TemplateEntry e : userList) {
            if (e.id.equals(safeSlug)) {
                int v = parseMajorVersion(e.version);
                if (v > maxVer) maxVer = v;
            }
        }
        String nextVer = "v" + (maxVer + 1);
        if (!templatesDir.mkdirs() && !templatesDir.isDirectory()) throw new IOException("mkdir templates failed");

        File yamlFile = new File(templatesDir, safeSlug + "_" + nextVer + ".yml");
        writeAtomic(yamlFile, cleanYaml);

        TemplateEntry created = new TemplateEntry(safeSlug, nextVer, safeName, safeCat, "linux/arm64",
                safeMem, safeSum, cleanYaml, false);
        userList.add(created);
        saveRegistry(userList);
        return created;
    }

    private List<TemplateEntry> loadUserTemplates() throws IOException {
        List<TemplateEntry> out = new ArrayList<>();
        if (!registryFile.isFile()) return out;
        for (String line : Files.readAllLines(registryFile.toPath(), StandardCharsets.UTF_8)) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 6) continue;
            String id = p[0].trim();
            String ver = p[1].trim();
            File yf = new File(templatesDir, id + "_" + ver + ".yml");
            if (!yf.isFile()) continue;
            try {
                int mem = Integer.parseInt(p[4].trim());
                String yaml = new String(Files.readAllBytes(yf.toPath()), StandardCharsets.UTF_8);
                out.add(new TemplateEntry(id, ver, p[2].trim(), p[3].trim(), "linux/arm64", mem, p[5].trim(), yaml, false));
            } catch (Exception ignored) { }
        }
        return out;
    }

    private void saveRegistry(List<TemplateEntry> list) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (TemplateEntry e : list) {
            sb.append(e.id).append('\t')
              .append(e.version).append('\t')
              .append(e.name).append('\t')
              .append(e.category).append('\t')
              .append(e.minMemMb).append('\t')
              .append(e.summary).append('\n');
        }
        writeAtomic(registryFile, sb.toString());
    }

    private void writeAtomic(File dest, String text) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.mkdirs() && !parent.isDirectory()) throw new IOException();
        File tmp = File.createTempFile("u39tpl", ".tmp", parent);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    static String sanitizeSlug(String raw) {
        if (raw == null) return "tpl_custom";
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_").replaceAll("_+", "_");
        if (s.isEmpty() || !Character.isLetterOrDigit(s.charAt(0))) s = "tpl_" + s;
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    static int parseMajorVersion(String v) {
        if (v == null) return 0;
        String s = v.startsWith("v") ? v.substring(1) : v;
        int dot = s.indexOf('.');
        if (dot > 0) s = s.substring(0, dot);
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }
}
