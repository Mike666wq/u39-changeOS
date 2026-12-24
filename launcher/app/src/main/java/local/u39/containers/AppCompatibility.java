package local.u39.containers;

import java.util.*;
import java.util.regex.*;

/**
 * 2.5.2 Structured 9-Dimension Project Compatibility Analyzer for U39 ARM64 UML.
 * Evaluates ARM64 support, kernel/privilege requirements, memory fit, disk space,
 * service dependencies (DB/Redis), network access, persistence, image provenance,
 * and deployment mode. Explicitly marks UNKNOWN when evidence is insufficient.
 */
final class AppCompatibility {
    enum Level { OK, WARN, BLOCK, UNKNOWN }

    /** v5.9 4-tier compatibility classification for U39 ARM64 UML & Podman. */
    enum CompatTier {
        FULL_COMPATIBLE("已确认兼容"),
        CONDITIONAL("有条件兼容"),
        UNVERIFIED("待验证"),
        INCOMPATIBLE("不兼容");
        final String label;
        CompatTier(String label) { this.label = label; }
    }

    enum ArchEvidence {
        VERIFIED_SUPPORTED("已实测支持"),
        MANIFEST_ARM64("Manifest 确认 ARM64"),
        CATALOG_ESTIMATED("目录预估支持（未实测）"),
        ARCH_UNKNOWN("架构未知"),
        AUTH_REQUIRED("需要认证"),
        NETWORK_ERROR("网络失败"),
        AMD64_ONLY("仅支持 AMD64"),
        NOT_FOUND("镜像不存在"),
        PARTIAL_DEP_INCOMPATIBLE("部分依赖不兼容");
        final String label;
        ArchEvidence(String label) { this.label = label; }
    }

    static ArchEvidence classifyArchEvidence(OciRegistryClient.InspectResult oci, boolean verifiedOnDevice, boolean fromCuratedCatalog) {
        if (verifiedOnDevice) return ArchEvidence.VERIFIED_SUPPORTED;
        if (oci == null) return fromCuratedCatalog ? ArchEvidence.CATALOG_ESTIMATED : ArchEvidence.ARCH_UNKNOWN;
        switch (oci.status) {
            case ARM64_SUPPORTED: return ArchEvidence.MANIFEST_ARM64;
            case AMD64_ONLY: return ArchEvidence.AMD64_ONLY;
            case AUTH_REQUIRED: return ArchEvidence.AUTH_REQUIRED;
            case NOT_FOUND: return ArchEvidence.NOT_FOUND;
            case RATE_LIMITED:
            case OFFLINE: return ArchEvidence.NETWORK_ERROR;
            default: return ArchEvidence.ARCH_UNKNOWN;
        }
    }

    static final class CheckItem {
        final String key;
        final String label;
        final String statusText;
        final Level level;
        final String detail;

        CheckItem(String key, String label, String statusText, Level level, String detail) {
            this.key = key;
            this.label = label;
            this.statusText = statusText;
            this.level = level;
            this.detail = detail == null ? "" : detail;
        }
    }

    static final class Report {
        final String projectName;
        final String primaryImage;
        final List<CheckItem> items;
        final List<String> detectedDatabases;
        final List<String> detectedCaches;
        final List<String> detectedEnvVars;
        final List<String> missingConfigs;
        final List<String> specialRequirements;
        final List<String> blockers;
        final List<String> warnings;
        final int estimatedMemMb;
        final long estimatedDiskBytes;
        final boolean hasDatabase;
        final boolean deployBlocked;

