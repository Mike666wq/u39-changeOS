package local.u39.containers;

import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Typed Docker & Linux guest client built on top of PtyClient.exec. */
final class DockerClient {
    static final class ContainerInfo {
        final String id, name, image, status, state, ports;
        ContainerInfo(String id, String name, String image, String status, String state, String ports) {
            this.id = id;
            this.name = name;
            this.image = image;
            this.status = status;
            this.state = state;
            this.ports = ports;
        }
        boolean isRunning() { return "running".equalsIgnoreCase(state); }
    }

    static final class ImageInfo {
        final String repo, tag, id, size, created;
        ImageInfo(String repo, String tag, String id, String size, String created) {
            this.repo = repo;
            this.tag = tag;
            this.id = id;
            this.size = size;
            this.created = created;
        }
        String ref() {
            if ("<none>".equals(repo)) return id;
            return "<none>".equals(tag) ? repo : (repo + ":" + tag);
        }
    }

    static final class VolumeInfo {
        final String name, driver, mountpoint;
        VolumeInfo(String name, String driver, String mountpoint) {
            this.name = name;
            this.driver = driver;
            this.mountpoint = mountpoint;
        }
    }

    static final class MountInfo {
        final String type, source, destination, mode;
        MountInfo(String type, String source, String destination, String mode) {
            this.type = type;
            this.source = source;
            this.destination = destination;
            this.mode = mode;
        }
    }

    static final class FileEntry {
        final String name;
        final boolean isDir;
        final long size;
        FileEntry(String name, boolean isDir, long size) {
            this.name = name;
            this.isDir = isDir;
            this.size = size;
        }
    }

