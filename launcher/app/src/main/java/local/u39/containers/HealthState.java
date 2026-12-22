package local.u39.containers;

/**
 * 6-dimension health state machine (P0 #4).
 * Keeps Linux, Disk, Docker, Control/PTY, Compose Project, and HTTP Endpoint states
 * independent with session isolation, evidence source, and last-checked timestamp.
 */
final class HealthState {
    enum Level {
        UNKNOWN,
        STOPPED,
        STARTING,
        OK,
        DEGRADED,
        ERROR
    }

    enum Dim {
        LINUX,
        DISK,
        DOCKER,
        CONTROL_PTY,
        PROJECT,
        ENDPOINT
    }

    static final class DimStatus {
        final Level level;
        final String label;
        final String detail;
        final String evidence;
        final long checkedAtMs;

        DimStatus(Level level, String label, String detail, String evidence, long checkedAtMs) {
            this.level = level;
            this.label = label;
            this.detail = detail;
            this.evidence = evidence;
            this.checkedAtMs = checkedAtMs;
        }
    }

    private long currentSessionId = 0;
    private String activeInstanceId = InstanceStore.DEFAULT_ID;
    private String activeInstanceName = "默认实例";
    private DimStatus linux = new DimStatus(Level.STOPPED, "已停机", "Linux 虚拟机未启动", "init", 0);
    private DimStatus disk = new DimStatus(Level.STOPPED, "未挂载", "持久盘未挂载", "init", 0);
    private DimStatus docker = new DimStatus(Level.STOPPED, "未启动", "等待 Linux 启动", "init", 0);
    private DimStatus controlPty = new DimStatus(Level.STOPPED, "未连接", "终端未连接", "init", 0);
    private DimStatus project = new DimStatus(Level.UNKNOWN, "未部署", "尚未检查项目状态", "init", 0);
    private DimStatus endpoint = new DimStatus(Level.UNKNOWN, "未配置", "未执行 HTTP 探测", "init", 0);
    private boolean sawCleanUnmount = false;

    synchronized long beginSession(int cpus, int memMb, long nowMs) {
        return beginSession(activeInstanceId, activeInstanceName, cpus, memMb, nowMs);
    }

    synchronized long beginSession(String instanceId, String instanceName, int cpus, int memMb, long nowMs) {
        currentSessionId++;
        if (instanceId != null && !instanceId.isEmpty()) activeInstanceId = instanceId;
        if (instanceName != null && !instanceName.isEmpty()) activeInstanceName = instanceName;
        sawCleanUnmount = false;
        linux = new DimStatus(Level.STARTING, "启动中", activeInstanceName + " · " + cpus + " 核 / " + memMb + " MiB", "GuestService.launch", nowMs);
        disk = new DimStatus(Level.STARTING, "挂载中", "准备实例 " + activeInstanceId + " /persist 数据盘", "GuestService.launch", nowMs);
        docker = new DimStatus(Level.STARTING, "等待中", "等待 dockerd 就绪", "GuestService.launch", nowMs);
        controlPty = new DimStatus(Level.STOPPED, "未连接", "等待 u39pty 握手", "GuestService.launch", nowMs);
        project = new DimStatus(Level.UNKNOWN, "未部署", "等待按需或开机部署", "GuestService.launch", nowMs);
        endpoint = new DimStatus(Level.UNKNOWN, "待探测", "尚未收到 HTTP 响应", "GuestService.launch", nowMs);
        return currentSessionId;
    }

    /** Invalidate any in-flight async callbacks from a previous instance upon instance switch. */
    synchronized long onInstanceSwitched(String newInstanceId, String newInstanceName, long nowMs) {
        currentSessionId++;
        activeInstanceId = (newInstanceId == null || newInstanceId.isEmpty()) ? InstanceStore.DEFAULT_ID : newInstanceId;
        activeInstanceName = (newInstanceName == null || newInstanceName.isEmpty()) ? "默认实例" : newInstanceName;
        sawCleanUnmount = false;
        linux = new DimStatus(Level.STOPPED, "已停机", "当前实例：" + activeInstanceName + "（未启动）", "instance-switch", nowMs);
        disk = new DimStatus(Level.STOPPED, "未挂载", "实例 " + activeInstanceId + " 数据盘未挂载", "instance-switch", nowMs);
        docker = new DimStatus(Level.STOPPED, "未启动", "等待 Linux 启动", "instance-switch", nowMs);
        controlPty = new DimStatus(Level.STOPPED, "未连接", "终端未连接", "instance-switch", nowMs);
        project = new DimStatus(Level.UNKNOWN, "未部署", "尚未检查新实例项目状态", "instance-switch", nowMs);
        endpoint = new DimStatus(Level.UNKNOWN, "未配置", "未执行 HTTP 探测", "instance-switch", nowMs);
        return currentSessionId;
    }

    synchronized String activeInstanceId() { return activeInstanceId; }
    synchronized String activeInstanceName() { return activeInstanceName; }

    synchronized long sessionId() {
        return currentSessionId;
    }

