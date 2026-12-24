package local.u39.containers;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v6.0.2 Recoverable Transactional App Deployment & Rollback State Machine (pure Java).
 */
final class DeployTransaction {
    private static final AtomicLong TX_SEQ = new AtomicLong(1L);

    enum Phase {
        DRAFT("草稿"),
        VALIDATING("校验配置"),
        PREPARING("预检资源与端口"),
        PULLING("拉取镜像"),
        CREATING("创建容器"),
        STARTING("启动服务"),
        HEALTH_CHECKING("健康检查"),
        INSTALLED("已安装"),
        FAILED("部署失败"),
        ROLLING_BACK("回滚中"),
        ROLLED_BACK("已回滚");

        final String label;
        Phase(String label) { this.label = label; }
    }

    static final class StepResult {
        final boolean ok;
        final String detail;
        StepResult(boolean ok, String detail) {
            this.ok = ok;
            this.detail = detail == null ? "" : detail;
        }
        static StepResult pass(String detail) { return new StepResult(true, detail); }
        static StepResult fail(String detail) { return new StepResult(false, detail); }
    }

    interface DeployOps {
        StepResult validate(DeployRequest req);
        StepResult precheckAndReservePort(DeployRequest req, DeployTransaction tx);
        StepResult stageCompose(DeployRequest req, DeployTransaction tx);
        StepResult pullImages(DeployRequest req, DeployTransaction tx);
        StepResult createAndStart(DeployRequest req, DeployTransaction tx);
        StepResult checkHealth(DeployRequest req, DeployTransaction tx);
        StepResult commitInstalled(DeployRequest req, DeployTransaction tx);
        void cleanupFailedDeploy(DeployRequest req, DeployTransaction tx);
        void releaseAllocatedPort(DeployRequest req, DeployTransaction tx);
        StepResult restorePreviousVersion(DeployRequest req, DeployTransaction tx);
    }

    static final class DeployRequest {
        final String appId;
        final String displayName;
        final String sourceRepo;
        final String imageRef;
        final String imageDigest;
        final String deployType;
        final String projectName;
        final int hostPort;
        final int guestPort;
        final int containerPort;
        final String dataDir;
        final boolean hasDatabase;
        final String composeYaml;
        final boolean isUpdate;
        final InstalledAppStore.AppRecord previousRecord;
        final String previousComposeYaml;

        DeployRequest(String appId, String displayName, String sourceRepo, String imageRef,
                      String imageDigest, String deployType, String projectName,
                      int hostPort, int guestPort, int containerPort, String dataDir,
                      boolean hasDatabase, String composeYaml, boolean isUpdate,
                      InstalledAppStore.AppRecord previousRecord, String previousComposeYaml) {
            this.appId = appId;
            this.displayName = displayName;
            this.sourceRepo = sourceRepo;
            this.imageRef = imageRef;
            this.imageDigest = imageDigest;
            this.deployType = deployType;
            this.projectName = projectName;
            this.hostPort = hostPort;
            this.guestPort = guestPort;
            this.containerPort = containerPort;
            this.dataDir = dataDir;
            this.hasDatabase = hasDatabase;
            this.composeYaml = composeYaml;
            this.isUpdate = isUpdate;
            this.previousRecord = previousRecord;
            this.previousComposeYaml = previousComposeYaml == null ? "" : previousComposeYaml;
        }
    }

    final String txId;
    final String appId;
    final String projectName;
    final boolean isUpdate;
    final boolean hasDatabaseMigrationRisk;
    final long startedAt;

    volatile Phase phase = Phase.DRAFT;
    volatile boolean allocatedNewPort = false;
    volatile boolean stagedCompose = false;
    volatile boolean containersTouched = false;
    volatile boolean committedInstalled = false;
    volatile boolean draftDeleted = false;
    volatile boolean cancelled = false;
    volatile String error = "";
    volatile String rollbackSummary = "";
    final List<String> phaseHistory = new ArrayList<>();

    DeployTransaction(DeployRequest req) {
        this.txId = "tx-" + TX_SEQ.getAndIncrement();
        this.appId = req.appId;
        this.projectName = req.projectName;
        this.isUpdate = req.isUpdate;
        this.hasDatabaseMigrationRisk = req.isUpdate && req.hasDatabase;
        this.startedAt = System.currentTimeMillis();
        recordPhase(Phase.DRAFT);
    }