    static String shQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    static List<ContainerInfo> listContainers(String token) {
        List<ContainerInfo> list = new ArrayList<>();
        PtyClient.ExecResult r = PtyClient.exec(token,
                "docker ps -a --format '{{.ID}}|{{.Names}}|{{.Image}}|{{.Status}}|{{.State}}|{{.Ports}}'", 8000, null);
        if (r.exitCode != 0 || r.output == null) return list;
        for (String line : r.output.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length >= 6 && !p[0].trim().isEmpty()) {
                list.add(new ContainerInfo(p[0].trim(), p[1].trim(), p[2].trim(), p[3].trim(), p[4].trim(), p[5].trim()));
            }
        }
        return list;
    }

    static List<ImageInfo> listImages(String token) {
        List<ImageInfo> list = new ArrayList<>();
        PtyClient.ExecResult r = PtyClient.exec(token,
                "docker images --format '{{.Repository}}|{{.Tag}}|{{.ID}}|{{.Size}}|{{.CreatedSince}}'", 8000, null);
        if (r.exitCode != 0 || r.output == null) return list;
        for (String line : r.output.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length >= 5 && !p[2].trim().isEmpty()) {
                list.add(new ImageInfo(p[0].trim(), p[1].trim(), p[2].trim(), p[3].trim(), p[4].trim()));
            }
        }
        return list;
    }

    static List<VolumeInfo> listVolumes(String token) {
        List<VolumeInfo> list = new ArrayList<>();
        PtyClient.ExecResult r = PtyClient.exec(token,
                "docker volume ls --format '{{.Name}}|{{.Driver}}|{{.Mountpoint}}'", 8000, null);
        if (r.exitCode != 0 || r.output == null) return list;
        for (String line : r.output.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length >= 2 && !p[0].trim().isEmpty()) {
                String mp = p.length >= 3 ? p[2].trim() : "";
                list.add(new VolumeInfo(p[0].trim(), p[1].trim(), mp));
            }
        }
        return list;
    }

    static String volumeMountpoint(String token, String volName) {
        PtyClient.ExecResult r = PtyClient.exec(token,
                "docker volume inspect -f '{{.Mountpoint}}' " + shQuote(volName), 6000, null);
        if (r.exitCode == 0 && r.output != null) {
            String p = r.output.trim();
            if (p.startsWith("/")) return p;
        }
        return null;
    }

    static List<MountInfo> inspectMounts(String token, String containerId) {
        List<MountInfo> list = new ArrayList<>();
        PtyClient.ExecResult r = PtyClient.exec(token,
                "docker inspect -f '{{range .Mounts}}{{.Type}}|{{.Source}}|{{.Destination}}|{{.RW}}\n{{end}}' " + shQuote(containerId),
                6000, null);
        if (r.exitCode != 0 || r.output == null) return list;
        for (String line : r.output.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length >= 4 && !p[2].trim().isEmpty()) {
                list.add(new MountInfo(p[0].trim(), p[1].trim(), p[2].trim(), "true".equals(p[3].trim()) ? "rw" : "ro"));
            }
        }
        return list;
    }

    static String inspectSummary(String token, String containerId) {
        String fmt = "名称: {{.Name}}\n镜像: {{.Config.Image}}\n状态: {{.State.Status}} (PID {{.State.Pid}})\n重启策略: {{.HostConfig.RestartPolicy.Name}}\n启动命令: {{.Config.Cmd}}\n环境变量:\n{{range .Config.Env}}  {{.}}\n{{end}}";
        PtyClient.ExecResult r = PtyClient.exec(token, "docker inspect -f " + shQuote(fmt) + " " + shQuote(containerId), 6000, null);
        return r.exitCode == 0 ? r.output : ("Inspect 失败: " + r.output);
    }

    static List<FileEntry> listDir(String token, String dirPath) {
        List<FileEntry> list = new ArrayList<>();
        String q = shQuote(dirPath);
        String cmd = "mkdir -p " + q + " && for f in " + q + "/*; do [ -e \"$f\" ] || continue; " +
                "n=$(basename \"$f\"); if [ -d \"$f\" ]; then printf 'D|0|%s\\n' \"$n\"; " +
                "else sz=$(wc -c < \"$f\" 2>/dev/null || echo 0); printf 'F|%s|%s\\n' \"$sz\" \"$n\"; fi; done";
        PtyClient.ExecResult r = PtyClient.exec(token, cmd, 8000, null);
        if (r.exitCode != 0 || r.output == null) return list;
        for (String line : r.output.split("\n")) {
            String[] p = line.split("\\|", 3);
            if (p.length == 3 && !p[2].trim().isEmpty()) {
                boolean isDir = "D".equals(p[0].trim());
                long sz = 0;
                try { sz = Long.parseLong(p[1].trim()); } catch (NumberFormatException ignored) {}
                list.add(new FileEntry(p[2].trim(), isDir, sz));
            }
        }
        list.sort((a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return list;
    }

    static PtyClient.ExecResult readFile(String token, String filePath) {
        return PtyClient.exec(token, "head -c 65536 " + shQuote(filePath) + " 2>/dev/null || true", 8000, null);
    }

    static PtyClient.ExecResult writeFile(String token, String filePath, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 65536) return new PtyClient.ExecResult(-1, "文件超过 64 KiB 上限");
        String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
        String cmd = "mkdir -p \"$(dirname " + shQuote(filePath) + ")\" && printf '%s' " + shQuote(b64) +
                " | base64 -d > " + shQuote(filePath) + " && sync";
        return PtyClient.exec(token, cmd, 10000, null);
    }

    static PtyClient.ExecResult mkdir(String token, String dirPath) {
        return PtyClient.exec(token, "mkdir -p " + shQuote(dirPath) + " && sync", 6000, null);
    }

    static PtyClient.ExecResult deletePath(String token, String targetPath) {
        if (targetPath == null || !targetPath.startsWith("/persist/") || targetPath.contains("..")) {
            return new PtyClient.ExecResult(-1, "仅允许删除 /persist/ 下子路径");
        }
        return PtyClient.exec(token, "rm -rf " + shQuote(targetPath) + " && sync", 8000, null);
    }

    static String buildRunCommand(String image, String name, String portsText, String mountsText,
                                  String envText, String extraCmd, String restartPolicy) {
        StringBuilder sb = new StringBuilder("docker run -d");
        if (name != null && !name.trim().isEmpty()) {
            sb.append(" --name ").append(shQuote(name.trim()));
        }
        if (restartPolicy != null && !restartPolicy.isEmpty() && !"no".equals(restartPolicy)) {
            sb.append(" --restart ").append(shQuote(restartPolicy));
        }
        if (portsText != null) {
            for (String line : portsText.split("[,\\n]")) {
                String p = line.trim();
                if (!p.isEmpty()) sb.append(" -p ").append(shQuote(p));
            }
        }
        if (mountsText != null) {
            for (String line : mountsText.split("\\n")) {
                String m = line.trim();
                if (!m.isEmpty()) sb.append(" -v ").append(shQuote(m));
            }
        }
        if (envText != null) {
            for (String line : envText.split("\\n")) {
                String e = line.trim();
                if (!e.isEmpty()) sb.append(" -e ").append(shQuote(e));
            }
        }
        sb.append(" ").append(shQuote(image == null ? "" : image.trim()));
        if (extraCmd != null && !extraCmd.trim().isEmpty()) {
            sb.append(" ").append(extraCmd.trim());
        }
        return sb.toString();
    }
}