        Report(String projectName, String primaryImage, List<CheckItem> items,
               List<String> detectedDatabases, List<String> detectedCaches,
               List<String> detectedEnvVars, List<String> missingConfigs,
               List<String> specialRequirements, List<String> blockers, List<String> warnings,
               int estimatedMemMb, long estimatedDiskBytes, boolean hasDatabase, boolean deployBlocked) {
            this.projectName = projectName;
            this.primaryImage = primaryImage;
            this.items = Collections.unmodifiableList(items);
            this.detectedDatabases = Collections.unmodifiableList(detectedDatabases);
            this.detectedCaches = Collections.unmodifiableList(detectedCaches);
            this.detectedEnvVars = Collections.unmodifiableList(detectedEnvVars);
            this.missingConfigs = Collections.unmodifiableList(missingConfigs);
            this.specialRequirements = Collections.unmodifiableList(specialRequirements);
            this.blockers = Collections.unmodifiableList(blockers);
            this.warnings = Collections.unmodifiableList(warnings);
            this.estimatedMemMb = estimatedMemMb;
            this.estimatedDiskBytes = estimatedDiskBytes;
            this.hasDatabase = hasDatabase;
            this.deployBlocked = deployBlocked;
        }

        CheckItem find(String key) {
            for (CheckItem ci : items) {
                if (ci.key.equals(key)) return ci;
            }
            return null;
        }

        CompatTier tier() {
            if (deployBlocked) return CompatTier.INCOMPATIBLE;
            boolean hasWarn = false, hasUnknown = false;
            for (CheckItem ci : items) {
                if (ci.level == Level.BLOCK) return CompatTier.INCOMPATIBLE;
                if (ci.level == Level.WARN) hasWarn = true;
                if (ci.level == Level.UNKNOWN) hasUnknown = true;
            }
            if (hasWarn) return CompatTier.CONDITIONAL;
            if (hasUnknown) return CompatTier.UNVERIFIED;
            return CompatTier.FULL_COMPATIBLE;
        }

        String podmanCompatibilityNote() {
            for (String s : specialRequirements) { 
                String sl = s.toLowerCase(Locale.ROOT);
                if (sl.contains("docker.sock")) {
                    return "依赖 docker.sock：推荐使用 Docker 运行时（Podman 需启用兼容 socket）";
                }
                if (sl.contains("privileged") || sl.contains("特权") || sl.contains("设备")) {
                    return "含特权/设备声明：无 Root Podman 与 UML 沙箱下可能受限";
                }
            }
            return "标准 OCI 容器：同时兼容 Docker 与 Podman（ARM64）";
        }

        String summaryLine() {
            int ok = 0, warn = 0, blk = 0, unk = 0;
            for (CheckItem ci : items) {
                if (ci.level == Level.OK) ok++;
                else if (ci.level == Level.WARN) warn++;
                else if (ci.level == Level.BLOCK) blk++;
                else unk++;
            }
            if (blk > 0) return "存在 " + blk + " 项阻塞（不建议直接部署）· 通过 " + ok + " · 警告 " + warn + " · 未知 " + unk;
            if (warn > 0 || unk > 0) return "可谨慎部署 · 通过 " + ok + " · 注意 " + warn + " · 未知 " + unk;
            return "完全兼容 U39 ARM64 · 全部 " + ok + " 项检查通过";
        }
    }

