package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v11.7.0 Pure-Java Hypervisor Discovery, Lifecycle & Snapshot Engine.
 *
 * Supports:
 * - Ubuntu KVM / libvirt (virsh)
 * - Mac VMPal (CLI verified on host macOS)
 *
 * Zero android.* or org.json.* dependencies; uses MiniJson and DockerClient.shQuote.
 */
final class LabHypervisorEngine {

    static final String KVM_LIST_MARKER = "===U39_KVM_LIST===";
    static final String KVM_IPS_MARKER = "===U39_KVM_IPS===";
    static final String VMPAL_MISSING_MARKER = "U39_VMPAL_MISSING";
    static final String VIRSH_MISSING_MARKER = "U39_VIRSH_UNAVAILABLE";

    static final String VMPAL_RESOLVE =
            "vmpal_run() { "
            + "if command -v vmpal >/dev/null 2>&1; then vmpal \"$@\"; "
            + "elif [ -x \"/Applications/VMPal.app/Contents/Helpers/VMPalMachine.app/Contents/MacOS/VMPalMachine\" ]; then "
            + "\"/Applications/VMPal.app/Contents/Helpers/VMPalMachine.app/Contents/MacOS/VMPalMachine\" --cli \"$@\"; "
            + "else echo \"U39_VMPAL_MISSING\"; exit 127; fi; }";

    private static final String VIRSH_RESOLVE =
            "LANG=C; export LANG; "
            + "if command -v virsh >/dev/null 2>&1 && virsh list --all >/dev/null 2>&1; then V=\"virsh\"; "
            + "elif command -v virsh >/dev/null 2>&1 && sudo -n virsh list --all >/dev/null 2>&1; then V=\"sudo -n virsh\"; "
            + "else echo \"" + VIRSH_MISSING_MARKER + "\"; exit 127; fi";

    private static final Pattern IPV4_PATTERN = Pattern.compile("\\b((?:\\d{1,3}\\.){3}\\d{1,3})(?:/\\d{1,2})?\\b");

    private static final String[] KVM_KNOWN_STATES = new String[] {
            "in shutdown",
            "shut off",
            "pmsuspended",
            "running",
            "idle",
            "paused",
            "crashed",
            "dying",
            "blocked",
            "no state"
    };

    enum HypervisorType {
        NONE("未绑定"),
        KVM_LIBVIRT("Ubuntu KVM / libvirt"),
        MAC_VMPAL("Mac VMPal");

        final String label;

        HypervisorType(String label) {
            this.label = label;
        }

        static HypervisorType fromName(String raw) {
            if (raw == null || raw.trim().isEmpty()) return NONE;
            String k = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            if ("KVM".equals(k) || "LIBVIRT".equals(k) || "KVM_LIBVIRT".equals(k)) {
                return KVM_LIBVIRT;
            }
            if ("VMPAL".equals(k) || "MAC_VMPAL".equals(k) || "MAC".equals(k)) {
                return MAC_VMPAL;
            }
            for (HypervisorType t : values()) {
                if (t.name().equals(k)) return t;
            }
            return NONE;
        }
    }

    static final class VmEntry {
        final String id;
        final String name;
        final String state;
        final String osInfo;
        final String ipAddress;
        final int vcpus;
        final double memoryGb;
        final double diskUsedGb;
        final HypervisorType type;

        VmEntry(String id, String name, String state, String osInfo, String ipAddress,
                int vcpus, double memoryGb, double diskUsedGb, HypervisorType type) {
            this.id = id == null ? "" : id.trim();
            this.name = name == null ? "" : name.trim();
            this.state = state == null ? "" : state.trim();
            this.osInfo = osInfo == null ? "" : osInfo.trim();
            this.ipAddress = ipAddress == null ? "" : ipAddress.trim();
            this.vcpus = Math.max(0, vcpus);
            this.memoryGb = Math.max(0.0, memoryGb);
            this.diskUsedGb = Math.max(0.0, diskUsedGb);
            this.type = type == null ? HypervisorType.NONE : type;
        }

        boolean isRunning() {
            return "running".equalsIgnoreCase(state);
        }

        String keyForAction() {
            if (type == HypervisorType.MAC_VMPAL && !id.isEmpty()) {
                return id;
            }
            return !name.isEmpty() ? name : id;
        }
    }

