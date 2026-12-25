# U39 Linux 管理器架构说明（当前基线：v9.2.0）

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
    - `ComputeHubUi.java` + `BuildRegistryUi.java`：容器实例、Compose 编排、镜像/应用中心（含 `registry:2` 私有仓库与多节点 ARM64 源码构建工作台），统一通过 `InspectorDrawer` 承接容器详情/QR、暗底等宽实时日志、Compose `[compose.yml | .env]` 联排编辑、Dockerfile 64 KiB 安全审阅编辑、流式构建日志与 9 维 ARM64 镜像预览。
  - **v9.2.0 抽屉实时原位刷新、Tmux 持久会话、集群横向对比与文件批处理**
    - `ClusterDetailDrawer.java` / `InspectorDrawer.java`：详情抽屉接入 `ClusterStateStore` 监听与抽屉内独立定时轮询（内网 `5s` / 公网 `10s`，底部提供 `实时: 开/关` 与原位 `立即刷新`），`InspectorDrawer.open()` 直接切换新抽屉时亦先清理上一抽屉 `onCloseListener`，杜绝监听与定时器泄漏；快捷动作新增 `Tmux 持久终端`。
    - `ServerOpsToolbox.java` / `RemoteClusterUi.java` / `TerminalTabsUi.java`：新增纯 Java Tmux 会话名安全校验与 `rawTmuxAttachOrCreateScript`（无 `exec`，detach 后保留交互 Shell，缺失 `tmux` 时友好提示），并在节点 `⋮` 菜单、详情抽屉与终端运维抽屉远端节点行开放一键 `tmux`。
    - `ClusterCompareOps.java` / `ClusterCompareDrawer.java`：新增集群资源横向对比抽屉，支持 `综合 | 按 CPU | 按内存 | 按磁盘 | 按延迟` 排序、实时 `ClusterStateStore` 更新与点击直达节点详情。
    - `FileManagerOps.java` / `InfraHubUi.java`：修复远端文件搜索点击跳转回 `/persist` 的缺陷；目录详情抽屉顶部回填 `du -sh` 真实占用；新增 `多选` 批处理模式（`全选 / 打包 .tar.gz / 批量删除 / 取消`）并切换 `runFileOp` 至 `ClusterExec` 直连远端 SSH。
  - **v9.1.0 现代化集群切换抽屉、轮询范围策略与全量深度指标**
    - `ClusterTargetSwitcherDrawer.java`：替换原生简陋 `AlertDialog.setItems`，提供带作用域筛选（`全部 | 本机 | 内网 | 公网`）、关键词搜索、实时状态圆点/温度/GPU/延迟/容器/异常单元预览、卡片内一键刷新与当前目标高亮的侧滑抽屉。
    - `ClusterStateStore.java` / `NodeExtrasStore.java`：新增 `PollPolicy`（默认 **`ACTIVE_ONLY` 仅当前目标**，支持切换 `仅内网` / `全部节点`）与单节点 `autoPoll` 持久化开关（`node_extras.tsv` 第 7 列，向后兼容），确保切走后不再对 `cloud-shouer` 等其他主机发后台请求；`StatusHistory` 扩展 `TCP_ESTAB` 与 `GPU_UTIL` 100 点序列。
    - `ClusterNodeState.java` / `ClusterDetailDrawer.java`：新增 CPU 实时主频、运行/总进程数、文件句柄（FD）、根分区 Inode%、`/proc/net/tcp` 实时连接态、物理网卡协商速率（Mbps）、Swap 分区明细与 GPU 显卡监控（NVIDIA `nvidia-smi` / DRM `gpu_busy_percent`）；详情抽屉升级为 6+1 张实时曲线并懒加载 Top 5 活跃进程与 `docker stats --no-stream` 容器实时资源占用。
  - **v9.0.0 内外网自适应集群架构与 ServerBox 全指标对齐**
    - `ClusterStateStore.java`：独立纯 Java 共享集群状态层，自动识别节点网络作用域（`LOCAL`/`LAN`/`PUBLIC`），驱动自适应超时（内网 `5s` / 公网 `10s`）、公网轮询限频（`≥10s`）、作用域精准报错文案（公网超时绝不再误报“同一局域网”）以及每台主机 100 点环形 `StatusHistory` 趋势缓冲。
    - `NativeSshManager.java` / `NodeExtrasStore.java`：彻底移除轮询期裸 TCP `probeTcp`（避免触发公网 `sshd MaxStartups`/`fail2ban`），改为复用长连接与测量真实 SSH 往返延迟；正式接通 `alterHost`/`alterPort` 备用地址自动故障切换。
    - `ClusterNodeState.java`：新增逐核 CPU（`/proc/stat cpu0..cpuN`）、块设备实时 Disk I/O（`/proc/diskstats` 读/写 B/s）、分网卡速率与累计流量（`NetIfaceStat`）、内存 `Buffers`/`Cached` 细分及 `hwmon`/`thermal_zone` 主机温度采集。
    - `WorkspaceNav.java` / `MainActivity.java` / `OverviewUi.java`：「服务器集群」升格为 `CONSOLE` 分组下一级工作区（6 大工作区，`计算与容器` 收敛为 3 个纯净容器子标签）；控制台「概览」随当前受管目标动态展示远端服务器 Hero 卡片与实时折线图。
    - 模块化拆分：`RemoteClusterUi.java`（3,079 行 → ~1,900 行，改为 `NodeCardHolder` 局部无闪烁刷新与 52dp 内联 CPU 折线）+ `ClusterDetailDrawer.java`（2x2 趋势曲线、逐核频谱、网卡明细、异常单元一键处理）+ `ClusterOpsDrawer.java`（5 标签运维中心、远程容器/Compose、端口隧道、脚本批量）。
  - **v8.1.0 ServerBox 遥测精度、Systemd 异常透出与自动轮询对齐**
    - `ClusterNodeState.java`：彻底消除 Ubuntu/Debian 默认 `mawk` 对大整数（`>=10^6`）科学计数法截断问题——改为输出原始 `/proc/stat`、`CPU0/CPU1` 与 `/proc/net/dev` 行并在 Java 端以 64 位 `long` 求和；支持 `/proc/meminfo`（`used = total - avail`）、CPU 型号与 `user/sys/iowait` 细分；首次采集执行 `0.35s` 短窗口双点采样即时呈现真实 CPU% 与网速（严禁以 `load1/cores` 伪造 `0%`）；优先统计物理网卡前缀（`eth`/`wlan`/`en`/`ww`/`wl`）；同步采集 `LC_ALL=C systemctl --failed --plain --no-legend --no-pager` 的异常单元名称（`U39_RT_FAILED_UNITS`）。
    - `LanClusterManager.java` / `ServerOpsToolbox.java`：systemd 列表命令对齐 ServerBox（`--plain --type=service,socket,timer,mount,path`，上限 500），防御性剥离 `●`/`*`/`•`（兼容附着与列偏移），新增 `sortServicesFailedFirst()` 与 `systemctl reset-failed`（清除异常）。
    - `NativeSshManager.java`：`too many authentication failures` 归类为 `AUTH_REQUIRED/AUTH_FAILED`，新增 `clearHostKey(host, port)` 安全清理 `known_hosts` 条目。
    - `RemoteClusterUi.java` / `MainActivity.java`：页面感知自动刷新（默认 `5s`，支持 `5s → 3s → 10s → 关`，单飞去重且不对认证失败节点死循环重试）；卡片直显异常 systemd 单元名并一键跳入运维中心「异常」筛选视图，节点详情抽屉提供异常单元 `日志 / 重启 / 清除异常` 快捷处理；节点 `⋮` 菜单新增「清除主机指纹」；远端目标切换时容器/镜像页自动经 `ClusterExec.isTargetReady` 刷新（无需 UML 运行）。
  - **v8.0.0 ServerBox 级原生进程内 SSH2 引擎与凭据库重构**
    - `launcher/libs/`（`jsch-0.2.21.jar` + `bcprov-jdk15to18-1.78.1.jar`）：纯 Java 8 SSH2 与现代密码学（`ssh-ed25519` / `curve25519-sha256` / `chacha20-poly1305@openssh.com` / OpenSSH bcrypt 私钥），`build-local.sh` 与 CI 已切换为 `-C "$t/dex" .` 支持多 DEX 打包，不再全局注册 Android `"BC"` Provider。
    - `SshCredentialVault.java`：修复 Android 11 `AndroidKeyStore` AES-256-GCM 报错根因（`setRandomizedEncryptionRequired(true)` 禁止调用方传入 IV）——改用 Keystore 自动随机 IV + `cipher.getIV()`、保存前自检往返解密、`commit()` 同步落盘并显式回传错误原因。
    - `NativeSshManager.java`：借鉴 ServerBox 架构实现进程内持久化 SSH 会话池与并发建链去重（`awaitServerClient` 模式），支持密码/`keyboard-interactive`/可选 1:N 宿主密钥库（`<home>/ssh_keys/`）、`ProxyJump`（防环限深 3）、TOFU `known_hosts`、原生 `xterm-256color` 交互 PTY、后台实时 `-L/-R/-D`（含纯 Java SOCKS5）端口转发，以及 16 MiB 原生二进制 SFTP 上传/下载，**彻底摆脱对 UML 虚拟机的依赖**（直连握手 ~100ms）。
    - `ClusterExec.java`：统一执行分发器，远端节点直走 `NativeSshManager`，本机 UML 维持 `PtyClient.exec`；`DockerClient`、`ComputeHubUi`、`InfraHubUi`、`RemoteClusterUi`、`TerminalTabsUi` 与 `MainActivity` 已全面切换。
  - **v7.6.0 ServerBox 全功能主机运维套件（Full Server Ops Suite）**
    - `NodeExtrasStore.java`：侧挂 `node_extras.tsv` 持久化节点可选扩展字段（`wolMac`、`wolBroadcastIp`、`jumpNodeId` 跳板机、`alterHost`/`alterPort`），保持 `build_nodes.tsv` 向后兼容；内置纯 Java UDP Wake-on-LAN 魔术包发送器（102 字节 `6x0xFF + 16xMAC`，无需启动 UML 即可关机唤醒）。
    - `SshTunnelStore.java`：持久化 SSH 端口转发管理器（`ssh_tunnels.tsv`），支持命名化 Local (`-L`)、Remote (`-R`)、Dynamic SOCKS5 (`-D`) 三类规则、保留端口 `18089` 防护与一键终端启动。
    - `ServerOpsToolbox.java`：纯 Java 运维命令与解析工具箱——安全电源控制（`reboot`/`shutdown`/`suspend` 二次确认）、Systemd `journalctl` 日志与自启开关、Top 40 进程筛选与安全信号（`SIGTERM`/`SIGKILL`，拦截 PID ≤ 1）、Crontab 原子读写（≤64 KiB）、防火墙巡检与快捷端口规则（`ufw`/`firewalld`/`iptables`）、软件包更新检测与交互升级（`apt`/`dnf`/`yum`/`apk`/`pacman`）、深度硬件传感器/多分区磁盘/网卡 IP/TCP 状态解析，以及 `chmod` 与 4 MiB 分片上传/流式下载（SHA-256 校验）。
    - `ClusterContext.java` / `SshKeyVault.java` / `LanClusterManager.java`：支持可选 SSH `ProxyJump (-J)` 跳板机路由（防自环、安全正则校验）。
    - `InfraHubUi.java` + `MainActivity.java`：接入 Android SAF 文件上传/下载（`REQ_FILE_UPLOAD=106` / `REQ_FILE_DOWNLOAD=107`，下载经 `LineConsumer` 流式接收绕过 128 KiB 输出上限）与属性抽屉 `chmod` 修改；修正远端路径保护判断。
    - `RemoteClusterUi.java`：升级为 5 标签「主机运维中心」（`Systemd 服务 | 进程管理 | 定时任务 | 防火墙 | 软件包更新`）、持久化「SSH 端口转发管理器」、节点详情懒加载深度硬件与电源/WoL 面板。
  - **v7.5.0 ServerBox 风格集群生命周期、实时遥测与脚本运维台**
    - `ClusterNodeState.java`：显式连接状态机（`DISCONNECTED/CONNECTING/CONNECTED/LOADING/FINISHED/AUTH_REQUIRED/FAILED`）、错误分类器、`TryLimiter` 重试熔断、0ms 即时密码弹窗判定，以及单次 SSH 采集的 OS/内核/运行时间/负载/CPU delta%/内存/Swap/磁盘/网络 RX-TX 速率/Docker 容器/异常 systemd 服务解析器与 `#tag` 分组提取。
    - `SnippetStore.java`：持久化可复用运维脚本库（`cluster_snippets.tsv`，内置 6 条常用脚本），支持 `${host}`/`${port}`/`${user}`/`${name}`/`${id}` 宏展开与勾选式多节点并发批量执行。
    - `RemoteClusterUi.java`：卡片内嵌 CPU/内存/磁盘进度条与详情抽屉、标签筛选、10s 安全自动刷新（仅轮询已连接或已存凭据节点，绝不弹窗打扰）。
  - **v7.4.0 Xshell 风格 SSH 会话认证与硬件加密凭据库**
    - `SshCredentialVault.java`：内存会话密码缓存（`char[]` 退出清零）+ 可选 Android Keystore AES-256-GCM 硬件加密持久化（仅在用户勾选「记住密码」时写入私有 `u39_ssh_creds`，绝不落盘明文密码）。
    - 统一认证门控（`RemoteClusterUi.ensureNodeAuthenticated`）：连接会话表单内置 `密码（默认） | 公钥（可选）` 认证配置与密码显隐/记住开关；任意远端操作（终端、遥测、容器、服务、进程、文件、隧道、切目标）先检测 ControlMaster 活跃会话，缺失时自动通过一次性自毁 `SSH_ASKPASS` 静默建链或弹出原生「SSH 密码验证」弹窗，成功后无缝复用。
  - **v7.3.1 密码优先 SSH 认证与显式授权密钥库（SshKeyVault）**
    - `SshKeyVault.java`：纯 Java SSH 认证模式与密钥库模块。新增节点默认 `PASSWORD` 模式（不存储明文密码，交互式 `u39_ssh_tty` 开启 `ControlMaster=auto / ControlPersist=600` 在内存复用于后台容器/服务/文件调度）；SSH 密钥为可选项，打开密钥库严格只读、绝不自动生成公私钥；新建/导入密钥对必须经用户显式同意才持久保存至 `/persist/.ssh/`；同一套公私钥支持 1:N 复用授权给多台设备，删除时同步清除公私钥并自动将绑定节点解绑回密码模式。
  - **v7.3.0 全功能集群控制台（Cluster Console）**
    - `ClusterContext.java`：纯 Java 全局目标节点上下文与 SSH `ControlMaster` 复用层（`/tmp/u39-ssh-ctl`，`ControlPersist=120s`），统一抽象本机 `local-uml` 与全部已纳管局域网 Linux 节点，透明包装 `wrapExec` / `wrapInteractive` 与远端端口解析。
    - 全局目标切换器：`MainActivity` 顶部工具栏、侧栏及竖屏紧凑栏均挂载当前目标节点切换药丸（`● 本机 UML ▾` / `● 远端: <name> ▾`）；切换后容器、Compose、镜像、存储与文件、终端自动作用于目标节点。
    - 宿主机级运维（`LanClusterManager.java` + `RemoteClusterUi.java`）：新增一键交互式免密公钥授权（`ssh-copy-id` 等价流程，平板端输一次密码）、Systemd 服务列表与启停/重启/状态、Top 进程采样、远端 64 KiB 安全文件读写与目录浏览、`.env` 感知的远端 Compose 编排以及并发批量巡检抽屉。
    - 镜像构建与私有仓库降级为按需工具：`ComputeHubUi` 仅保留 4 个主子标签（`GitHub 开源项目`、`已安装应用`、`本地/节点镜像`、`官方目录 / Hub`），将 `私有镜像仓库` 与 `ARM64 源码构建` 收敛至「更多工具 ▾」菜单及 GitHub 无 ARM64 镜像时的按需触发入口；远程节点卡片的跨机编译亦收敛至 `⋮` 更多菜单。
  - **v7.2.0 局域网远程 Linux 集群与分布式终端框架**
    - `LanClusterManager.java`：Android 宿主侧 RFC1918 `/24` SSH 主机扫描与延迟探测（无需启动 UML）、持久化 `/persist/.ssh/id_ed25519` 密钥与 `u39_ssh`/`u39_ssh_tty` 客户端自动引导（兼容客体 `ssh=MISSING`）、远端 Linux 遥测采集、Docker 容器启停日志、Compose 远端部署、保活 SSH 会话及端口隧道命令构建。
    - `RemoteClusterUi.java`：挂载于「计算与容器 → 远程集群」（`NAV_REMOTE = 10`），集成局域网扫描抽屉、一键免密授权指引、节点遥测卡片、远程容器/Compose 管理抽屉及一键跳转「源码构建」跨机编译。
    - `TerminalTabsUi.java` + `XshellStore.java`：终端运维抽屉顶部实时同步「局域网 Linux 节点」一键直连 SSH，补齐 `openSshSession` 保活与「远程」快捷命令组。
  - **v7.1.0 私有镜像仓库与多节点 ARM64 构建框架**
    - `LocalRegistryClient.java`：管理 `registry:2`（`/persist/registry`，本机回环 `127.0.0.1:5000` + 可选局域网 `:39505`），支持 Registry v2 目录/标签探测、按 Digest 删除、GC 与局域网 `daemon.json` 接入指引。
    - `Arm64BuildWorkflow.java`：统一构建节点抽象，默认内置 `local-uml`（BuildKit → `DOCKER_BUILDKIT=0` 自动回退、Podman `--tls-verify=false`、并发限制防 OOM），并支持 `build_nodes.tsv` 持久化局域网 SSH Linux 节点（`docker buildx --platform linux/arm64 --push` 回推至平板私有仓库）；与 `GitHubUi` 联动，遇到无预构建镜像或仅 amd64 仓库时提供显式确认的一键带入源码构建入口。
    - `InfraHubUi.java` + `NetworkCenterUi.java`：Finder 路径面包屑 `/persist` 文件管理器、64 KiB 安全内联编辑抽屉、Docker 命名卷 4 态列表与卷详情归档抽屉，以及三级网络拓扑中心。
    - `SettingsHubUi.java` + `SettingsActionsHelper.java` + `BackupUiController.java` + `InstanceHubUi.java`：macOS 5 分类双栏系统设置（`FrameLayout` 显隐切换保活状态）与多环境/模板中心。
    - `MainActivity.java`：精简为 ~1,200 行壳体与生命周期编排器。
