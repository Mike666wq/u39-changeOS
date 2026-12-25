package local.u39.containers;

import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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

    /** v4.4 Human-readable 3-hop container port mapping (Android Host -> UML Guest -> Container). */
    static final class PortBinding {
        final int hostPort;      // >0 if forwarded to Android 127.0.0.1 / LAN (or published on remote host)
        final int guestPort;     // port inside UML guest
        final int containerPort; // port inside container
        final String proto;
        final boolean lanExposed;
        final String hostOverride;

        PortBinding(int hostPort, int guestPort, int containerPort, String proto, boolean lanExposed) {
            this(hostPort, guestPort, containerPort, proto, lanExposed, "");
        }

        PortBinding(int hostPort, int guestPort, int containerPort, String proto, boolean lanExposed, String hostOverride) {
            this.hostPort = hostPort;
            this.guestPort = guestPort;
            this.containerPort = containerPort;
            this.proto = (proto == null || proto.isEmpty()) ? "tcp" : proto;
            this.lanExposed = lanExposed;
            this.hostOverride = hostOverride == null ? "" : hostOverride.trim();
        }

        boolean isBrowserAccessible() {
            return hostPort > 0 && "tcp".equalsIgnoreCase(proto)
                    && (hostOverride.isEmpty() || lanExposed);
        }

        String browserUrl() {
            if (!isBrowserAccessible()) return "";
            String host = hostOverride.isEmpty() ? "127.0.0.1" : hostOverride;
            return "http" + "://" + host + ":" + hostPort;
        }

        String humanLabel() {
            if (!hostOverride.isEmpty()) {
                if (hostPort > 0) {
                    return lanExposed
                            ? ("远端 " + hostOverride + ":" + hostPort + " → 容器 :" + containerPort + " [局域网]")
                            : ("远端 127.0.0.1:" + hostPort + " → 容器 :" + containerPort + " [仅远端本机]");
                }
                return "容器内 :" + containerPort + "/" + proto + "（未映射）";
            }
            if (hostPort > 0) {
                return "平板 :" + hostPort + " → 虚拟机 :" + guestPort + " → 容器 :" + containerPort
                        + (lanExposed ? " [局域网]" : " [仅本机]");
            }
            if (guestPort > 0 && containerPort > 0) {
                return "仅虚拟机 :" + guestPort + " → 容器 :" + containerPort + "（未转发到平板）";
            }
            return "容器内 :" + containerPort + "/" + proto + "（未映射）";
        }
    }

    static List<PortBinding> parsePortBindingsForNode(String rawPorts, List<PortForwardStore.Mapping> hostForwards,
                                                      int defaultWebPort, Arm64BuildWorkflow.BuildNode target) {
        if (!ClusterContext.isRemote(target)) {
            return parsePortBindings(rawPorts, hostForwards, defaultWebPort);
        }
        List<PortBinding> out = new ArrayList<>();
        for (ClusterContext.RemotePortSpec spec : ClusterContext.parseRemotePortSpecs(rawPorts, target.host)) {
            out.add(new PortBinding(spec.publishedPort, spec.publishedPort, spec.containerPort,
                    spec.proto, spec.lanAccessible, target.host));
        }
        return out;
    }

    static List<PortBinding> parsePortBindings(String rawPorts, List<PortForwardStore.Mapping> hostForwards, int defaultWebPort) {
        List<PortBinding> out = new ArrayList<>();
        if (rawPorts == null || rawPorts.trim().isEmpty()) return out;
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String seg : rawPorts.split(",")) {
            String s = seg.trim();
            if (s.isEmpty()) continue;
            int arrow = s.indexOf("->");
            if (arrow > 0) {
                String left = s.substring(0, arrow).trim();
                String right = s.substring(arrow + 2).trim();
                int lastColon = left.lastIndexOf(':');
                String gpStr = lastColon >= 0 ? left.substring(lastColon + 1).trim() : left;
                String[] rp = right.split("/");
                String cpStr = rp[0].trim();
                String proto = rp.length > 1 ? rp[1].trim() : "tcp";
                int gp = parsePortInt(gpStr);
                int cp = parsePortInt(cpStr);
                if (gp <= 0 || cp <= 0) continue;
                String dedupKey = gp + "->" + cp + "/" + proto;
                if (!seen.add(dedupKey)) continue;

                int hostPort = 0;
                boolean lan = false;
                if (hostForwards != null) {
                    for (PortForwardStore.Mapping m : hostForwards) {
                        if (m.guestPort == gp && m.hostPort > 0) {
                            hostPort = m.hostPort;
                            lan = m.lanExposed;
                            break;
                        }
                    }
                }
                if (hostPort <= 0 && gp == 18080 && defaultWebPort > 0) {
                    hostPort = defaultWebPort;
                }
                out.add(new PortBinding(hostPort, gp, cp, proto, lan));
            } else {
                String[] rp = s.split("/");
                int cp = parsePortInt(rp[0].trim());
                String proto = rp.length > 1 ? rp[1].trim() : "tcp";
                if (cp > 0 && seen.add("expose:" + cp + "/" + proto)) {
                    out.add(new PortBinding(0, 0, cp, proto, false));
                }
            }
        }
        return out;
    }

    private static int parsePortInt(String s) {
        if (s == null || s.isEmpty()) return 0;
        String clean = s.contains("-") ? s.substring(0, s.indexOf('-')) : s;
        try {
            int v = Integer.parseInt(clean.trim());
            return (v > 0 && v <= 65535) ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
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
        return listContainers(token, null);
    }

    static List<ContainerInfo> listContainers(String token, Arm64BuildWorkflow.BuildNode target) {
        List<ContainerInfo> list = new ArrayList<>();
        String bin = ClusterContext.isRemote(target) ? "docker" : ContainerRuntime.active().binary();
        String rawCmd = bin + " ps -a --format '{{.ID}}|{{.Names}}|{{.Image}}|{{.Status}}|{{.State}}|{{.Ports}}'";
        PtyClient.ExecResult r = ClusterExec.exec(token, target, rawCmd,
                ClusterContext.isRemote(target) ? 12000 : 8000, null);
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
        return listImages(token, null);
    }

    static List<ImageInfo> listImages(String token, Arm64BuildWorkflow.BuildNode target) {
        List<ImageInfo> list = new ArrayList<>();
        String bin = ClusterContext.isRemote(target) ? "docker" : ContainerRuntime.active().binary();
        String rawCmd = bin + " images --format '{{.Repository}}|{{.Tag}}|{{.ID}}|{{.Size}}|{{.CreatedSince}}'";
        PtyClient.ExecResult r = ClusterExec.exec(token, target, rawCmd,
                ClusterContext.isRemote(target) ? 12000 : 8000, null);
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
        return listVolumes(token, null);
    }

    static List<VolumeInfo> listVolumes(String token, Arm64BuildWorkflow.BuildNode target) {
        List<VolumeInfo> list = new ArrayList<>();
        String rawCmd = "docker volume ls --format '{{.Name}}|{{.Driver}}|{{.Mountpoint}}'";
        PtyClient.ExecResult r = ClusterExec.exec(token, target, rawCmd,
                ClusterContext.isRemote(target) ? 12000 : 8000, null);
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
        return volumeMountpoint(token, null, volName);
    }

    static String volumeMountpoint(String token, Arm64BuildWorkflow.BuildNode target, String volName) {
        String rawCmd = "docker volume inspect -f '{{.Mountpoint}}' " + shQuote(volName);
        PtyClient.ExecResult r = ClusterExec.exec(token, target, rawCmd,
                ClusterContext.isRemote(target) ? 10000 : 6000, null);
        if (r.exitCode == 0 && r.output != null) {
            String p = r.output.trim();
            if (p.startsWith("/")) return p;
        }
        return null;
    }

    static List<MountInfo> inspectMounts(String token, String containerId) {
        return inspectMounts(token, null, containerId);
    }

    static List<MountInfo> inspectMounts(String token, Arm64BuildWorkflow.BuildNode target, String containerId) {
        List<MountInfo> list = new ArrayList<>();
        String rawCmd = "docker inspect -f '{{range .Mounts}}{{.Type}}|{{.Source}}|{{.Destination}}|{{.RW}}\n{{end}}' " + shQuote(containerId);
        PtyClient.ExecResult r = ClusterExec.exec(token, target, rawCmd,
                ClusterContext.isRemote(target) ? 10000 : 6000, null);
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
        return inspectSummary(token, null, containerId);
    }

    static String inspectSummary(String token, Arm64BuildWorkflow.BuildNode target, String containerId) {
        String fmt = "名称: {{.Name}}\n镜像: {{.Config.Image}}\n状态: {{.State.Status}} (PID {{.State.Pid}})\n重启策略: {{.HostConfig.RestartPolicy.Name}}\n启动命令: {{.Config.Cmd}}\n环境变量:\n{{range .Config.Env}}  {{.}}\n{{end}}";
        String rawCmd = "docker inspect -f " + shQuote(fmt) + " " + shQuote(containerId);
        PtyClient.ExecResult r = ClusterExec.exec(token, target, rawCmd,
                ClusterContext.isRemote(target) ? 10000 : 6000, null);
        return r.exitCode == 0 ? r.output : ("Inspect 失败: " + r.output);
    }

    static List<FileEntry> listDir(String token, String dirPath) {
        return listDir(token, null, dirPath);
    }

    static List<FileEntry> listDir(String token, Arm64BuildWorkflow.BuildNode target, String dirPath) {
        List<FileEntry> list = new ArrayList<>();
        String cmd;
        if (ClusterContext.isRemote(target)) {
            if (!LanClusterManager.isSafeRemotePath(dirPath)) return list;
            cmd = LanClusterManager.rawListDirScript(dirPath);
        } else {
            String q = shQuote(dirPath);
            cmd = "mkdir -p " + q + " && for f in " + q + "/*; do [ -e \"$f\" ] || continue; " +
                    "n=$(basename \"$f\"); if [ -d \"$f\" ]; then printf 'D|0|%s\\n' \"$n\"; " +
                    "else sz=$(wc -c < \"$f\" 2>/dev/null || echo 0); printf 'F|%s|%s\\n' \"$sz\" \"$n\"; fi; done";
        }
        PtyClient.ExecResult r = ClusterExec.exec(token, target, cmd, ClusterContext.isRemote(target) ? 12000 : 8000, null);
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
        return readFileSafe(token, null, filePath);
    }

    static FileGuard.FileReadResult readFileSafe(String token, Arm64BuildWorkflow.BuildNode target, String filePath) {
        if (ClusterContext.isRemote(target)) {
            if (!LanClusterManager.isSafeRemotePath(filePath)) {
                return new FileGuard.FileReadResult(FileGuard.ReadStatus.PERMISSION_DENIED, "", -1, -1, "",
                        "非法远端路径：" + filePath);
            }
            PtyClient.ExecResult r = ClusterExec.exec(token, target, LanClusterManager.rawReadFileScript(filePath), 15000, null);
            return FileGuard.parseReadOutput(r.exitCode, r.output);
        }
        if (!FileGuard.isAllowedEditPath(filePath)) {
            return new FileGuard.FileReadResult(FileGuard.ReadStatus.PERMISSION_DENIED, "", -1, -1, "",
                    "仅允许读写 /persist/ 业务目录或命名卷 _data 目录");
        }
        PtyClient.ExecResult r = PtyClient.exec(token, FileGuard.buildSafeReadCommand(filePath), 10000, null);
        return FileGuard.parseReadOutput(r.exitCode, r.output);
    }

    static FileGuard.FileWriteResult writeFileSafe(String token, String filePath, String content,
                                                   long expectedSize, long expectedMtime, boolean forceOverwrite) {
        return writeFileSafe(token, null, filePath, content, expectedSize, expectedMtime, forceOverwrite);
    }

    static FileGuard.FileWriteResult writeFileSafe(String token, Arm64BuildWorkflow.BuildNode target, String filePath,
                                                   String content, long expectedSize, long expectedMtime, boolean forceOverwrite) {
        if (!ClusterContext.isRemote(target) && !FileGuard.isAllowedEditPath(filePath)) {
            return new FileGuard.FileWriteResult(FileGuard.WriteStatus.INVALID_PATH, "路径不在允许编辑范围内", -1, -1);
        }
        if (ClusterContext.isRemote(target) && !LanClusterManager.isWritableRemotePath(filePath)) {
            return new FileGuard.FileWriteResult(FileGuard.WriteStatus.INVALID_PATH, "不允许写入系统虚拟目录或非法路径", -1, -1);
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
        String cmd = ClusterContext.isRemote(target)
                ? LanClusterManager.rawWriteFileScript(filePath, bytes, expectedSize, expectedMtime, forceOverwrite)
                : FileGuard.buildSafeWriteCommand(filePath, bytes, expectedSize, expectedMtime, forceOverwrite);
        PtyClient.ExecResult r = ClusterExec.exec(token, target, cmd, ClusterContext.isRemote(target) ? 15000 : 12000, null);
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
        return mkdir(token, null, dirPath);
    }

    static PtyClient.ExecResult mkdir(String token, Arm64BuildWorkflow.BuildNode target, String dirPath) {
        if (ClusterContext.isRemote(target)) {
            if (!LanClusterManager.isWritableRemotePath(dirPath)) {
                return new PtyClient.ExecResult(-1, "不允许在系统虚拟目录或非法路径下新建目录");
            }
            return ClusterExec.exec(token, target, "mkdir -p " + shQuote(dirPath), 10000, null);
        }
        if (!FileGuard.isAllowedEditPath(dirPath)) {
            return new PtyClient.ExecResult(-1, "仅允许在 /persist/ 业务目录下新建目录");
        }
        return PtyClient.exec(token, "mkdir -p " + shQuote(dirPath) + " && sync", 6000, null);
    }

    static PtyClient.ExecResult deletePath(String token, String targetPath) {
        return deletePath(token, null, targetPath);
    }

    static PtyClient.ExecResult deletePath(String token, Arm64BuildWorkflow.BuildNode target, String targetPath) {
        if (ClusterContext.isRemote(target)) {
            if (!LanClusterManager.isWritableRemotePath(targetPath)) {
                return new PtyClient.ExecResult(-1, "不允许删除系统虚拟目录或非法路径");
            }
            return ClusterExec.exec(token, target, "rm -rf " + shQuote(targetPath), 12000, null);
        }
        if (!FileGuard.isAllowedEditPath(targetPath)) {
            return new PtyClient.ExecResult(-1, "仅允许删除 /persist/ 下业务子路径");
        }
        return PtyClient.exec(token, "rm -rf " + shQuote(targetPath) + " && sync", 8000, null);
    }

    /** v6.5 Validates and normalizes container memory limit (e.g. "256m", "1g", "512" -> "512m"). */
    static String sanitizeMemoryLimit(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.US);
        if (s.isEmpty()) return "";
        if (s.matches("[0-9]+")) {
            long mb = Long.parseLong(s);
            if (mb < 16 || mb > 4096) return "";
            return mb + "m";
        }
        if (s.matches("[0-9]+m")) {
            long mb = Long.parseLong(s.substring(0, s.length() - 1));
            if (mb < 16 || mb > 4096) return "";
            return mb + "m";
        }
        if (s.matches("[0-9]+(\\.[0-9]+)?g")) {
            double gb = Double.parseDouble(s.substring(0, s.length() - 1));
            long mb = Math.round(gb * 1024.0);
            if (mb < 16 || mb > 4096) return "";
            return mb + "m";
        }
        return "";
    }

    /** v6.5 Validates and normalizes container CPU limit (e.g. "0.5", "1", "2.0" -> "0.5", "1", "2.0"). */
    static String sanitizeCpuLimit(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || !s.matches("[0-9]+(\\.[0-9]+)?")) return "";
        try {
            double v = Double.parseDouble(s);
            if (v < 0.1 || v > 8.0) return "";
            return s;
        } catch (NumberFormatException e) {
            return "";
        }
    }

    static String buildRunCommand(String image, String name, String portsText, String mountsText,
                                  String envText, String extraCmd, String restartPolicy) {
        return buildRunCommand(image, name, portsText, mountsText, envText, extraCmd, restartPolicy, null, null);
    }

    static String buildRunCommand(String image, String name, String portsText, String mountsText,
                                  String envText, String extraCmd, String restartPolicy,
                                  String memoryLimit, String cpuLimit) {
        StringBuilder sb = new StringBuilder("docker run -d");
        if (name != null && !name.trim().isEmpty()) {
            sb.append(" --name ").append(shQuote(name.trim()));
        }
        if (restartPolicy != null && !restartPolicy.isEmpty() && !"no".equals(restartPolicy)) {
            sb.append(" --restart ").append(shQuote(restartPolicy));
        }
        String mem = sanitizeMemoryLimit(memoryLimit);
        if (!mem.isEmpty()) {
            sb.append(" --memory ").append(shQuote(mem));
        }
        String cpu = sanitizeCpuLimit(cpuLimit);
        if (!cpu.isEmpty()) {
            sb.append(" --cpus ").append(shQuote(cpu));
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
            for (String tok : splitShellArgs(extraCmd)) {
                sb.append(" ").append(shQuote(tok));
            }
        }
        return sb.toString();
    }

    /** Safely split command arguments (respecting single/double quotes) so each token can be shQuoted. */
    static List<String> splitShellArgs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false, inDouble = false, escaped = false, hasToken = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (escaped) {
                cur.append(c);
                escaped = false;
                hasToken = true;
            } else if (c == '\\' && !inSingle) {
                escaped = true;
                hasToken = true;
            } else if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                hasToken = true;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
                hasToken = true;
            } else if (Character.isWhitespace(c) && !inSingle && !inDouble) {
                if (hasToken) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    hasToken = false;
                }
            } else {
                cur.append(c);
                hasToken = true;
            }
        }
        if (hasToken) out.add(cur.toString());
        return out;
    }

    static final class ComposeStackStatus {
        final int total;
        final int running;
        final String label;

        ComposeStackStatus(int total, int running, String label) {
            this.total = total;
            this.running = running;
            this.label = label;
        }

        boolean canStop() { return running > 0; }
        boolean canDown() { return total > 0; }
        boolean canLogs() { return total > 0; }
    }

    /**
     * Resolve live Compose stack container counts from Docker container list.
     * Matches standard Docker Compose naming prefixes (<project>-<svc>-<n> / <project>_<svc>_<n>).
     */
    static ComposeStackStatus resolveComposeStackStatus(String composeProjectName, List<ContainerInfo> containers) {
        if (composeProjectName == null || composeProjectName.trim().isEmpty() || containers == null || containers.isEmpty()) {
            return new ComposeStackStatus(0, 0, "未部署");
        }
        String norm = composeProjectName.trim().toLowerCase(Locale.US);
        String dashPrefix = norm + "-";
        String underPrefix = norm + "_";
        int total = 0;
        int running = 0;
        for (ContainerInfo c : containers) {
            if (c == null || c.name == null) continue;
            String cn = c.name.trim().toLowerCase(Locale.US);
            if (cn.equals(norm) || cn.startsWith(dashPrefix) || cn.startsWith(underPrefix)) {
                total++;
                if (c.isRunning()) running++;
            }
        }
        if (total == 0) return new ComposeStackStatus(0, 0, "未部署");
        if (running == total) return new ComposeStackStatus(total, running, "运行中 " + running + "/" + total);
        if (running > 0) return new ComposeStackStatus(total, running, "部分运行 " + running + "/" + total);
        return new ComposeStackStatus(total, 0, "已停止 0/" + total);
    }

    /**
     * Filter containers by status mode (0=all, 1=running, 2=stopped) and case-insensitive keyword
     * matching name, image, ports, or container ID.
     */
    static List<ContainerInfo> filterContainers(List<ContainerInfo> all, int filterMode, String query) {
        List<ContainerInfo> out = new ArrayList<>();
        if (all == null || all.isEmpty()) return out;
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        for (ContainerInfo c : all) {
            if (c == null) continue;
            if (filterMode == 1 && !c.isRunning()) continue;
            if (filterMode == 2 && c.isRunning()) continue;
            if (!q.isEmpty()) {
                String hay = ((c.name == null ? "" : c.name) + " "
                        + (c.image == null ? "" : c.image) + " "
                        + (c.ports == null ? "" : c.ports) + " "
                        + (c.id == null ? "" : c.id)).toLowerCase(Locale.US);
                if (!hay.contains(q)) continue;
            }
            out.add(c);
        }
        return out;
    }
}
