# U39 Linux 管理器架构说明（当前基线：v7.0.0）

## 1. 宿主与隔离分层

| 层级 | 运行环境 | 身份 / 路径 | 职责与隔离边界 |
|---|---|---|---|
| Android 宿主 | Android 11 LineageOS 18.1 GSI（Linux 4.4.146，SELinux Enforcing） | 应用 UID `10201`（`local.u39.containers`） | macOS 云计算运维 UI、前台服务生命周期、端口转发、SAF 导入导出、PHH Root 会话管理 |
| Debian Chroot | `/data/local/linux/deb13`（通过 `/data/local/u39ctl` 管理） | 经 `RootManager` 显式授权后进入 | 独立 Debian 13 ARM64 用户空间；禁止裸 `chroot`，禁止失败时静默停留在 Android Root |
| UML Linux 虚拟机 | 独立 ARM64 UML 内核 + 4 GiB ext4 `data.img`（单活实例默认） | 普通 Android 应用 UID 运行，无需宿主 Root | Alpine Linux 客体系统、Docker / Podman / Compose 运行时、持久数据 `/persist` |
| 原生 PTY | `libu39pty.so`（ARM64 原生组件） | 与会话进程一对一绑定 | 为 Android Shell / Root / Debian / UML / 容器 / SSH 提供真实 PTY 交互与完整信号透传 |

## 2. 核心模块边界（v7.0.0 正式架构）

- **底层引擎与仓库层（稳定内核，UI 重构零逻辑触碰）**
  - `GuestService.java` / `PtyClient.java` / `UnattendedWatchdog.java` / `WebhookNotifier.java`：ARM64 UML 生命周期、PTY 隧道、60s 心跳巡检、温控/内存压力告警与 Webhook 推送。
  - `DockerClient.java` / `ContainerRuntime.java` / `VolumeRepository.java` / `FileGuard.java` / `FileManagerOps.java` / `GuestFiles.java` / `PortForwardStore.java`：Docker/Podman 运行时抽象、4 态命名卷核验（`RUNNING_REFERENCE` / `STOPPED_REFERENCE` / `UNUSED` / `UNKNOWN`）、64 KiB 安全读写与三级端口转发持久化。
  - `InstanceStore.java` / `InstanceContext.java` / `DistroStore.java` / `TemplateCatalog.java` / `DevWorkspaceCatalog.java`：多实例数据盘/端口隔离、17 套 ARM64 自托管模板、9 款 AI Agent 沙箱预设与环境变量引导字典。
  - `RecoveryManager.java` / `BackupManager.java` / `BackupEncryption.java` / `DiskExpander.java`：有界自动恢复、流式分块 AES-256-GCM 加密备份（`.u39enc v2`）、`global_backup.undo` 原子回滚与离线 ext4 扩容。
- **权限与多会话终端层**
  - `RootManager.java` / `RootManagerUi.java`：多后端检测（当前 PHH `/system/bin/phh-su` + `me.phh.superuser`）、单调 TTL、活跃会话登记与关闭、绝不篡改 `su.sqlite`。
  - `LocalShellSession.java`：分阶段握手状态机（`IDLE → REQUESTING_ROOT → VERIFYING_ANDROID_ROOT → CHECKING_DEBIAN → ENTERING_DEBIAN → VERIFYING_DEBIAN → CONNECTED/FAILED/DISCONNECTED`）。
  - `TerminalSessionManager.java` / `TerminalTabsUi.java` / `TerminalView.java` / `TerminalPasteController.java` / `TerminalWriteQueue.java`：8 类统一身份模型、顶部 5 色环境圆点（绿=UML / 蓝=Docker / 紫=Debian 13 / 琥珀=Android Root / 灰=SSH）、横屏 `260dp` 右侧可折叠运维抽屉（竖屏复用 `InspectorDrawer` BottomSheet）与目标锁定有序粘贴。
- **v7.0.0 macOS 云计算运维 UI 层**
  - **设计系统与壳体**：`ThemePalette.java`（深空石墨暗色 + macOS 冷灰浅色 Tokens）、`VectorIcon.java`（20 枚纯 Canvas 线框图标）、`UiKit.java`（`segmentedControl` / `kpiCard` / `listTile` / `formSection` / `PageState`）、`WorkspaceNav.java`（5 大工作区路由与旧 `0..9` 索引无损兼容映射）、`InspectorDrawer.java`（横屏 `420dp` 右侧抽屉 / 竖屏 `82%` BottomSheet，支持吸底 `setFooter` 与单调 `sessionToken` + `targetId` 异步防串台）。
  - **业务工作台控制器**：
    - `OverviewUi.java` + `MonitorUi.java`：控制台 `[概览 | 深度遥测]` 统一分段、4 KPI 卡片、状态指纹 diff 活跃云服务网格、5s 高频遥测门控与历史趋势图。
    - `ComputeHubUi.java`：容器实例、Compose 编排与镜像/应用中心，统一通过 `InspectorDrawer` 承接容器详情/QR、暗底等宽实时日志、Compose `[compose.yml | .env]` 联排编辑与 9 维 ARM64 镜像预览。
    - `InfraHubUi.java` + `NetworkCenterUi.java`：Finder 路径面包屑 `/persist` 文件管理器、64 KiB 安全内联编辑抽屉、Docker 命名卷 4 态列表与卷详情归档抽屉，以及三级网络拓扑中心。
    - `SettingsHubUi.java` + `SettingsActionsHelper.java` + `BackupUiController.java` + `InstanceHubUi.java`：macOS 5 分类双栏系统设置（`FrameLayout` 显隐切换保活状态）与多环境/模板中心。
    - `MainActivity.java`：精简为 ~1,200 行壳体与生命周期编排器。