    static final class VmSnapshot {
        final String name;
        final String createdAt;
        final String state;
        final String description;

        VmSnapshot(String name, String createdAt, String state, String description) {
            this.name = name == null ? "" : name.trim();
            this.createdAt = createdAt == null ? "" : createdAt.trim();
            this.state = state == null ? "" : state.trim();
            this.description = description == null ? "" : description.trim();
        }
    }

    static final class VmListResult {
        final HypervisorType type;
        final List<VmEntry> vms;
        final String error;

        VmListResult(HypervisorType type, List<VmEntry> vms, String error) {
            this.type = type == null ? HypervisorType.NONE : type;
            this.vms = vms == null ? Collections.<VmEntry>emptyList() : Collections.unmodifiableList(new ArrayList<>(vms));
            this.error = error == null ? "" : error;
        }

        boolean hasError() {
            return !error.isEmpty();
        }
    }

    static final class VmSnapshotListResult {
        final String vmKey;
        final List<VmSnapshot> snapshots;
        final String error;

        VmSnapshotListResult(String vmKey, List<VmSnapshot> snapshots, String error) {
            this.vmKey = vmKey == null ? "" : vmKey;
            this.snapshots = snapshots == null ? Collections.<VmSnapshot>emptyList() : Collections.unmodifiableList(new ArrayList<>(snapshots));
            this.error = error == null ? "" : error;
        }

        boolean hasError() {
            return !error.isEmpty();
        }
    }

    private LabHypervisorEngine() {}

    // =========================================================================
    // UBUNTU KVM / LIBVIRT (virsh)
    // =========================================================================

    static String buildKvmListCommand() {
        return VIRSH_RESOLVE
                + "; echo " + DockerClient.shQuote(KVM_LIST_MARKER)
                + "; $V list --all"
                + "; echo " + DockerClient.shQuote(KVM_IPS_MARKER)
                + "; $V list --name --state-running 2>/dev/null | while IFS= read -r vm; do"
                + " [ -z \"$vm\" ] && continue;"
                + " printf 'VM:%s\\n' \"$vm\";"
                + " $V domifaddr \"$vm\" --source lease 2>/dev/null || true;"
                + " $V domifaddr \"$vm\" --source agent 2>/dev/null || true;"
                + " $V domifaddr \"$vm\" --source arp 2>/dev/null || true;"
                + " echo 'VM_END';"
                + " done";
    }