    void cancel(String reason) {
        this.cancelled = true;
        if (this.error == null || this.error.isEmpty()) {
            this.error = (reason == null || reason.isEmpty()) ? "用户取消部署" : reason;
        }
    }

    private void recordPhase(Phase p) {
        this.phase = p;
        this.phaseHistory.add(p.name());
    }

    static boolean isYamlStructurallyValid(String yaml) {
        if (yaml == null || yaml.trim().isEmpty()) return false;
        String lower = yaml.toLowerCase(Locale.ROOT);
        if (!lower.contains("services:")) return false;
        if (!lower.contains("image:") && !lower.contains("build:")) return false;
        for (String line : yaml.split("\n")) {
            if (line.startsWith("\t")) return false;
        }
        return true;
    }

    DeployTransaction run(DeployRequest req, DeployOps ops) {
        if (checkCancelled(req, ops)) return this;
        recordPhase(Phase.VALIDATING);
        if (!isYamlStructurallyValid(req.composeYaml)) {
            return failAndRollback(req, ops, "Compose YAML 校验失败：缺少 services/image 或存在非法 Tab 缩进");
        }
        StepResult v = ops.validate(req);
        if (!v.ok) return failAndRollback(req, ops, v.detail);
        if (checkCancelled(req, ops)) return this;

        recordPhase(Phase.PREPARING);
        StepResult prep = ops.precheckAndReservePort(req, this);
        if (!prep.ok) return failAndRollback(req, ops, prep.detail);
        StepResult stg = ops.stageCompose(req, this);
        if (!stg.ok) return failAndRollback(req, ops, stg.detail);
        this.stagedCompose = true;
        if (checkCancelled(req, ops)) return this;

        recordPhase(Phase.PULLING);
        StepResult pull = ops.pullImages(req, this);
        if (!pull.ok) return failAndRollback(req, ops, pull.detail);
        if (checkCancelled(req, ops)) return this;

        recordPhase(Phase.CREATING);
        this.containersTouched = true;
        recordPhase(Phase.STARTING);
        StepResult up = ops.createAndStart(req, this);
        if (!up.ok) return failAndRollback(req, ops, up.detail);
        if (checkCancelled(req, ops)) return this;

        recordPhase(Phase.HEALTH_CHECKING);
        StepResult hc = ops.checkHealth(req, this);
        if (!hc.ok) return failAndRollback(req, ops, hc.detail);
        if (checkCancelled(req, ops)) return this;

        StepResult cm = ops.commitInstalled(req, this);
        if (!cm.ok) return failAndRollback(req, ops, cm.detail);
        this.committedInstalled = true;
        this.draftDeleted = true;
        recordPhase(Phase.INSTALLED);
        return this;
    }

    private boolean checkCancelled(DeployRequest req, DeployOps ops) {
        if (!cancelled) return false;
        failAndRollback(req, ops, error.isEmpty() ? "用户取消部署" : error);
        return true;
    }

    private DeployTransaction failAndRollback(DeployRequest req, DeployOps ops, String reason) {
        this.error = (reason == null || reason.isEmpty()) ? "部署阶段发生错误" : reason;
        recordPhase(Phase.FAILED);
        recordPhase(Phase.ROLLING_BACK);

        List<String> actions = new ArrayList<>();
        if (this.allocatedNewPort) {
            ops.releaseAllocatedPort(req, this);
            this.allocatedNewPort = false;
            actions.add("已释放本次新分配的未使用端口");
        }
        if (this.isUpdate && req.previousRecord != null && !req.previousComposeYaml.isEmpty()) {
            StepResult restored = ops.restorePreviousVersion(req, this);
            if (restored.ok) {
                actions.add("已恢复更新前的有效配置（未删除已有数据卷/数据库）");
            } else {
                actions.add("尝试恢复旧版本失败：" + restored.detail + "（已有数据卷已完整保留）");
            }
        } else if (this.containersTouched || this.stagedCompose) {
            ops.cleanupFailedDeploy(req, this);
            actions.add("已清理本次新建的临时容器与暂存文件（保留可编辑草稿）");
        } else {
            actions.add("未产生外部变更，已保留可编辑草稿");
        }
        this.committedInstalled = false;
        this.draftDeleted = false;
        this.rollbackSummary = String.join("；", actions);
        recordPhase(Phase.ROLLED_BACK);
        return this;
    }
}
