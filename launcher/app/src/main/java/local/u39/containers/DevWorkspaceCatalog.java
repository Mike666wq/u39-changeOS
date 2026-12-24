package local.u39.containers;

import java.util.*;

/**
 * 2.1 Developer toolchains & isolated AI Agent workspace catalog (ARM64 Alpine / Docker).
 * Pure Java — zero Android dependencies so it can be unit-tested directly on the host JVM.
 */
final class DevWorkspaceCatalog {
    static final String WORKSPACE_ROOT = "/persist/workspaces";

    static final class Toolchain {
        final String id;
        final String name;
        final String summary;
        final int approxDiskMb;
        final String probeCmd;
        final String installCmd;

        Toolchain(String id, String name, String summary, int approxDiskMb, String probeCmd, String installCmd) {
            this.id = id;
            this.name = name;
            this.summary = summary;
            this.approxDiskMb = approxDiskMb;
            this.probeCmd = probeCmd;
            this.installCmd = installCmd;
        }
    }

    static List<Toolchain> toolchains() {
        List<Toolchain> list = new ArrayList<>();
        list.add(new Toolchain(
                "python3",
                "Python 3 + pip / venv",
                "自动化脚本、数据处理与轻量 AI Agent 运行时",
                65,
                "python3 --version 2>/dev/null || echo MISSING",
                "apk add --no-cache python3 py3-pip py3-virtualenv"
        ));
        list.add(new Toolchain(
                "git",
                "Git + OpenSSH",
                "源码拉取、版本管理与 SSH 密钥连接",
                25,
                "git --version 2>/dev/null || echo MISSING",
                "apk add --no-cache git openssh-client curl"
        ));
        list.add(new Toolchain(
                "nodejs",
                "Node.js LTS + npm",
                "前端工具链、MCP 服务与轻量 API 开发",
                95,
                "node --version 2>/dev/null || echo MISSING",
                "apk add --no-cache nodejs npm"
        ));
        list.add(new Toolchain(
                "clang-gcc",
                "C / C++ 编译工具链（gcc / make / cmake）",
                "本地原生二进制编译与系统工具构建",
                180,
                "gcc --version 2>/dev/null | head -n 1 || echo MISSING",
                "apk add --no-cache build-base cmake pkgconf"
        ));
        return Collections.unmodifiableList(list);
    }

    /**
     * Build a single read-only probe command that checks all toolchains inside the guest.
     */
    static String buildCombinedProbeCommand() {
        StringBuilder sb = new StringBuilder();
        for (Toolchain tc : toolchains()) {
            sb.append("printf '%s=' '").append(tc.id).append("'; ");
            sb.append(tc.probeCmd).append("; ");
        }
        return sb.toString().trim();
    }

    /**
     * Parse key=value lines returned by {@link #buildCombinedProbeCommand()}.
     */
    static Map<String, String> parseProbeOutput(String output) {
        Map<String, String> map = new LinkedHashMap<>();
        if (output == null) return map;
        for (String line : output.split("\n")) {
            String trimmed = line.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String k = trimmed.substring(0, eq).trim();
            String v = trimmed.substring(eq + 1).trim();
            map.put(k, v.isEmpty() ? "MISSING" : v);
        }
        return map;
    }

