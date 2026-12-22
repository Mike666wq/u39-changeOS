package local.u39.containers;

import java.util.*;

/**
 * 2.7 Multi-Distro Compatibility Specification & Evaluator (Alpine / Debian / Ubuntu ARM64).
 * Pure Java — unit-testable directly on host JVM.
 */
final class DistroSpec {
    private DistroSpec() {}

    static final class Profile {
        final String familyId;
        final String displayName;
        final String arch;
        final String rootfsFormat;
        final String initMode;
        final String runtimeLibc;
        final String ptyService;
        final String pkgManager;
        final int minMemMb;
        final String supportLevel; // "内置默认" / "SquashFS 导入适配"
        final String notes;

        Profile(String familyId, String displayName, String arch, String rootfsFormat,
                String initMode, String runtimeLibc, String ptyService, String pkgManager,
                int minMemMb, String supportLevel, String notes) {
            this.familyId = familyId;
            this.displayName = displayName;
            this.arch = arch;
            this.rootfsFormat = rootfsFormat;
            this.initMode = initMode;
            this.runtimeLibc = runtimeLibc;
            this.ptyService = ptyService;
            this.pkgManager = pkgManager;
            this.minMemMb = minMemMb;
            this.supportLevel = supportLevel;
            this.notes = notes;
        }
    }

    static final class CheckResult {
        final Profile matchedProfile;
        final boolean compatible;
        final boolean memoryTight;
        final String summary;
        final List<String> details;

        CheckResult(Profile matchedProfile, boolean compatible, boolean memoryTight,
                    String summary, List<String> details) {
            this.matchedProfile = matchedProfile;
            this.compatible = compatible;
            this.memoryTight = memoryTight;
            this.summary = summary;
            this.details = details;
        }
    }

    static List<Profile> supportedProfiles() {
        List<Profile> list = new ArrayList<>();
        list.add(new Profile(
                "alpine", "Alpine Linux ARM64 (3.20+)", "arm64 (aarch64)", "SquashFS (hsqs/sqsh)",
                "/sbin/u39-init + overlayfs /persist", "musl libc", "u39pty (127.0.0.1:18089)", "apk",
                512, "内置默认", "最低内存开销，内置 Docker 29.9 与 Compose，适合长期常驻服务"
        ));
        list.add(new Profile(
                "debian", "Debian ARM64 (Bookworm / Trixie)", "arm64 (aarch64)", "SquashFS (hsqs/sqsh)",
                "/sbin/u39-init + u39pty 注入", "glibc 2.36+", "u39pty (127.0.0.1:18089)", "apt",
                768, "SquashFS 导入适配", "完整 glibc 生态，适合 Python 科学计算、C/C++ 与常用开发工具"
        ));
        list.add(new Profile(
                "ubuntu", "Ubuntu ARM64 (22.04 / 24.04 LTS)", "arm64 (aarch64)", "SquashFS (hsqs/sqsh)",
                "/sbin/u39-init + u39pty 注入", "glibc 2.35+", "u39pty (127.0.0.1:18089)", "apt",
                768, "SquashFS 导入适配", "软件源丰富，建议为实例分配 ≥768 MiB 内存并关闭不必要后台守护进程"
        ));
        return Collections.unmodifiableList(list);
    }

    static Profile matchProfile(String nameOrId) {
        String low = nameOrId == null ? "" : nameOrId.toLowerCase(Locale.ROOT);
        List<Profile> all = supportedProfiles();
        if (low.contains("debian") || low.contains("bookworm") || low.contains("trixie")) return all.get(1);
        if (low.contains("ubuntu") || low.contains("jammy") || low.contains("noble")) return all.get(2);
        return all.get(0);
    }

    /** Evaluate a DistroInfo against the U39 ARM64 UML compatibility specification. */
    static CheckResult evaluate(DistroStore.DistroInfo distro, int instanceMemMb) {
        List<String> details = new ArrayList<>();
        if (distro == null) {
            return new CheckResult(supportedProfiles().get(0), false, false, "无效发行版信息", details);
        }
        Profile prof = matchProfile(distro.name + " " + distro.id);
        boolean archOk = "arm64".equalsIgnoreCase(distro.arch) || "aarch64".equalsIgnoreCase(distro.arch);
        boolean memTight = instanceMemMb < prof.minMemMb;
        details.add("CPU 架构：" + distro.arch + (archOk ? "（满足 ARM64 要求）" : "（不兼容，必须为 arm64）"));
        details.add("根文件系统格式：" + prof.rootfsFormat);
        details.add("初始化与 PTY：" + prof.initMode + " / " + prof.ptyService);
        details.add("运行库与包管理器：" + prof.runtimeLibc + " / " + prof.pkgManager);
        details.add("内存要求：建议 ≥" + prof.minMemMb + " MiB，当前实例 " + instanceMemMb + " MiB"
                + (memTight ? "（偏紧，建议调高）" : "（满足）"));

        String summary;
        if (!archOk) summary = "不兼容（非 ARM64 架构）";
        else if (memTight) summary = "兼容（内存偏紧，建议 ≥" + prof.minMemMb + " MiB）";
        else summary = "完全兼容（" + prof.pkgManager + " · " + prof.runtimeLibc + "）";

        return new CheckResult(prof, archOk, memTight, summary, details);
    }

    /** Human-readable full specification table for Alpine / Debian / Ubuntu ARM64. */
    static String buildFullSpecText() {
        StringBuilder sb = new StringBuilder();
        sb.append("U39 ARM64 UML 多发行版兼容规范（2.7）\n");
        sb.append("----------------------------------------\n");
        sb.append("统一底线要求：\n");
        sb.append("• 架构：linux/arm64 (aarch64)\n");
        sb.append("• 镜像格式：SquashFS（魔数 hsqs/sqsh，单镜像 ≤1.5 GiB）\n");
        sb.append("• 挂载约定：/persist 挂载独立 ext4 数据盘，系统根只读+tmpfs\n");
        sb.append("• 控制通道：内置或注入 /sbin/u39-init 与 u39pty (127.0.0.1:18089)\n\n");
        for (Profile p : supportedProfiles()) {
            sb.append("【").append(p.displayName).append("】(").append(p.supportLevel).append(")\n");
            sb.append("  架构：").append(p.arch).append("  |  格式：").append(p.rootfsFormat).append('\n');
            sb.append("  运行库：").append(p.runtimeLibc).append("  |  包管理：").append(p.pkgManager).append('\n');
            sb.append("  初始化：").append(p.initMode).append("  |  PTY：").append(p.ptyService).append('\n');
            sb.append("  最低建议内存：").append(p.minMemMb).append(" MiB\n");
            sb.append("  说明：").append(p.notes).append("\n\n");
        }
        return sb.toString().trim();
    }
}
