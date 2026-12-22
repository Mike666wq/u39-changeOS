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
     * Versioned ARM64 Compose template for an isolated Python AI Agent workspace (no privileged, no docker.sock).
     */
    static String agentWorkspaceComposeYaml(String safeName) {
        String dir = workspacePath(safeName);
        return "# U39 AI Agent Workspace Template v2.1.0 (linux/arm64)\n"
                + "# 工作区挂载目录: " + dir + " (非特权隔离容器，不挂载 docker.sock)\n"
                + "services:\n"
                + "  agent:\n"
                + "    image: python:3.12-alpine\n"
                + "    working_dir: /workspace\n"
                + "    command: [\"sh\", \"-c\", \"python3 /workspace/agent_check.py && tail -f /dev/null\"]\n"
                + "    volumes:\n"
                + "      - " + dir + ":/workspace\n"
                + "    environment:\n"
                + "      - PYTHONUNBUFFERED=1\n"
                + "    restart: unless-stopped\n";
    }
}
