package local.u39.containers;

import java.util.*;

/**
 * v5.7 Docker Named Volume Repository (pure-Java inspect parser + batch Docker CLI).
 * Fixes v5.6 volume usage misjudgment by replacing truncated `docker ps --format {{.Mounts}}`
 * with structured batch `docker inspect` and strict 4-state semantics:
 * RUNNING_REFERENCE, STOPPED_REFERENCE, UNUSED, UNKNOWN.
 */
final class VolumeRepository {

    enum UsageState {
        RUNNING_REFERENCE("使用中"),
        STOPPED_REFERENCE("已停止引用"),
        UNUSED("空闲"),
        UNKNOWN("状态未知");

        final String label;
        UsageState(String label) { this.label = label; }
    }

    static final class VolumeRecord {
        final String name;
        final String driver;
        final String mountpoint;
        final String createdAt;
        final String composeProject;
        final UsageState usageState;
        final List<String> runningContainers;
        final List<String> stoppedContainers;
        final String statusDetail;

        VolumeRecord(String name, String driver, String mountpoint, String createdAt,
                     String composeProject, UsageState usageState,
                     List<String> runningContainers, List<String> stoppedContainers,
                     String statusDetail) {
            this.name = name == null ? "" : name;
            this.driver = (driver == null || driver.isEmpty()) ? "local" : driver;
            this.mountpoint = mountpoint == null ? "" : mountpoint;
            this.createdAt = cleanTemplateValue(createdAt);
            this.composeProject = cleanTemplateValue(composeProject);
            this.usageState = usageState == null ? UsageState.UNKNOWN : usageState;
            this.runningContainers = runningContainers == null
                    ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(runningContainers));
            this.stoppedContainers = stoppedContainers == null
                    ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(stoppedContainers));
            this.statusDetail = statusDetail == null ? "" : statusDetail;
        }

        List<String> allContainers() {
            List<String> all = new ArrayList<>(runningContainers.size() + stoppedContainers.size());
            all.addAll(runningContainers);
            all.addAll(stoppedContainers);
            return all;
        }

        boolean isSafePruneCandidate() {
            return usageState == UsageState.UNUSED;
        }
    }

    static final class Snapshot {
        final List<VolumeRecord> volumes;
        final boolean complete;
        final String errorReason;
        final long fetchedAtMs;

        Snapshot(List<VolumeRecord> volumes, boolean complete, String errorReason, long fetchedAtMs) {
            this.volumes = volumes == null
                    ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(volumes));
            this.complete = complete;
            this.errorReason = errorReason == null ? "" : errorReason;
            this.fetchedAtMs = fetchedAtMs;
        }

        List<VolumeRecord> pruneCandidates() {
            if (!complete) return Collections.emptyList();
            List<VolumeRecord> out = new ArrayList<>();
            for (VolumeRecord v : volumes) {
                if (v.isSafePruneCandidate()) out.add(v);
            }
            return out;
        }

        VolumeRecord findByName(String name) {
            if (name == null) return null;
            for (VolumeRecord v : volumes) {
                if (name.equals(v.name)) return v;
            }
            return null;
        }
    }

    static final class MountRef {
        final String containerName;
        final boolean running;
        MountRef(String containerName, boolean running) {
            this.containerName = containerName;
            this.running = running;
        }
    }

    static final String VOLUME_INSPECT_CMD =
            "VNAMES=$(docker volume ls -q 2>/dev/null); RC=$?; if [ $RC -ne 0 ]; then exit 21; fi; "
            + "if [ -n \"$VNAMES\" ]; then "
            + "docker volume inspect --format '{{.Name}}|{{.Driver}}|{{.Mountpoint}}|{{.CreatedAt}}|{{if .Labels}}{{index .Labels \"com.docker.compose.project\"}}{{end}}' $VNAMES; "
            + "fi";

    static final String CONTAINER_MOUNTS_INSPECT_CMD =
            "CIDS=$(docker ps -aq 2>/dev/null); RC=$?; if [ $RC -ne 0 ]; then exit 22; fi; "
            + "if [ -n \"$CIDS\" ]; then "
            + "docker inspect --format '{{.Name}}|{{.State.Running}}|{{range .Mounts}}{{.Type}}={{.Name}}={{.Source}};{{end}}' $CIDS; "
            + "fi";

    /**
     * Live batch query of all Docker named volumes and their exact container references.
     * Never misclassifies query failure/timeout as UNUSED.
     */
    static Snapshot inspectAll(String token) {
        long now = System.currentTimeMillis();
        if (token == null || token.isEmpty()) {
            return new Snapshot(Collections.emptyList(), false, "Docker 引擎未连接", now);
        }
        PtyClient.ExecResult volRes = PtyClient.exec(token, VOLUME_INSPECT_CMD, 10000, null);
        if (volRes.exitCode != 0) {
            String err = describeExecFailure("读取命名卷列表失败", volRes);
            return new Snapshot(Collections.emptyList(), false, err, now);
        }
        PtyClient.ExecResult ctrRes = PtyClient.exec(token, CONTAINER_MOUNTS_INSPECT_CMD, 10000, null);
        boolean mountsOk = (ctrRes.exitCode == 0);
        String mountErr = mountsOk ? "" : describeExecFailure("容器挂载关系检查失败", ctrRes);
        return buildSnapshot(volRes.output, mountsOk, ctrRes.output, mountErr, now);
    }

    /**
     * Live re-check of a single volume right before destructive actions (delete).
     */
    static VolumeRecord inspectSingle(String token, String volumeName) {
        Snapshot snap = inspectAll(token);
        VolumeRecord rec = snap.findByName(volumeName);
        if (rec != null) return rec;
        if (!snap.complete) {
            return new VolumeRecord(volumeName, "local", "", "", "",
                    UsageState.UNKNOWN, Collections.emptyList(), Collections.emptyList(),
                    snap.errorReason.isEmpty() ? "实时复核失败，无法确认引用状态" : snap.errorReason);
        }
        return null;
    }

    /**
     * Best-effort disk usage measurement for a volume mountpoint.
     * Returns "不可用" if unavailable or timed out.
     */
    static String measureSize(String token, String mountpoint) {
        if (token == null || token.isEmpty() || mountpoint == null || !mountpoint.startsWith("/")) {
            return "不可用";
        }
        PtyClient.ExecResult r = PtyClient.exec(token,
                "du -sh " + DockerClient.shQuote(mountpoint) + " 2>/dev/null | awk '{print $1}'", 6000, null);
        if (r.exitCode == 0 && r.output != null) {
            String s = r.output.trim();
            if (!s.isEmpty() && !s.contains("No such")) return s;
        }
        return "不可用";
    }

    /**
     * Pure-Java snapshot assembler (unit-testable without Docker).
     */
    static Snapshot buildSnapshot(String volumeInspectOutput,
                                  boolean mountsInspectSucceeded,
                                  String containerInspectOutput,
                                  String mountErrorReason,
                                  long nowMs) {
        Map<String, List<MountRef>> usageByVolume = mountsInspectSucceeded
                ? parseContainerVolumeMounts(containerInspectOutput)
                : Collections.emptyMap();

        List<VolumeRecord> records = new ArrayList<>();
        if (volumeInspectOutput != null && !volumeInspectOutput.trim().isEmpty()) {
            for (String rawLine : volumeInspectOutput.split("\n")) {
                String line = rawLine.replace("\r", "").trim();
                if (line.isEmpty()) continue;
                String[] cols = line.split("\\|", -1);
                if (cols.length < 2) continue;
                String name = cols[0].trim();
                if (name.isEmpty()) continue;
                String driver = cols[1].trim();
                String mp = cols.length >= 3 ? cols[2].trim() : "";
                String created = cols.length >= 4 ? cols[3].trim() : "";
                String compose = cols.length >= 5 ? cols[4].trim() : "";

                if (!mountsInspectSucceeded) {
                    String detail = (mountErrorReason == null || mountErrorReason.isEmpty())
                            ? "容器引用检查失败或超时，禁止按空闲卷处理"
                            : mountErrorReason;
                    records.add(new VolumeRecord(name, driver, mp, created, compose,
                            UsageState.UNKNOWN, Collections.emptyList(), Collections.emptyList(), detail));
                    continue;
                }

                List<MountRef> refs = usageByVolume.get(name);
                List<String> running = new ArrayList<>();
                List<String> stopped = new ArrayList<>();
                if (refs != null) {
                    for (MountRef ref : refs) {
                        if (ref.running) {
                            if (!running.contains(ref.containerName)) running.add(ref.containerName);
                        } else {
                            if (!stopped.contains(ref.containerName)) stopped.add(ref.containerName);
                        }
                    }
                }
                UsageState state;
                String detail;
                if (!running.isEmpty()) {
                    state = UsageState.RUNNING_REFERENCE;
                    detail = "运行中容器：" + String.join(", ", running)
                            + (stopped.isEmpty() ? "" : ("；已停止引用：" + String.join(", ", stopped)));
                } else if (!stopped.isEmpty()) {
                    state = UsageState.STOPPED_REFERENCE;
                    detail = "仍被已停止容器引用：" + String.join(", ", stopped);
                } else {
                    state = UsageState.UNUSED;
                    detail = "已完成全量容器 inspect 复核，当前无任何容器引用";
                }
                records.add(new VolumeRecord(name, driver, mp, created, compose,
                        state, running, stopped, detail));
            }
        }
        return new Snapshot(records, mountsInspectSucceeded, mountErrorReason, nowMs);
    }

    /**
     * Pure-Java parser for `CONTAINER_MOUNTS_INSPECT_CMD`.
     * Format per line: `/containerName|true|volume=vol_name=/var/lib/docker/...;bind==/persist/data;tmpfs==;`
     * Strictly filters `type == "volume"` so bind/tmpfs mounts never pollute named volume references.
     */
    static Map<String, List<MountRef>> parseContainerVolumeMounts(String inspectOutput) {
        Map<String, List<MountRef>> map = new LinkedHashMap<>();
        if (inspectOutput == null || inspectOutput.trim().isEmpty()) return map;
        for (String rawLine : inspectOutput.split("\n")) {
            String line = rawLine.replace("\r", "").trim();
            if (line.isEmpty()) continue;
            String[] cols = line.split("\\|", -1);
            if (cols.length < 3) continue;
            String ctrName = cols[0].trim();
            if (ctrName.startsWith("/")) ctrName = ctrName.substring(1);
            if (ctrName.isEmpty()) continue;
            boolean running = "true".equalsIgnoreCase(cols[1].trim());
            String mountsStr = cols[2].trim();
            if (mountsStr.isEmpty()) continue;

            for (String entry : mountsStr.split(";")) {
                String e = entry.trim();
                if (e.isEmpty()) continue;
                String[] parts = e.split("=", -1);
                if (parts.length < 2) continue;
                String type = parts[0].trim();
                String volName = parts[1].trim();
                if (!"volume".equalsIgnoreCase(type) || volName.isEmpty()) continue;
                List<MountRef> list = map.get(volName);
                if (list == null) {
                    list = new ArrayList<>();
                    map.put(volName, list);
                }
                boolean dup = false;
                for (MountRef existing : list) {
                    if (existing.containerName.equals(ctrName)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) list.add(new MountRef(ctrName, running));
            }
        }
        return map;
    }

    private static String cleanTemplateValue(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.isEmpty() || "<no value>".equals(s) || "<nil>".equals(s)) return "";
        return s;
    }

    private static String describeExecFailure(String prefix, PtyClient.ExecResult r) {
        if (r == null) return prefix + "（无返回）";
        if (r.exitCode == -1 || (r.output != null && r.output.contains("timeout"))) {
            return prefix + "（查询超时）";
        }
        String out = r.output == null ? "" : r.output.replace("\r", "").trim();
        if (out.length() > 120) out = out.substring(0, 120) + "…";
        return prefix + "（exit=" + r.exitCode + (out.isEmpty() ? "" : ("：" + out)) + "）";
    }
}