    synchronized boolean onLifecycleEvent(long sid, String event, long nowMs) {
        if (sid != currentSessionId) return false;
        if ("U39:DOCKER".equals(event)) {
            linux = new DimStatus(Level.OK, "运行中", "UML 内核与 PID 1 已启动", event, nowMs);
            disk = new DimStatus(Level.OK, "读写", "/persist 已挂载", event, nowMs);
            docker = new DimStatus(Level.STARTING, "启动中", "正在初始化 dockerd", event, nowMs);
        } else if ("U39:PTY".equals(event)) {
            linux = new DimStatus(Level.OK, "运行中", "基础客体已就绪", event, nowMs);
            controlPty = new DimStatus(Level.OK, "控制通道就绪", "u39pty 已监听，终端按需连接", event, nowMs);
        } else if ("U39:READY".equals(event)) {
            linux = new DimStatus(Level.OK, "运行中", "客体初始化完成", event, nowMs);
            if (disk.level != Level.OK) disk = new DimStatus(Level.OK, "读写", "/persist 已挂载", event, nowMs);
        } else if ("U39:ERROR-compose-up".equals(event)) {
            // Linux and Docker remain usable even if Compose fails!
            linux = new DimStatus(Level.OK, "运行中", "客体正常，Compose 启动失败", event, nowMs);
            project = new DimStatus(Level.ERROR, "部署失败", "开机 Compose 启动失败，可查看日志或进终端排错", event, nowMs);
        } else if ("U39:STOPPING".equals(event)) {
            linux = new DimStatus(Level.STARTING, "关闭中", "正在停止容器并同步磁盘", event, nowMs);
        } else if ("U39:CLEAN".equals(event)) {
            sawCleanUnmount = true;
            disk = new DimStatus(Level.STOPPED, "已安全卸载", "收到 U39:CLEAN 卸载确认", event, nowMs);
        } else if ("U39:ERROR-disk-busy".equals(event)) {
            sawCleanUnmount = false;
            disk = new DimStatus(Level.DEGRADED, "待检查", "数据盘卸载繁忙，已只读重挂", event, nowMs);
        } else if (event != null && event.contains("Kernel panic")) {
            linux = new DimStatus(Level.ERROR, "内核异常", "Kernel panic", event, nowMs);
        }
        return true;
    }

    synchronized boolean onDockerProbe(long sid, boolean ok, String detail, long nowMs) {
        if (sid != currentSessionId) return false;
        docker = ok
                ? new DimStatus(Level.OK, "可用", detail != null ? detail : "docker info 正常", "docker info", nowMs)
                : new DimStatus(Level.ERROR, "失联", detail != null ? detail : "docker info 失败", "docker info", nowMs);
        return true;
    }

    synchronized boolean onPtyConnected(long sid, boolean connected, String detail, long nowMs) {
        if (sid != currentSessionId) return false;
        controlPty = connected
                ? new DimStatus(Level.OK, "已连接", detail != null ? detail : "PTY 会话已认证", "u39pty", nowMs)
                : new DimStatus(Level.STOPPED, "未打开", detail != null ? detail : "终端未打开（非故障）", "u39pty", nowMs);
        return true;
    }

    synchronized boolean onProjectStatus(long sid, Level level, String label, String detail, String evidence, long nowMs) {
        if (sid != currentSessionId) return false;
        project = new DimStatus(level, label, detail, evidence, nowMs);
        return true;
    }

    /** Distinguish normal init-container exit(0) from abnormal long-running service exit. */
    synchronized boolean onContainerExit(long sid, String containerName, int exitCode, boolean isInitContainer, long nowMs) {
        if (sid != currentSessionId) return false;
        String cname = (containerName == null || containerName.isEmpty()) ? "container" : containerName;
        if (isInitContainer && exitCode == 0) {
            project = new DimStatus(Level.OK, "初始化完成", cname + " 正常完成退出 (exit=0)", "docker-ps", nowMs);
        } else if (exitCode != 0) {
            project = new DimStatus(Level.DEGRADED, "服务异常退出",
                    cname + " 非零退出 (exit=" + exitCode + ")，请查看容器日志或重启", "docker-ps", nowMs);
        }
        return true;
    }

    synchronized boolean onEndpointProbe(long sid, boolean configured, boolean ok, String detail, long nowMs) {
        if (sid != currentSessionId) return false;
        if (!configured) {
            endpoint = new DimStatus(Level.UNKNOWN, "未配置", "未配置 HTTP 探测", "http", nowMs);
        } else if (ok) {
            endpoint = new DimStatus(Level.OK, "健康", detail != null ? detail : "HTTP 200 OK", "http", nowMs);
        } else {
            endpoint = new DimStatus(Level.ERROR, "异常", detail != null ? detail : "HTTP 无响应", "http", nowMs);
        }
        return true;
    }

    synchronized boolean onSessionFinished(long sid, boolean failed, String reason, long nowMs) {
        if (sid != currentSessionId) return false;
        linux = new DimStatus(failed ? Level.ERROR : Level.STOPPED,
                failed ? "异常退出" : "已停机", reason, "process.waitFor", nowMs);
        if (!sawCleanUnmount) {
            disk = new DimStatus(Level.DEGRADED, "待检查", "未收到 U39:CLEAN 卸载证据，建议检查或备份恢复", "shutdown", nowMs);
        }
        docker = new DimStatus(Level.STOPPED, "已停止", "随 Linux 关机停止", "shutdown", nowMs);
        controlPty = new DimStatus(Level.STOPPED, "已断开", "随 Linux 关机断开", "shutdown", nowMs);
        project = new DimStatus(Level.STOPPED, "已停止", "随 Linux 关机停止", "shutdown", nowMs);
        endpoint = new DimStatus(Level.STOPPED, "已停止", "本机转发端口已释放", "shutdown", nowMs);
        return true;
    }

    synchronized DimStatus get(Dim d) {
        switch (d) {
            case LINUX: return linux;
            case DISK: return disk;
            case DOCKER: return docker;
            case CONTROL_PTY: return controlPty;
            case PROJECT: return project;
            case ENDPOINT: return endpoint;
            default: return linux;
        }
    }

    synchronized boolean hadCleanUnmount() {
        return sawCleanUnmount;
    }

    synchronized String summaryBadgeText() {
        return "Linux:" + linux.label + " · 磁盘:" + disk.label + " · Docker:" + docker.label
                + " · 终端:" + controlPty.label + " · 项目:" + project.label + " · HTTP:" + endpoint.label;
    }
}