    static Report analyze(GitHubCatalog.DiscoveryResult dr,
                          OciRegistryClient.InspectResult primaryOci,
                          int instanceMemMb,
                          long freeDiskBytes,
                          boolean onlineEnabled) {
        String name = dr != null ? dr.fullName() : "";
        GitHubCatalog.ImageCandidate primary = (dr != null && !dr.candidates.isEmpty())
                ? dr.candidates.get(0) : null;
        String primaryImg = primary != null ? primary.imageRef : "";

        List<CheckItem> items = new ArrayList<>();
        Set<String> dbs = new LinkedHashSet<>();
        Set<String> caches = new LinkedHashSet<>();
        Set<String> envs = new LinkedHashSet<>();
        Set<String> missing = new LinkedHashSet<>();
        Set<String> special = new LinkedHashSet<>();
        List<String> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        String rawYaml = dr != null ? dr.rawComposeYaml : "";
        String lowerYaml = rawYaml.toLowerCase(Locale.ROOT);
        if (dr != null) {
            missing.addAll(dr.missingHints);
            special.addAll(dr.sensitiveWarnings);
            for (GitHubCatalog.ImageCandidate c : dr.candidates) {
                envs.addAll(c.envVars);
                classifyDependency(c.imageRef, dbs, caches);
                special.addAll(c.sensitiveFlags);
            }
        }
        classifyDependency(primaryImg, dbs, caches);
        if (lowerYaml.contains("postgres") || lowerYaml.contains("pg_password") || lowerYaml.contains("database_url=postgres")) {
            dbs.add("PostgreSQL");
        }
        if (lowerYaml.contains("mariadb") || lowerYaml.contains("mysql")) {
            dbs.add("MySQL/MariaDB");
        }
        if (lowerYaml.contains("mongo")) {
            dbs.add("MongoDB");
        }
        if (lowerYaml.contains("redis") || lowerYaml.contains("valkey")) {
            caches.add("Redis/Valkey");
        }
        if (lowerYaml.contains("devices:") || lowerYaml.contains("/dev/net/tun") || lowerYaml.contains("/dev/kvm")) {
            special.add("声明特殊设备映射（devices / /dev/*），UML 沙箱可能受限");
        }
        if (lowerYaml.contains("net_admin") || lowerYaml.contains("sys_admin") || lowerYaml.contains("bpf")) {
            special.add("请求特权内核能力（NET_ADMIN/SYS_ADMIN/BPF）");
        }

        // 1. ARM64 support (v6.0.2 strict evidence classification)
        if (primary == null) {
            items.add(new CheckItem("arm64", "ARM64 支持", ArchEvidence.ARCH_UNKNOWN.label, Level.UNKNOWN,
                    "未发现预构建镜像，无法验证 linux/arm64 清单"));
        } else if (primaryOci == null) {
            items.add(new CheckItem("arm64", "ARM64 支持", ArchEvidence.ARCH_UNKNOWN.label, Level.UNKNOWN,
                    "尚未完成 OCI Manifest/Index 架构检测，不得视为已验证兼容"));
        } else {
            ArchEvidence ev = classifyArchEvidence(primaryOci, false, false);
            if (ev == ArchEvidence.MANIFEST_ARM64) {
                String platInfo = primaryOci.platforms.isEmpty() ? "linux/arm64" : join(primaryOci.platforms);
                items.add(new CheckItem("arm64", "ARM64 支持", ev.label, Level.OK,
                        "OCI 清单确认支持 ARM64（" + platInfo + "）" + (primaryOci.digest.isEmpty() ? "" : " · " + primaryOci.digest)));
            } else if (ev == ArchEvidence.AMD64_ONLY) {
                items.add(new CheckItem("arm64", "ARM64 支持", ev.label, Level.BLOCK,
                        "仅提供 amd64 镜像，无法在 U39 ARM64 UML 原生运行"));
                blockers.add("主镜像 " + primaryImg + " 仅支持 amd64，不兼容 ARM64");
            } else if (ev == ArchEvidence.NOT_FOUND) {
                items.add(new CheckItem("arm64", "ARM64 支持", ev.label, Level.BLOCK,
                        "镜像或标签不存在：" + primaryImg));
                blockers.add("镜像或标签不存在：" + primaryImg);
            } else {
                items.add(new CheckItem("arm64", "ARM64 支持", ev.label, Level.UNKNOWN,
                        primaryOci.badgeText() + (primaryOci.detail.isEmpty() ? "" : " · " + primaryOci.detail)));
            }
        }

        // 2. Linux kernel requirements
        boolean hasKernelRisk = false;
        for (String s : special) {
            String sl = s.toLowerCase(Locale.ROOT);
            if (sl.contains("privileged") || sl.contains("特权") || sl.contains("设备")
                    || sl.contains("net_admin") || sl.contains("sys_admin") || sl.contains("bpf")
                    || sl.contains("network_mode: host")) {
                hasKernelRisk = true;
                break;
            }
        }
        if (hasKernelRisk) {
            items.add(new CheckItem("kernel", "Linux 内核要求", "待验证", Level.WARN,
                    "包含特权/设备/内核能力声明，在非 Root UML 沙箱中可能部分受限"));
            warnings.add("项目含特权或特殊设备要求，部署前请核对 Compose 配置");
        } else {
            items.add(new CheckItem("kernel", "Linux 内核要求", "满足", Level.OK,
                    "标准无特权容器运行时，适配 U39 ARM64 UML"));
        }

        // 3. Memory requirement
        int estMem = estimateMemoryMb(dr, dbs, caches);
        int availMem = instanceMemMb > 0 ? instanceMemMb : 512;
        if (estMem <= availMem * 0.65) {
            items.add(new CheckItem("memory", "内存要求", "满足", Level.OK,
                    "预计需求约 " + estMem + " MiB，当前实例上限 " + availMem + " MiB"));
        } else if (estMem <= availMem) {
            items.add(new CheckItem("memory", "内存要求", "紧张", Level.WARN,
                    "预计需求约 " + estMem + " MiB，接近当前实例 " + availMem + " MiB 上限，建议调至 768–1024 MiB"));
            warnings.add("内存偏紧（预计 " + estMem + " MiB / 实例上限 " + availMem + " MiB）");
        } else {
            items.add(new CheckItem("memory", "内存要求", "不足", Level.BLOCK,
                    "预计需求约 " + estMem + " MiB，超过当前实例 " + availMem + " MiB 上限"));
            blockers.add("实例内存不足（预计 " + estMem + " MiB > " + availMem + " MiB）");
        }

        // 4. Disk space
        long estDisk = (primaryOci != null && primaryOci.estimatedBytes > 0)
                ? Math.max(primaryOci.estimatedBytes * 3L, 128L * 1024 * 1024)
                : (dr != null && dr.multiService ? 512L * 1024 * 1024 : 200L * 1024 * 1024);
        if (freeDiskBytes <= 0) {
            items.add(new CheckItem("disk", "数据盘空间", "未知", Level.UNKNOWN,
                    "无法读取当前实例可用磁盘空间"));
        } else if (freeDiskBytes >= estDisk) {
            items.add(new CheckItem("disk", "数据盘空间", "满足", Level.OK,
                    "预计需要约 " + (estDisk / (1024 * 1024)) + " MiB，当前可用 " + GuestFiles.formatDiskSize(freeDiskBytes)));
        } else {
            items.add(new CheckItem("disk", "数据盘空间", "不足", Level.BLOCK,
                    "可用空间 " + GuestFiles.formatDiskSize(freeDiskBytes) + " 低于预计需求 " + (estDisk / (1024 * 1024)) + " MiB"));
            blockers.add("数据盘可用空间不足，建议先在设置中离线扩容数据盘");
        }

        // 5. Service dependencies
        boolean missingDep = false;
        if (!dbs.isEmpty() && (dr == null || !dr.multiService)) {
            boolean dbIsPrimary = primaryImg.toLowerCase(Locale.ROOT).contains("postgres")
                    || primaryImg.toLowerCase(Locale.ROOT).contains("mysql")
                    || primaryImg.toLowerCase(Locale.ROOT).contains("mariadb")
                    || primaryImg.toLowerCase(Locale.ROOT).contains("mongo");
            if (!dbIsPrimary) missingDep = true;
        }
        if (missingDep || !missing.isEmpty()) {
            StringBuilder depMsg = new StringBuilder();
            if (!dbs.isEmpty()) depMsg.append("检测到数据库依赖：").append(join(dbs)).append("；");
            if (!caches.isEmpty()) depMsg.append("检测到缓存依赖：").append(join(caches)).append("；");
            if (!missing.isEmpty()) depMsg.append("存在缺失配置/环境变量提示 ").append(missing.size()).append(" 项");
            items.add(new CheckItem("deps", "依赖服务", "缺失", Level.WARN, depMsg.toString()));
            warnings.add(depMsg.toString());
        } else {
            String detail = (!dbs.isEmpty() || !caches.isEmpty())
                    ? "Compose 已内含依赖（" + join(dbs) + (caches.isEmpty() ? "" : " " + join(caches)) + "）"
                    : "无外部数据库或缓存强依赖";
            items.add(new CheckItem("deps", "依赖服务", "完整", Level.OK, detail));
        }

        // 6. Network access
        if (onlineEnabled) {
            items.add(new CheckItem("network", "网络访问", "可用", Level.OK,
                    "已开启客体联网，可拉取镜像并访问 Registry"));
        } else {
            items.add(new CheckItem("network", "网络访问", "受限", Level.WARN,
                    "当前处于离线模式，仅可使用本地已有镜像；拉取新镜像需先开启联网"));
            warnings.add("当前离线模式，若镜像尚未拉取则无法在线部署");
        }

        // 7. Persistence config
        boolean hasVol = false;
        if (dr != null) {
            for (GitHubCatalog.ImageCandidate c : dr.candidates) {
                if (!c.volumes.isEmpty()) { hasVol = true; break; }
            }
        }
        if (hasVol) {
            items.add(new CheckItem("persist", "持久化配置", "已配置", Level.OK,
                    "已检测到卷挂载，部署向导将自动映射到 /persist/apps/<应用名>"));
        } else {
            items.add(new CheckItem("persist", "持久化配置", "未配置", Level.WARN,
                    "上游未显式声明数据卷，建议在向导中绑定 /persist/apps/<应用名> 防重启丢数据"));
        }

        // 8. Image provenance
        if (primary == null) {
            items.add(new CheckItem("provenance", "镜像来源", "未确认", Level.WARN,
                    "未在官方文档或 Compose 中找到预构建镜像证据"));
        } else if (primary.verifiedOfficial) {
            items.add(new CheckItem("provenance", "镜像来源", "官方证据", Level.OK,
                    "证据：" + primary.sourceEvidence));
        } else {
            items.add(new CheckItem("provenance", "镜像来源", "第三方", Level.WARN,
                    "来源：" + primary.sourceEvidence + "（非仓库同名官方命名空间，请核验可信度）"));
        }

        // 9. Deployment mode
        if (primary == null && dr != null && dr.hasDockerfile) {
            items.add(new CheckItem("deploy_mode", "部署方式", "需构建", Level.BLOCK,
                    "仓库仅提供 Dockerfile，无官方预构建镜像；平板端不建议自动源码构建"));
            blockers.add("无预构建镜像（仅含 Dockerfile），需要外部构建 ARM64 镜像后导入");
        } else if (primary == null) {
            items.add(new CheckItem("deploy_mode", "部署方式", "需构建", Level.BLOCK,
                    "未找到可直接运行的预构建容器镜像"));
            blockers.add("未找到预构建容器镜像");
        } else if (dr != null && dr.multiService) {
            items.add(new CheckItem("deploy_mode", "部署方式", "Compose", Level.OK,
                    "多服务编排部署（包含 " + dr.candidates.size() + " 个容器镜像）"));
        } else {
            items.add(new CheckItem("deploy_mode", "部署方式", "单容器", Level.OK,
                    "单容器轻量部署（通过独立 Compose 项目隔离管理）"));
        }

        boolean deployBlocked = !blockers.isEmpty();
        return new Report(name, primaryImg, items,
                new ArrayList<>(dbs), new ArrayList<>(caches),
                new ArrayList<>(envs), new ArrayList<>(missing),
                new ArrayList<>(special), blockers, warnings,
                estMem, estDisk, !dbs.isEmpty(), deployBlocked);
    }

