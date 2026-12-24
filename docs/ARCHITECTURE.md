# U39 Linux 管理器架构说明（当前基线：v5.7）

## 1. 宿主与隔离分层

| 层级 | 运行环境 | 身份 / 路径 | 职责与隔离边界 |
|---|---|---|---|
| Android 宿主 | Android 11 LineageOS 18.1 GSI（Linux 4.4.146，SELinux Enforcing） | 应用 UID `10201`（`local.u39.containers`） | 原生 UI、前台服务生命周期、端口转发、SAF 导入导出、PHH Root 会话管理 |
| Debian Chroot | `/data/local/linux/deb13`（通过 `/data/local/u39ctl` 管理） | 经 `RootManager` 显式授权后进入 | 独立 Debian 13 ARM64 用户空间；禁止裸 `chroot`，禁止失败时静默停留在 Android Root |
| UML Linux 虚拟机 | 独立 ARM64 UML 内核 + 4 GiB ext4 `data.img`（单活实例默认） | 普通 Android 应用 UID 运行，无需宿主 Root | Alpine Linux 客体系统、Docker / Podman / Compose 运行时、持久数据 `/persist` |
| 原生 PTY | `libu39pty.so`（ARM64 原生组件） | 与会话进程一对一绑定 | 为 Android Shell / Root / Debian / UML / 容器 / SSH 提供真实 PTY 交互 |

## 2. 核心模块边界（v5.7 演进中）

- **数据与仓库层**
  - `VolumeRepository.java`（v5.7 新增）：批量 `docker volume inspect` + `docker inspect` 结构化解析，实现 4 状态卷引用判定（`RUNNING_REFERENCE` / `STOPPED_REFERENCE` / `UNUSED` / `UNKNOWN`）、删除前实时复核、清理预览与空间测量。
  - `DockerClient.java` / `VolumeMountHelper.java` / `FileManagerOps.java` / `GuestFiles.java`：容器、镜像、Compose、文件与挂载校验。
  - `InstanceStore.java` / `InstanceContext.java` / `DistroStore.java`：多实例独立磁盘与端口隔离。
- **权限与会话层**
  - `RootManager.java` / `RootManagerUi.java`：多后端检测（当前 PHH `/system/bin/phh-su` + `me.phh.superuser`）、单调 TTL、活跃会话登记与关闭、绝不篡改 `su.sqlite`。
  - `LocalShellSession.java`（v5.7 强化）：分阶段握手状态机（`IDLE → REQUESTING_ROOT → VERIFYING_ANDROID_ROOT → CHECKING_DEBIAN → ENTERING_DEBIAN → VERIFYING_DEBIAN → CONNECTED/FAILED/DISCONNECTED`），在目标空间内通过 `/etc/os-release` + `/system/build.prop` 负向检查确认已真实切入 Debian。
  - `TerminalSessionManager.java` / `TerminalTabsUi.java` / `TerminalView.java`：统一 8 类终端身份模型与多标签 PTY 终端。
- **监控与恢复层**
  - `OverviewUi.java` / `MonitorUi.java` / `ResourceMonitor.java` / `StabilityTracker.java`：四类实时图表、cgroup v2 `cpu.stat` 容器累计耗时、温控与功耗分桶。
  - `RecoveryManager.java` / `BackupManager.java` / `DiskExpander.java`：有界自动恢复、ext4 超级块只读校验与快照备份。
- **UI 公共组件层**
  - `UiKit.java` / `ThemePalette.java`：统一 `10dp` 圆角卡片、状态徽章与 `UiKit.PageState`（`LOADING / EMPTY / READY / PARTIAL / STALE / ERROR / OFFLINE`）页面状态横幅。
  - `MainActivity.java`：导航骨架与页面编排（后续版本持续将剩余业务抽离至独立 Controller/Repository）。
