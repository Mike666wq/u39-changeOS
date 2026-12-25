package local.u39.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * v7.5.0 Pure-Java Persistent Command Snippets & Macro Expander (ServerBox-inspired).
 * - Stores reusable ops scripts in <homeDir>/cluster_snippets.tsv with atomic writes.
 * - Supports ${host}, ${port}, ${user}, ${name}, ${id} macro expansion for multi-server batch execution.
 * - Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class SnippetStore {
    static final int MAX_SCRIPT_CHARS = 4096;
    private final File file;

    static final class Snippet {
        final String id;
        final String name;
        final String script;
        final String tag;
        final String note;

        Snippet(String id, String name, String script, String tag, String note) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.script = script == null ? "" : script;
            this.tag = tag == null ? "" : tag;
            this.note = note == null ? "" : note;
        }
    }

    SnippetStore(File homeDir) {
        this.file = new File(homeDir, "cluster_snippets.tsv");
    }

    static List<Snippet> defaultSnippets() {
        return Arrays.asList(
                new Snippet("sys-load", "系统负载与内存", "uptime && free -h", "巡检", "查看运行时间、平均负载与内存占用"),
                new Snippet("disk-usage", "磁盘分区余量", "df -h -x tmpfs -x devtmpfs 2>/dev/null || df -h", "巡检", "检查挂载分区使用率"),
                new Snippet("docker-ps", "Docker 容器一览", "docker ps --format 'table {{.Names}}\\t{{.Status}}\\t{{.Ports}}'", "容器", "列出运行中容器及端口"),
                new Snippet("net-ports", "监听端口速查", "(ss -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null) | head -n 30", "网络", "排查端口占用"),
                new Snippet("failed-svc", "失败的 Systemd 服务", "systemctl --failed --no-pager 2>/dev/null || echo '未启用 systemd'", "服务", "快速定位异常服务"),
                new Snippet("docker-df", "Docker 空间占用", "docker system df", "容器", "查看镜像、容器与卷占用")
        );
    }

    synchronized List<Snippet> list() {
        if (!file.isFile()) return new ArrayList<>(defaultSnippets());
        List<Snippet> out = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 5) continue;
                out.add(new Snippet(unesc(p[0]), unesc(p[1]), unesc(p[2]), unesc(p[3]), unesc(p[4])));
            }
        } catch (IOException ignored) {
            return new ArrayList<>(defaultSnippets());
        }
        return out;
    }

    synchronized Snippet save(String existingId, String name, String script, String tag, String note) throws IOException {
        String safeName = name == null ? "" : name.trim();
        if (safeName.isEmpty() || safeName.length() > 64) {
            throw new IOException("脚本名称不能为空且不超过 64 字符");
        }
        String safeScript = script == null ? "" : script.trim();
        if (safeScript.isEmpty() || safeScript.length() > MAX_SCRIPT_CHARS || safeScript.indexOf('\0') >= 0) {
            throw new IOException("脚本内容不能为空、不能含 NUL 且不超过 " + MAX_SCRIPT_CHARS + " 字符");
        }
        String safeTag = tag == null ? "" : tag.trim();
        if (safeTag.length() > 24) safeTag = safeTag.substring(0, 24);
        String safeNote = note == null ? "" : note.trim();
        if (safeNote.length() > 120) safeNote = safeNote.substring(0, 120);

        List<Snippet> all = list();
        String id = (existingId != null && !existingId.trim().isEmpty()) ? existingId.trim() : generateId();
        Snippet item = new Snippet(id, safeName, safeScript, safeTag, safeNote);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(id)) {
                all.set(i, item);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(item);
        persist(all);
        return item;
    }

    synchronized boolean delete(String id) throws IOException {
        if (id == null || id.trim().isEmpty()) return false;
        List<Snippet> all = list();
        boolean removed = false;
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).id.equals(id.trim())) {
                all.remove(i);
                removed = true;
            }
        }
        if (removed) persist(all);
        return removed;
    }

    synchronized List<Snippet> resetDefaults() throws IOException {
        List<Snippet> defs = new ArrayList<>(defaultSnippets());
        persist(defs);
        return defs;
    }

    static String expandMacros(String script, Arm64BuildWorkflow.BuildNode node) {
        if (script == null) return "";
        String host = node == null ? "" : node.host;
        String port = node == null ? "22" : String.valueOf(node.sshPort);
        String user = node == null ? "" : node.sshUser;
        String name = node == null ? "" : node.name;
        String id = node == null ? "" : node.id;
        return script
                .replace("${host}", host)
                .replace("${port}", port)
                .replace("${user}", user)
                .replace("${name}", name)
                .replace("${id}", id);
    }

    private void persist(List<Snippet> items) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        StringBuilder sb = new StringBuilder();
        sb.append("# id\tname\tscript\ttag\tnote\n");
        for (Snippet s : items) {
            sb.append(esc(s.id)).append('\t')
                    .append(esc(s.name)).append('\t')
                    .append(esc(s.script)).append('\t')
                    .append(esc(s.tag)).append('\t')
                    .append(esc(s.note)).append('\n');
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static String generateId() {
        byte[] b = new byte[4];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder("snp_");
        for (byte x : b) {
            int v = x & 255;
            sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }

    private static String unesc(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 't') out.append('\t');
                else if (n == 'n') out.append('\n');
                else if (n == '\\') out.append('\\');
                else { out.append(c); out.append(n); }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