    static Report analyzeWithDeps(GitHubCatalog.DiscoveryResult dr,
                                  Map<String, OciRegistryClient.InspectResult> depArchMap,
                                  int instanceMemMb, long freeDiskBytes, boolean onlineEnabled) {
        String primaryImg = (dr != null && !dr.candidates.isEmpty()) ? dr.candidates.get(0).imageRef : "";
        OciRegistryClient.InspectResult primaryOci = depArchMap != null ? depArchMap.get(primaryImg) : null;
        Report baseReport = analyze(dr, primaryOci, instanceMemMb, freeDiskBytes, onlineEnabled);
        if (depArchMap == null || depArchMap.size() <= 1 || dr == null) return baseReport;
        List<String> incompatDeps = new ArrayList<>();
        for (GitHubCatalog.ImageCandidate c : dr.candidates) {
            if (c.imageRef.equals(primaryImg)) continue;
            OciRegistryClient.InspectResult depRes = depArchMap.get(c.imageRef);
            if (depRes != null && (depRes.status == OciRegistryClient.ArchStatus.AMD64_ONLY || depRes.status == OciRegistryClient.ArchStatus.NOT_FOUND)) {
                incompatDeps.add(c.imageRef + "(" + depRes.badgeText() + ")");
            }
        }
        if (incompatDeps.isEmpty()) return baseReport;
        List<CheckItem> items = new ArrayList<>(baseReport.items);
        for (int i = 0; i < items.size(); i++) {
            if ("arm64".equals(items.get(i).key)) {
                items.set(i, new CheckItem("arm64", "ARM64 支持", ArchEvidence.PARTIAL_DEP_INCOMPATIBLE.label, Level.BLOCK, "依赖服务镜像不兼容 ARM64：" + join(incompatDeps)));
                break;
            }
        }
        List<String> blockers = new ArrayList<>(baseReport.blockers);
        blockers.add("Compose 依赖镜像不兼容 ARM64：" + join(incompatDeps));
        return new Report(baseReport.projectName, baseReport.primaryImage, items, baseReport.detectedDatabases,
                baseReport.detectedCaches, baseReport.detectedEnvVars, baseReport.missingConfigs, baseReport.specialRequirements,
                blockers, baseReport.warnings, baseReport.estimatedMemMb, baseReport.estimatedDiskBytes, baseReport.hasDatabase, true);
    }