    /**
     * Strictly validate and normalize an AI Agent workspace directory name.
     * Rejects path traversal (".."), slashes, whitespace, and non-ASCII characters.
     */
    static String sanitizeWorkspaceName(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.US);
        if (s.isEmpty() || s.length() > 32) return null;
        if (s.contains("..") || s.contains("/") || s.contains("\\")) return null;
        char first = s.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= '0' && first <= '9'))) return null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) return null;
        }
        return s;
    }

    static String workspacePath(String safeName) {
        String valid = sanitizeWorkspaceName(safeName);
        if (valid == null) throw new IllegalArgumentException("非法工作区名称: " + safeName);
        return WORKSPACE_ROOT + "/" + valid;
    }

    /**
     * Idempotent shell script that initializes /persist/workspaces/<safeName> without overwriting existing files.
     */
    static String buildInitWorkspaceCommand(String safeName) {
        String dir = workspacePath(safeName);
        return "mkdir -p '" + dir + "' && "
                + "[ -f '" + dir + "/README.md' ] || printf '# AI Agent Workspace: " + safeName
                + "\\n\\nIsolated workspace under " + dir + "\\n' > '" + dir + "/README.md'; "
                + "[ -f '" + dir + "/.env.example' ] || printf 'API_BASE_URL=\\nMODEL_NAME=\\n' > '" + dir + "/.env.example'; "
                + "[ -f '" + dir + "/agent_check.py' ] || printf 'import os, platform\\nprint(\"workspace=\", os.getcwd(), \"arch=\", platform.machine())\\n' > '" + dir + "/agent_check.py'; "
                + "ls -la '" + dir + "'";
    }

    /**
     * 2.7 Idempotent persistent developer environment initializer under /persist/dev.
     * Ensures pip/npm/go caches, Python venv root, and /persist/dev/profile.sh survive UML reboots.
     */
    static String buildInitPersistentDevEnvCommand() {
        return "mkdir -p /persist/dev/bin /persist/dev/pip-cache /persist/dev/npm-cache /persist/dev/venv /persist/workspace /persist/workspaces && "
                + "cat > /persist/dev/profile.sh << 'EOF'\n"
                + "# U39 Linux 2.7 Persistent Developer Environment\n"
                + "export PATH=\"/persist/dev/bin:/persist/dev/venv/bin:$PATH\"\n"
                + "export PIP_CACHE_DIR=\"/persist/dev/pip-cache\"\n"
                + "export npm_config_cache=\"/persist/dev/npm-cache\"\n"
                + "export GOPATH=\"/persist/dev/go\"\n"
                + "export GIT_CONFIG_GLOBAL=\"/persist/dev/.gitconfig\"\n"
                + "EOF\n"
                + "chmod 644 /persist/dev/profile.sh && ls -la /persist/dev";
    }

    /**
     * Versioned ARM64 Compose template for an isolated Python AI Agent workspace (no privileged, no docker.sock).
     */
    static String agentWorkspaceComposeYaml(String safeName) {
        return agentWorkspaceComposeYaml(safeName, "python");
    }

    /**
     * 2.7 Multi-runtime isolated AI Agent Compose template ("python", "node", or "shell").
     * Strictly non-privileged, no docker.sock, bounded memory (256m), mounted exclusively to /persist/workspaces/<name>.
     */
    static String agentWorkspaceComposeYaml(String safeName, String runtime) {
        String dir = workspacePath(safeName);
        String rt = runtime == null ? "python" : runtime.trim().toLowerCase(Locale.ROOT);
        if ("node".equals(rt)) {
            return "# U39 AI Agent Workspace Template v2.7.0 (Node.js 22 · linux/arm64)\n"
                    + "# 工作区挂载目录: " + dir + " (非特权隔离容器，不挂载 docker.sock，内存上限 256m)\n"
                    + "services:\n"
                    + "  agent:\n"
                    + "    image: node:22-alpine\n"
                    + "    working_dir: /workspace\n"
                    + "    command: [\"sh\", \"-c\", \"node -v && tail -f /dev/null\"]\n"
                    + "    mem_limit: 256m\n"
                    + "    volumes:\n"
                    + "      - " + dir + ":/workspace\n"
                    + "    environment:\n"
                    + "      - NODE_ENV=development\n"
                    + "    restart: unless-stopped\n";
        }
        if ("shell".equals(rt)) {
            return "# U39 AI Agent Workspace Template v2.7.0 (Alpine Shell+Git · linux/arm64)\n"
                    + "# 工作区挂载目录: " + dir + " (非特权隔离容器，不挂载 docker.sock，内存上限 128m)\n"
                    + "services:\n"
                    + "  agent:\n"
                    + "    image: alpine:latest\n"
                    + "    working_dir: /workspace\n"
                    + "    command: [\"sh\", \"-c\", \"ls -la /workspace && tail -f /dev/null\"]\n"
                    + "    mem_limit: 128m\n"
                    + "    volumes:\n"
                    + "      - " + dir + ":/workspace\n"
                    + "    restart: unless-stopped\n";
        }
        return "# U39 AI Agent Workspace Template v2.7.0 (Python 3.12 · linux/arm64)\n"
                + "# 工作区挂载目录: " + dir + " (非特权隔离容器，不挂载 docker.sock，内存上限 256m)\n"
                + "services:\n"
                + "  agent:\n"
                + "    image: python:3.12-alpine\n"
                + "    working_dir: /workspace\n"
                + "    command: [\"sh\", \"-c\", \"python3 /workspace/agent_check.py && tail -f /dev/null\"]\n"
                + "    mem_limit: 256m\n"
                + "    volumes:\n"
                + "      - " + dir + ":/workspace\n"
                + "    environment:\n"
                + "      - PYTHONUNBUFFERED=1\n"
                + "    restart: unless-stopped\n";
    }

    /** v6.7 Curated AI Agent CLI / Sandbox Presets (strictly non-privileged, no docker.sock). */
    static final class AgentPreset {
        final String id;
        final String name;
        final String image;
        final String memLimit;
        final String cpuLimit;
        final String apiKeyEnvName;
        final String defaultModel;
        final String summary;
        final String bootstrapCmd;

        AgentPreset(String id, String name, String image, String memLimit, String cpuLimit,
                    String apiKeyEnvName, String defaultModel, String summary, String bootstrapCmd) {
            this.id = id;
            this.name = name;
            this.image = image;
            this.memLimit = memLimit;
            this.cpuLimit = cpuLimit;
            this.apiKeyEnvName = apiKeyEnvName;
            this.defaultModel = defaultModel;
            this.summary = summary;
            this.bootstrapCmd = bootstrapCmd;
        }
    }

    static List<AgentPreset> agentPresets() {
        List<AgentPreset> list = new ArrayList<>();
        list.add(new AgentPreset(
                "opencode",
                "OpenCode CLI（官方二进制 · Alpine）",
                "node:22-alpine",
                "384m", "1.0",
                "OPENAI_API_KEY",
                "gpt-4.1-mini",
                "兼容 OpenAI / 任意中转 API 的轻量终端编程 Agent 沙箱（实测官方安装脚本 102s 安装 v2.6.7）",
                "apk add --no-cache curl bash >/dev/null && curl -fsSL https://opencode.ai/install | bash && export PATH=\\\"$HOME/.opencode/bin:$PATH\\\" && opencode --version || true; tail -f /dev/null"
        ));
        list.add(new AgentPreset(
                "claude-code",
                "Claude Code 沙箱（Node.js 22）",
                "node:22-alpine",
                "512m", "1.5",
                "ANTHROPIC_API_KEY",
                "claude-sonnet-4-20250514",
                "隔离运行 Claude Code CLI，工作目录限定在 /persist/workspaces/<name>",
                "npm i -g @anthropic-ai/claude-code && claude --version || true; tail -f /dev/null"
        ));
        list.add(new AgentPreset(
                "codex-cli",
                "Codex CLI 沙箱（Node.js 22）",
                "node:22-alpine",
                "384m", "1.0",
                "OPENAI_API_KEY",
                "o4-mini",
                "隔离运行 OpenAI Codex CLI，不触碰宿主 Android 与 docker.sock",
                "npm i -g @openai/codex && codex --version || true; tail -f /dev/null"
        ));
        list.add(new AgentPreset(
                "dsh",
                "DeepSeek Harness (dsh · Node.js 22)",
                "node:22-alpine",
                "512m", "1.5",
                "DEEPSEEK_API_KEY",
                "deepseek-chat",
                "DeepSeek 开源编程 Agent（@deepseek-ai/dsh@latest，开发者预览版，依赖树较大需留意 /persist 余量）",
                "npm i -g @deepseek-ai/dsh@latest && dsh --version || true; tail -f /dev/null"
        ));
        list.add(new AgentPreset(
                "antigravity",
                "Google Antigravity CLI (agy · Debian)",
                "debian:bookworm-slim",
                "512m", "1.5",
                "GEMINI_API_KEY",
                "gemini-2.5-pro",
                "Google Antigravity 终端 Agent（glibc 环境，支持 GEMINI_API_KEY 无头模式或 OAuth）",
                "apt-get update -qq && apt-get install -y -qq curl ca-certificates >/dev/null && curl -fsSL https://antigravity.google/cli/install.sh | bash && export PATH=\\\"$HOME/.local/bin:$PATH\\\" && agy --version || true; tail -f /dev/null"
        ));
        list.add(new AgentPreset(
                "alma-server",
                "Alma Server（官方 ARM64 镜像）",
                "ghcr.io/yetone/alma-server:latest",
                "512m", "1.5",
                "OPENAI_API_KEY",
                "gpt-4.1-mini",
                "Alma 无头服务端（内置 Node/bun/uv，监听 127.0.0.1:23001，支持网页与手机 App 配对）",
                "alma-server --data-dir /workspace --port 23001"
        ));
        list.add(new AgentPreset(
                "gemini-cli",
                "Gemini CLI（Node.js 22 沙箱）",
                "node:22-alpine",
                "384m", "1.0",
                "GEMINI_API_KEY",
                "gemini-2.5-flash",
                "Google 开源终端编程 Agent（@google/gemini-cli，约 123 MB）",
                "npm i -g @google/gemini-cli && gemini --version || true; tail -f /dev/null"
        ));
        list.add(new AgentPreset(
                "qwen-code",
                "Qwen Code CLI（Node.js 22 沙箱）",
                "node:22-alpine",
                "384m", "1.0",
                "OPENAI_API_KEY",
                "qwen3-coder-plus",
                "阿里 Qwen Code 终端 Agent（兼容 OpenAI/Anthropic/Gemini/OpenRouter）",
                "npm i -g @qwen-code/qwen-code && qwen --version || true; tail -f /dev/null"
        ));
        list.add(new AgentPreset(
                "python-agent",
                "Python 3.12 通用 Agent 工作台",
                "python:3.12-alpine",
                "256m", "1.0",
                "OPENAI_API_KEY",
                "gpt-4.1-mini",
                "低内存 Python Agent / MCP 脚本开发沙箱（256m 硬限额）",
                "python3 /workspace/agent_check.py; tail -f /dev/null"
        ));
        return Collections.unmodifiableList(list);
    }

    static AgentPreset findAgentPreset(String id) {
        String key = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        for (AgentPreset p : agentPresets()) {
            if (p.id.equals(key)) return p;
        }
        return agentPresets().get(agentPresets().size() - 1);
    }

    static String agentPresetComposeYaml(String safeName, String presetId) {
        String dir = workspacePath(safeName);
        AgentPreset preset = findAgentPreset(presetId);
        String portsBlock = "alma-server".equals(preset.id)
                ? "    ports:\n      - \"127.0.0.1:23001:23001\"\n"
                : "";
        return "# U39 AI Agent Sandbox v6.7 (" + preset.name + " · linux/arm64)\n"
                + "# 仅挂载 " + dir + "，非特权隔离容器，不挂载 docker.sock，密钥通过 .env 注入\n"
                + "services:\n"
                + "  agent:\n"
                + "    image: " + preset.image + "\n"
                + "    working_dir: /workspace\n"
                + "    mem_limit: " + preset.memLimit + "\n"
                + "    cpus: " + preset.cpuLimit + "\n"
                + portsBlock
                + "    env_file:\n"
                + "      - .env\n"
                + "    volumes:\n"
                + "      - " + dir + ":/workspace\n"
                + "    command: [\"sh\", \"-c\", \"" + preset.bootstrapCmd + "\"]\n"
                + "    restart: unless-stopped\n";
    }

    static String buildAgentEnvTemplate(String presetId, String apiBaseUrl, String apiKey, String modelName) {
        AgentPreset preset = findAgentPreset(presetId);
        String base = apiBaseUrl == null ? "" : apiBaseUrl.trim();
        String key = apiKey == null ? "" : apiKey.trim();
        String model = (modelName == null || modelName.trim().isEmpty()) ? preset.defaultModel : modelName.trim();
        return "# AI Agent 沙箱密钥配置（由 ComposeEnvStore 按实例隔离保存，chmod 600 同步）\n"
                + "# " + agentEnvGuide(preset.id).replace("\n", "\n# ") + "\n"
                + preset.apiKeyEnvName + "=" + key + "\n"
                + "API_BASE_URL=" + base + "\n"
                + "OPENAI_BASE_URL=" + base + "\n"
                + "MODEL_NAME=" + model + "\n"
                + "TZ=Asia/Shanghai\n";
    }

    static String agentEnvGuide(String presetId) {
        AgentPreset p = findAgentPreset(presetId);
        switch (p.id) {
            case "claude-code":
                return "环境变量说明：ANTHROPIC_API_KEY 填 Anthropic Console (console.anthropic.com) 的 sk-ant-... 密钥；使用官方接口时 Base URL 留空。";
            case "codex-cli":
                return "环境变量说明：OPENAI_API_KEY 填 OpenAI (platform.openai.com) 的 sk-... 密钥；也可留空后在容器内执行 codex 登录。";
            case "dsh":
                return "环境变量说明：DEEPSEEK_API_KEY 填 DeepSeek 开放平台 (platform.deepseek.com) 的 sk-... 密钥；Base URL 留空默认连官方。";
            case "antigravity":
                return "环境变量说明：GEMINI_API_KEY 填 Google AI Studio (aistudio.google.com/apikey) 密钥（无头模式）；也可留空，启动后在终端用 Google OAuth 登录。";
            case "alma-server":
                return "环境变量说明：OPENAI_API_KEY 可留空；Alma Server 启动后（127.0.0.1:23001）支持直接在网页或 App 中配对并配置模型提供商。";
            case "gemini-cli":
                return "环境变量说明：GEMINI_API_KEY 填 Google AI Studio (aistudio.google.com/apikey) 的 AIza... 密钥；也可留空后在终端走 Google 账号登录。";
            case "qwen-code":
                return "环境变量说明：OPENAI_API_KEY 填阿里云百炼 / OpenRouter / OpenAI 兼容密钥，并用 API Base URL 指定对应兼容接口地址。";
            case "opencode":
                return "环境变量说明：OPENAI_API_KEY 填 OpenAI 或任意 OpenAI 兼容中转密钥；Base URL 填中转地址（如 https://api.xxx.com/v1），官方留空。";
            default:
                return "环境变量说明：OPENAI_API_KEY / API_BASE_URL / MODEL_NAME 会自动注入容器环境，Python 脚本可直接 os.getenv() 读取。";
        }
    }
}
