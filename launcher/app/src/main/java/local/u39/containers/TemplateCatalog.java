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
