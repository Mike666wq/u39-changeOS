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

    static FileGuard.FileReadResult readFileSafe(String token, String filePath) {
        if (!FileGuard.isAllowedEditPath(filePath)) {
            return new FileGuard.FileReadResult(FileGuard.ReadStatus.PERMISSION_DENIED, "", -1, -1, "",
                    "仅允许读写 /persist/ 业务目录或命名卷 _data 目录");
        }
        PtyClient.ExecResult r = PtyClient.exec(token, FileGuard.buildSafeReadCommand(filePath), 10000, null);
        return FileGuard.parseReadOutput(r.exitCode, r.output);
    }

    static FileGuard.FileWriteResult writeFileSafe(String token, String filePath, String content,
                                                   long expectedSize, long expectedMtime, boolean forceOverwrite) {
        if (!FileGuard.isAllowedEditPath(filePath)) {
            return new FileGuard.FileWriteResult(FileGuard.WriteStatus.INVALID_PATH, "路径不在允许编辑范围内", -1, -1);
        }
        byte[] bytes;
        try {
            bytes = FileGuard.encodeCheckedUtf8(content);
        } catch (IllegalArgumentException e) {
            if ("too_large".equals(e.getMessage())) {
                return new FileGuard.FileWriteResult(FileGuard.WriteStatus.TOO_LARGE, "内容超过 64 KiB 上限，已拒绝写入", -1, -1);
            }
            return new FileGuard.FileWriteResult(FileGuard.WriteStatus.INVALID_UTF8, "内容包含非法字符或 NUL 字节", -1, -1);
        }
        String cmd = FileGuard.buildSafeWriteCommand(filePath, bytes, expectedSize, expectedMtime, forceOverwrite);
        PtyClient.ExecResult r = PtyClient.exec(token, cmd, 12000, null);
        return FileGuard.parseWriteOutput(r.exitCode, r.output);
    }

    static String buildComposeCommand(String composeProjectName, String projectId, String subCommand) {
        if (!GuestFiles.isSafeComposeProjectName(composeProjectName)) {
            throw new IllegalArgumentException("invalid_compose_project_name");
        }
        if (projectId == null || !projectId.matches("[A-Za-z0-9_-]{1,40}")) {
            throw new IllegalArgumentException("invalid_project_id");
        }
        String file = "/persist/projects/" + projectId + "/compose.yml";
        return "docker compose --project-name " + shQuote(composeProjectName) +
                " --file " + shQuote(file) + " " + subCommand;
    }

    static PtyClient.ExecResult probeDockerInfo(String token) {
        return PtyClient.exec(token, "docker info --format '{{.ServerVersion}}|{{.ContainersRunning}}|{{.Containers}}'", 6000, null);
    }

    static PtyClient.ExecResult mkdir(String token, String dirPath) {
        if (!FileGuard.isAllowedEditPath(dirPath)) {
            return new PtyClient.ExecResult(-1, "仅允许在 /persist/ 业务目录下新建目录");
        }
        return PtyClient.exec(token, "mkdir -p " + shQuote(dirPath) + " && sync", 6000, null);
    }

    static PtyClient.ExecResult deletePath(String token, String targetPath) {
        if (!FileGuard.isAllowedEditPath(targetPath)) {
            return new PtyClient.ExecResult(-1, "仅允许删除 /persist/ 下业务子路径");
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
