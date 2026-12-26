package local.u39.containers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * v11.7.0 Pure-Java Role-Based Parallel Batch Execution Engine (Mini Ansible).
 *
 * Zero android.* or org.json.* dependencies for host JVM testing.
 */
final class LabBatchExecEngine {

    static final int MIN_CONCURRENCY = 1;
    static final int MAX_CONCURRENCY = 6;

    enum RoleFilter {
        ALL("全部节点"),
        CONTROL_PLANE("Control Plane"),
        WORKER("Worker"),
        OTHER("其他角色");

        final String label;

        RoleFilter(String label) {
            this.label = label;
        }
    }

    static final class CommandPreset {
        final String title;
        final String category;
        final String command;

        CommandPreset(String title, String category, String command) {
            this.title = title == null ? "" : title;
            this.category = category == null ? "" : category;
            this.command = command == null ? "" : command;
        }
    }

    static final class HostExecResult {
        final String hostId;
        final String hostName;
        final LabStore.HostRole role;
        final int exitCode;
        final long latencyMs;
        final String output;
        final boolean ok;

        HostExecResult(String hostId, String hostName, LabStore.HostRole role,
                       int exitCode, long latencyMs, String output, boolean ok) {
            this.hostId = hostId == null ? "" : hostId;
            this.hostName = hostName == null ? "" : hostName;
            this.role = role == null ? LabStore.HostRole.GENERIC : role;
            this.exitCode = exitCode;
            this.latencyMs = Math.max(0L, latencyMs);
            this.output = output == null ? "" : output;
            this.ok = ok;
        }
    }

    static final class BatchExecSummary {
        final String command;
        final List<HostExecResult> results;
        final long totalMs;

        BatchExecSummary(String command, List<HostExecResult> results, long totalMs) {
            this.command = command == null ? "" : command;
            this.results = results == null
                    ? Collections.<HostExecResult>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(results));
            this.totalMs = Math.max(0L, totalMs);
        }

        int passCount() {
            int n = 0;
            for (HostExecResult r : results) {
                if (r.ok) n++;
            }
            return n;
        }

        int failCount() {
            return results.size() - passCount();
        }