    static Report analyzeDirectImage(String imageRef,
                                     OciRegistryClient.InspectResult oci,
                                     int instanceMemMb,
                                     long freeDiskBytes,
                                     boolean onlineEnabled) {
        GitHubCatalog.ImageCandidate cand = new GitHubCatalog.ImageCandidate(
                imageRef, "直接输入镜像地址", "app", true, false,
                Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList());
        GitHubCatalog.DiscoveryResult fake = new GitHubCatalog.DiscoveryResult(
                GitHubCatalog.DiscoveryError.NONE, "", "", imageRef, "", 0,
                false, false, "", "", Collections.singletonList(cand),
                Collections.emptyList(), Collections.emptyList());
        return analyze(fake, oci, instanceMemMb, freeDiskBytes, onlineEnabled);
    }

    private static void classifyDependency(String ref, Set<String> dbs, Set<String> caches) {
        if (ref == null || ref.isEmpty()) return;
        String r = ref.toLowerCase(Locale.ROOT);
        if (r.contains("postgres") || r.contains("timescale")) dbs.add("PostgreSQL");
        if (r.contains("mysql") || r.contains("mariadb")) dbs.add("MySQL/MariaDB");
        if (r.contains("mongo")) dbs.add("MongoDB");
        if (r.contains("redis") || r.contains("valkey")) caches.add("Redis/Valkey");
    }