    static VmListResult parseKvmListOutput(String stdout) {
        if (stdout == null || stdout.trim().isEmpty()) {
            return new VmListResult(HypervisorType.KVM_LIBVIRT, Collections.<VmEntry>emptyList(), "宿主机未返回 virsh 输出");
        }
        if (stdout.contains(VIRSH_MISSING_MARKER)) {
            return new VmListResult(HypervisorType.KVM_LIBVIRT, Collections.<VmEntry>emptyList(),
                    "未检测到可用的 virsh 命令，或当前 SSH 用户缺少 libvirt 免密权限");
        }

        String normalized = stdout.replace("\r\n", "\n").replace('\r', '\n');
        int listIdx = normalized.indexOf(KVM_LIST_MARKER);
        int ipsIdx = normalized.indexOf(KVM_IPS_MARKER);

        String listBlock;
        String ipsBlock = "";
        if (listIdx >= 0) {
            int start = listIdx + KVM_LIST_MARKER.length();
            if (ipsIdx > start) {
                listBlock = normalized.substring(start, ipsIdx);
                ipsBlock = normalized.substring(ipsIdx + KVM_IPS_MARKER.length());
            } else {
                listBlock = normalized.substring(start);
            }
        } else if (ipsIdx >= 0) {
            listBlock = normalized.substring(0, ipsIdx);
            ipsBlock = normalized.substring(ipsIdx + KVM_IPS_MARKER.length());
        } else {
            listBlock = normalized;
        }

        Map<String, String> ipByVm = parseKvmIpsBlock(ipsBlock);
        List<VmEntry> vms = new ArrayList<>();
        String[] lines = listBlock.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("---")) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.startsWith("id ") && lower.contains("name") && lower.contains("state")) continue;

            // Format: <Id>  <Name>  <State>
            int firstSpace = indexOfWhitespace(line);
            if (firstSpace <= 0) continue;
            String idCol = line.substring(0, firstSpace).trim();
            if (!"-".equals(idCol) && !isDigits(idCol)) continue;

            String rest = line.substring(firstSpace).trim();
            if (rest.isEmpty()) continue;

            String state = "";
            String name = "";
            String restLower = rest.toLowerCase(Locale.ROOT);
            for (String known : KVM_KNOWN_STATES) {
                if (restLower.endsWith(" " + known) || restLower.endsWith("\t" + known)) {
                    state = known;
                    name = rest.substring(0, rest.length() - known.length()).trim();
                    break;
                }
            }
            if (name.isEmpty()) {
                int lastSpace = lastIndexOfWhitespace(rest);
                if (lastSpace <= 0) continue;
                name = rest.substring(0, lastSpace).trim();
                state = rest.substring(lastSpace).trim();
            }
            if (name.isEmpty()) continue;

            String canonicalState = normalizeState(state);
            String ip = ipByVm.containsKey(name) ? ipByVm.get(name) : "";
            String entryId = "-".equals(idCol) ? name : idCol;
            vms.add(new VmEntry(entryId, name, canonicalState, "KVM / libvirt", ip, 0, 0.0, 0.0, HypervisorType.KVM_LIBVIRT));
        }

        return new VmListResult(HypervisorType.KVM_LIBVIRT, vms, "");
    }

    private static Map<String, String> parseKvmIpsBlock(String ipsBlock) {
        Map<String, String> ipByVm = new LinkedHashMap<>();
        if (ipsBlock == null || ipsBlock.trim().isEmpty()) return ipByVm;
        String currentVm = null;
        String[] lines = ipsBlock.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("VM:")) {
                currentVm = line.substring(3).trim();
                continue;
            }
            if ("VM_END".equals(line)) {
                currentVm = null;
                continue;
            }
            if (currentVm == null || currentVm.isEmpty()) continue;
            if (ipByVm.containsKey(currentVm)) continue;
            if (line.startsWith("---") || line.toLowerCase(Locale.ROOT).startsWith("name ")) continue;

            Matcher m = IPV4_PATTERN.matcher(line);
            while (m.find()) {
                String candidate = m.group(1);
                if (isUsableVmIpv4(candidate)) {
                    ipByVm.put(currentVm, candidate);
                    break;
                }
            }
        }
        return ipByVm;
    }

    static String buildKvmActionCommand(String vmName, String action) {
        String safeName = requireNonEmpty(vmName, "虚拟机名称不能为空");
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        String virshAction;
        switch (act) {
            case "start":
                virshAction = "start";
                break;
            case "shutdown":
                virshAction = "shutdown";
                break;
            case "destroy":
                virshAction = "destroy";
                break;
            case "reboot":
                virshAction = "reboot";
                break;
            default:
                throw new IllegalArgumentException("不支持的 KVM 操作: " + action);
        }
        return VIRSH_RESOLVE + "; $V " + virshAction + " " + DockerClient.shQuote(safeName);
    }

    static String buildKvmSnapshotListCommand(String vmName) {
        String safeName = requireNonEmpty(vmName, "虚拟机名称不能为空");
        return VIRSH_RESOLVE + "; $V snapshot-list --domain " + DockerClient.shQuote(safeName);
    }

    static VmSnapshotListResult parseKvmSnapshotListOutput(String vmName, String stdout) {
        if (stdout == null) {
            return new VmSnapshotListResult(vmName, Collections.<VmSnapshot>emptyList(), "无快照输出");
        }
        if (stdout.contains(VIRSH_MISSING_MARKER)) {
            return new VmSnapshotListResult(vmName, Collections.<VmSnapshot>emptyList(),
                    "未检测到可用的 virsh 命令，或缺少 libvirt 权限");
        }
        List<VmSnapshot> list = new ArrayList<>();
        String[] lines = stdout.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("---")) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.startsWith("name") && lower.contains("creation time")) continue;

            // Typical: " snap-before-upgrade   2026-12-26 10:20:30 +0800   shutoff"
            String[] cols = line.split("\\s{2,}");
            if (cols.length >= 3) {
                list.add(new VmSnapshot(cols[0].trim(), cols[1].trim(), cols[2].trim(), ""));
            } else {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2) {
                    String sName = parts[0].trim();
                    String sState = parts[parts.length - 1].trim();
                    StringBuilder created = new StringBuilder();
                    for (int i = 1; i < parts.length - 1; i++) {
                        if (created.length() > 0) created.append(' ');
                        created.append(parts[i]);
                    }
                    list.add(new VmSnapshot(sName, created.toString(), sState, ""));
                }
            }
        }
        return new VmSnapshotListResult(vmName, list, "");
    }

    static String buildKvmSnapshotCreateCommand(String vmName, String snapName) {
        String safeName = requireNonEmpty(vmName, "虚拟机名称不能为空");
        String safeSnap = sanitizeSnapshotName(snapName);
        if (safeSnap.isEmpty()) throw new IllegalArgumentException("快照名称不合法");
        return VIRSH_RESOLVE + "; $V snapshot-create-as --domain " + DockerClient.shQuote(safeName)
                + " --name " + DockerClient.shQuote(safeSnap);
    }

    static String buildKvmSnapshotRevertCommand(String vmName, String snapName) {
        String safeName = requireNonEmpty(vmName, "虚拟机名称不能为空");
        String safeSnap = sanitizeSnapshotName(snapName);
        if (safeSnap.isEmpty()) throw new IllegalArgumentException("快照名称不合法");
        return VIRSH_RESOLVE + "; $V snapshot-revert --domain " + DockerClient.shQuote(safeName)
                + " --snapshotname " + DockerClient.shQuote(safeSnap);
    }

    static String buildKvmSnapshotDeleteCommand(String vmName, String snapName) {
        String safeName = requireNonEmpty(vmName, "虚拟机名称不能为空");
        String safeSnap = sanitizeSnapshotName(snapName);
        if (safeSnap.isEmpty()) throw new IllegalArgumentException("快照名称不合法");
        return VIRSH_RESOLVE + "; $V snapshot-delete --domain " + DockerClient.shQuote(safeName)
                + " --snapshotname " + DockerClient.shQuote(safeSnap);
    }

    // =========================================================================
    // MAC VMPAL
    // =========================================================================

    static String buildVmpalListCommand() {
        return VMPAL_RESOLVE + "; vmpal_run list --json";
    }

    static VmListResult parseVmpalListJson(String stdout) {
        if (stdout == null || stdout.trim().isEmpty()) {
            return new VmListResult(HypervisorType.MAC_VMPAL, Collections.<VmEntry>emptyList(), "宿主机未返回 VMPal 输出");
        }
        if (stdout.contains(VMPAL_MISSING_MARKER)) {
            return new VmListResult(HypervisorType.MAC_VMPAL, Collections.<VmEntry>emptyList(),
                    "宿主机未安装 VMPal CLI（未找到 vmpal 或 /Applications/VMPal.app）");
        }
        String jsonText = extractJsonObject(stdout);
        if (jsonText.isEmpty()) {
            return new VmListResult(HypervisorType.MAC_VMPAL, Collections.<VmEntry>emptyList(),
                    "VMPal 返回非 JSON 内容: " + truncate(stdout.trim(), 120));
        }
        try {
            Map<String, Object> root = MiniJson.parseObject(jsonText);
            if (root == null) {
                return new VmListResult(HypervisorType.MAC_VMPAL, Collections.<VmEntry>emptyList(), "解析 VMPal JSON 失败");
            }
            List<Object> arr = MiniJson.optArray(root, "vms");
            List<VmEntry> vms = new ArrayList<>();
            if (arr != null) {
                for (Object item : arr) {
                    if (!(item instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) item;
                    String id = MiniJson.optString(m, "id", "");
                    String name = MiniJson.optString(m, "name", id);
                    String state = normalizeState(MiniJson.optString(m, "state", "stopped"));
                    String system = MiniJson.optString(m, "system", "");
                    if (system.isEmpty()) system = MiniJson.optString(m, "guest", "VMPal");
                    String localIp = MiniJson.optString(m, "localAddress", "");
                    String internetIp = MiniJson.optString(m, "internetAddress", "");
                    String ip = !localIp.isEmpty() ? localIp : internetIp;
                    int vcpus = MiniJson.optInt(m, "cpuCount", 0);
                    double memGb = optDouble(m, "memoryGB", 0.0);
                    double diskGb = optDouble(m, "diskUsedGB", 0.0);
                    vms.add(new VmEntry(id, name, state, system, ip, vcpus, memGb, diskGb, HypervisorType.MAC_VMPAL));
                }
            }
            return new VmListResult(HypervisorType.MAC_VMPAL, vms, "");
        } catch (Exception e) {
            return new VmListResult(HypervisorType.MAC_VMPAL, Collections.<VmEntry>emptyList(),
                    "解析 VMPal JSON 异常: " + e.getMessage());
        }
    }

    static String buildVmpalActionCommand(String vmIdOrName, String action) {
        String safeTarget = requireNonEmpty(vmIdOrName, "虚拟机 ID 或名称不能为空");
        String quoted = DockerClient.shQuote(safeTarget);
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        switch (act) {
            case "start":
                return VMPAL_RESOLVE + "; vmpal_run start " + quoted + " --background --json";
            case "shutdown":
                return VMPAL_RESOLVE + "; vmpal_run stop " + quoted + " --json";
            case "destroy":
                return VMPAL_RESOLVE + "; vmpal_run stop " + quoted + " --force --json";
            case "suspend":
                return VMPAL_RESOLVE + "; vmpal_run suspend " + quoted + " --json";
            default:
                throw new IllegalArgumentException("不支持的 VMPal 操作: " + action);
        }
    }

    static String buildVmpalSnapshotListCommand(String vmId) {
        String safeId = requireNonEmpty(vmId, "虚拟机 ID 不能为空");
        return VMPAL_RESOLVE + "; vmpal_run snapshots " + DockerClient.shQuote(safeId) + " --json";
    }

    static VmSnapshotListResult parseVmpalSnapshotListJson(String vmId, String stdout) {
        if (stdout == null || stdout.trim().isEmpty()) {
            return new VmSnapshotListResult(vmId, Collections.<VmSnapshot>emptyList(), "宿主机未返回快照列表");
        }
        if (stdout.contains(VMPAL_MISSING_MARKER)) {
            return new VmSnapshotListResult(vmId, Collections.<VmSnapshot>emptyList(),
                    "宿主机未安装 VMPal CLI");
        }
        String jsonText = extractJsonObject(stdout);
        if (jsonText.isEmpty()) {
            return new VmSnapshotListResult(vmId, Collections.<VmSnapshot>emptyList(),
                    "VMPal 快照输出非 JSON: " + truncate(stdout.trim(), 120));
        }
        try {
            Map<String, Object> root = MiniJson.parseObject(jsonText);
            if (root == null) {
                return new VmSnapshotListResult(vmId, Collections.<VmSnapshot>emptyList(), "解析 VMPal 快照 JSON 失败");
            }
            List<Object> arr = MiniJson.optArray(root, "snapshots");
            List<VmSnapshot> out = new ArrayList<>();
            if (arr != null) {
                for (Object item : arr) {
                    if (item instanceof String) {
                        String n = ((String) item).trim();
                        if (!n.isEmpty()) out.add(new VmSnapshot(n, "", "", ""));
                    } else if (item instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = (Map<String, Object>) item;
                        String name = MiniJson.optString(m, "name", "");
                        if (name.isEmpty()) name = MiniJson.optString(m, "id", "");
                        String created = MiniJson.optString(m, "createdAt", "");
                        if (created.isEmpty()) created = MiniJson.optString(m, "created", "");
                        if (created.isEmpty()) created = MiniJson.optString(m, "date", "");
                        String state = MiniJson.optString(m, "state", "");
                        String desc = MiniJson.optString(m, "description", "");
                        if (!name.isEmpty()) {
                            out.add(new VmSnapshot(name, created, state, desc));
                        }
                    }
                }
            }
            return new VmSnapshotListResult(vmId, out, "");
        } catch (Exception e) {
            return new VmSnapshotListResult(vmId, Collections.<VmSnapshot>emptyList(),
                    "解析 VMPal 快照 JSON 异常: " + e.getMessage());
        }
    }

    static String buildVmpalSnapshotCreateCommand(String vmId, String snapName) {
        String safeId = requireNonEmpty(vmId, "虚拟机 ID 不能为空");
        String safeSnap = sanitizeSnapshotName(snapName);
        if (safeSnap.isEmpty()) throw new IllegalArgumentException("快照名称不合法");
        return VMPAL_RESOLVE + "; vmpal_run snapshot " + DockerClient.shQuote(safeId)
                + " " + DockerClient.shQuote(safeSnap) + " --json";
    }

    static String buildVmpalSnapshotRevertCommand(String vmId, String snapName) {
        String safeId = requireNonEmpty(vmId, "虚拟机 ID 不能为空");
        String safeSnap = sanitizeSnapshotName(snapName);
        if (safeSnap.isEmpty()) throw new IllegalArgumentException("快照名称不合法");
        return VMPAL_RESOLVE + "; vmpal_run revert " + DockerClient.shQuote(safeId)
                + " " + DockerClient.shQuote(safeSnap) + " --json";
    }

    static String buildVmpalSnapshotDeleteCommand(String vmId, String snapName) {
        String safeId = requireNonEmpty(vmId, "虚拟机 ID 不能为空");
        String safeSnap = sanitizeSnapshotName(snapName);
        if (safeSnap.isEmpty()) throw new IllegalArgumentException("快照名称不合法");
        return VMPAL_RESOLVE + "; vmpal_run delete-snapshot " + DockerClient.shQuote(safeId)
                + " " + DockerClient.shQuote(safeSnap) + " --json";
    }

    // =========================================================================
    // SHARED HELPERS
    // =========================================================================

    static String sanitizeSnapshotName(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        boolean lastDash = false;
        for (int i = 0; i < trimmed.length() && sb.length() < 48; i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!lastDash && sb.length() > 0) {
                    sb.append('-');
                    lastDash = true;
                }
            } else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                sb.append(c);
                lastDash = (c == '-');
            }
        }
        String res = sb.toString();
        while (res.endsWith("-")) {
            res = res.substring(0, res.length() - 1);
        }
        while (res.startsWith("-")) {
            res = res.substring(1);
        }
        if (res.isEmpty() || ".".equals(res) || "..".equals(res)) return "";
        return res;
    }

    static LabStore.LabHost toLabHost(String envId,
                                      VmEntry vm,
                                      String sshUser,
                                      int port,
                                      String jumpNodeId,
                                      LabStore.HostRole role) {
        if (vm == null || vm.ipAddress == null || vm.ipAddress.trim().isEmpty()) {
            return null;
        }
        String ip = vm.ipAddress.trim();
        String hostName = !vm.name.isEmpty() ? vm.name : ip;
        String note = vm.osInfo.isEmpty() ? ("Hypervisor: " + vm.type.label) : (vm.type.label + " · " + vm.osInfo);
        return new LabStore.LabHost(
                "",
                envId,
                hostName,
                ip,
                port > 0 ? port : 22,
                sshUser,
                SshKeyVault.AuthMode.PASSWORD,
                "",
                jumpNodeId == null ? "" : jumpNodeId.trim(),
                role == null ? LabStore.HostRole.WORKER : role,
                note
        );
    }

    private static String normalizeState(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "stopped";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("running".equals(lower) || "idle".equals(lower)) return "running";
        if ("shut off".equals(lower) || "shutoff".equals(lower) || "stopped".equals(lower) || "in shutdown".equals(lower)) {
            return "stopped";
        }
        if ("paused".equals(lower) || "suspended".equals(lower) || "pmsuspended".equals(lower)) {
            return lower;
        }
        return lower;
    }

    private static boolean isUsableVmIpv4(String ip) {
        if (!LabStore.isValidIpv4(ip)) return false;
        if (ip.startsWith("127.") || ip.startsWith("0.") || ip.startsWith("169.254.")) return false;
        return true;
    }

    private static String extractJsonObject(String raw) {
        if (raw == null) return "";
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) return "";
        return raw.substring(start, end + 1);
    }

    private static double optDouble(Map<String, Object> m, String key, double fallback) {
        if (m == null) return fallback;
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    private static String requireNonEmpty(String s, String errMsg) {
        if (s == null || s.trim().isEmpty()) throw new IllegalArgumentException(errMsg);
        return s.trim();
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return i;
        }
        return -1;
    }

    private static int lastIndexOfWhitespace(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            if (Character.isWhitespace(s.charAt(i))) return i;
        }
        return -1;
    }

    private static boolean isDigits(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : (s.substring(0, max) + "...");
    }
}