        String toMarkdownReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("## 批量并发执行报告\n\n");
            sb.append("- 命令：`").append(command.replace("`", "'")).append("`\n");
            sb.append("- 结果：成功 ").append(passCount())
                    .append(" / 失败 ").append(failCount())
                    .append("（共 ").append(results.size()).append(" 台，总耗时 ")
                    .append(totalMs).append("ms）\n\n");
            for (HostExecResult r : results) {
                sb.append("### ").append(r.hostName)
                        .append(" [").append(r.role.label).append("] — ")
                        .append(r.ok ? "OK" : "FAIL")
                        .append(" (exit=").append(r.exitCode)
                        .append(", ").append(r.latencyMs).append("ms)\n");
                String out = r.output.trim();
                if (out.length() > 1200) {
                    out = out.substring(0, 1200) + "\n...(truncated)";
                }
                sb.append("```text\n").append(out.isEmpty() ? "(无输出)" : out).append("\n```\n\n");
            }
            return sb.toString();
        }
    }

    interface HostRunner {
        HostExecResult run(LabStore.LabHost host, String command) throws Exception;
    }

    private LabBatchExecEngine() {}

    static List<LabStore.LabHost> selectHosts(List<LabStore.LabHost> all,
                                              RoleFilter filter,
                                              Set<String> explicitIds) {
        if (all == null || all.isEmpty()) return Collections.emptyList();
        List<LabStore.LabHost> out = new ArrayList<>();
        if (explicitIds != null && !explicitIds.isEmpty()) {
            for (LabStore.LabHost h : all) {
                if (h != null && explicitIds.contains(h.id)) {
                    out.add(h);
                }
            }
            return out;
        }
        RoleFilter f = filter == null ? RoleFilter.ALL : filter;
        for (LabStore.LabHost h : all) {
            if (h == null) continue;
            switch (f) {
                case ALL:
                    out.add(h);
                    break;
                case CONTROL_PLANE:
                    if (h.role == LabStore.HostRole.CONTROL_PLANE) out.add(h);
                    break;
                case WORKER:
                    if (h.role == LabStore.HostRole.WORKER) out.add(h);
                    break;
                case OTHER:
                    if (h.role != LabStore.HostRole.CONTROL_PLANE && h.role != LabStore.HostRole.WORKER) {
                        out.add(h);
                    }
                    break;
            }
        }
        return out;
    }

    static List<CommandPreset> defaultPresets() {
        return Collections.unmodifiableList(Arrays.asList(
                new CommandPreset(
                        "K8s 节点基础体检",
                        "K8s",
                        "uname -a; free -h; swapon --show; systemctl is-active containerd kubelet 2>/dev/null || true"
                ),
                new CommandPreset(
                        "查看节点磁盘与 Inode",
                        "系统",
                        "df -hT / /var/lib/containerd /var/lib/kubelet 2>/dev/null | uniq"
                ),
                new CommandPreset(
                        "查看 crictl 运行容器",
                        "K8s",
                        "crictl ps 2>/dev/null || sudo -n crictl ps 2>/dev/null || echo \"crictl unavailable\""
                ),
                new CommandPreset(
                        "检查 kubelet 最近 25 行日志",
                        "K8s",
                        "journalctl -u kubelet -n 25 --no-pager 2>/dev/null || sudo -n journalctl -u kubelet -n 25 --no-pager 2>/dev/null || echo \"no kubelet journal\""
                ),
                new CommandPreset(
                        "网络端口与时间同步检查",
                        "网络",
                        "date -u; timedatectl status 2>/dev/null | head -n 6; ss -tlnp 2>/dev/null | head -n 15"
                ),
                new CommandPreset(
                        "查看内核与容器网络参数",
                        "K8s",
                        "sysctl net.ipv4.ip_forward net.bridge.bridge-nf-call-iptables 2>/dev/null || true"
                )
        ));
    }

    static BatchExecSummary runParallel(List<LabStore.LabHost> targets,
                                        final String command,
                                        int maxConcurrency,
                                        final HostRunner runner) {
        long startAll = System.currentTimeMillis();
        if (targets == null || targets.isEmpty()) {
            return new BatchExecSummary(command, Collections.<HostExecResult>emptyList(), 0L);
        }
        if (runner == null) {
            throw new IllegalArgumentException("HostRunner 不能为空");
        }
        int poolSize = Math.max(MIN_CONCURRENCY, Math.min(MAX_CONCURRENCY, maxConcurrency));
        poolSize = Math.min(poolSize, targets.size());

        ExecutorService pool = Executors.newFixedThreadPool(poolSize);
        List<Future<HostExecResult>> futures = new ArrayList<>(targets.size());
        try {
            for (final LabStore.LabHost host : targets) {
                futures.add(pool.submit(new Callable<HostExecResult>() {
                    @Override
                    public HostExecResult call() {
                        long t0 = System.currentTimeMillis();
                        try {
                            HostExecResult r = runner.run(host, command);
                            if (r != null) return r;
                            return new HostExecResult(host.id, host.name, host.role, -1,
                                    System.currentTimeMillis() - t0, "runner returned null", false);
                        } catch (Exception e) {
                            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                            return new HostExecResult(host.id, host.name, host.role, -1,
                                    System.currentTimeMillis() - t0, msg, false);
                        }
                    }
                }));
            }

            List<HostExecResult> ordered = new ArrayList<>(targets.size());
            for (int i = 0; i < targets.size(); i++) {
                LabStore.LabHost host = targets.get(i);
                try {
                    ordered.add(futures.get(i).get());
                } catch (Exception e) {
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    ordered.add(new HostExecResult(host.id, host.name, host.role, -1, 0L, msg, false));
                }
            }
            long totalMs = System.currentTimeMillis() - startAll;
            return new BatchExecSummary(command, ordered, totalMs);
        } finally {
            pool.shutdownNow();
        }
    }
}