    private static int estimateMemoryMb(GitHubCatalog.DiscoveryResult dr, Set<String> dbs, Set<String> caches) {
        int base = 128;
        if (dr != null && !dr.candidates.isEmpty()) {
            String primary = dr.candidates.get(0).imageRef.toLowerCase(Locale.ROOT);
            if (primary.contains("nginx") || primary.contains("caddy") || primary.contains("busybox")
                    || primary.contains("filebrowser") || primary.contains("it-tools") || primary.contains("miniflux")) {
                base = 96;
            } else if (primary.contains("memos") || primary.contains("homepage") || primary.contains("syncthing")) {
                base = 160;
            } else if (primary.contains("uptime-kuma") || primary.contains("gitea") || primary.contains("node-red")) {
                base = 256;
            } else if (primary.contains("postgres") || primary.contains("mariadb") || primary.contains("mysql")) {
                base = 256;
            }
            if (dr.multiService) {
                base += Math.max(0, dr.candidates.size() - 1) * 128;
            }
        }
        if (!dbs.isEmpty() && (dr == null || !dr.multiService)) base += 128;
        if (!caches.isEmpty() && (dr == null || !dr.multiService)) base += 64;
        return base;
    }

    private static String join(Collection<String> c) {
        StringBuilder sb = new StringBuilder();
        for (String s : c) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
        }
        return sb.toString();
    }
}
