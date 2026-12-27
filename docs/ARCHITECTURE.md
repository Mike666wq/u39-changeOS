# U39 Linux 管理器架构说明（当前基线：v11.8.2）

> **v11.8.2 修复**：**修复在外网经 EasyTier 组网 IP 访问 OpenWebUI「知识笔记」加载失败的双重根因**——① App 侧：因 `HomeGatewayVpnService` 排除了本应用（防 EasyTier 环路），`NotesWebUi` 的 WebView 绕过 `tun0` 无法直连 `10.144.144.13:3000`；新增纯 Java `NotesLoopbackBridge`（严格监听 `127.0.0.1:18300` 保持 `localStorage`/Cookie 同源，经 RFC 1928 SOCKS5 `:10808` 或 HTTP `CONNECT :7897` 透明转发），`NotesWebUi` 在 `AWAY` 且网关运行时自动启用并标注 `EasyTier · 隧道`，同时补齐主帧 `onReceivedError` 友好提示；② Mint 侧：`/opt/mihomo-migrate/gen-config.py` 新增绑定 `et0` 的 `DIRECT-ET` 出站与最高优先级 `IP-CIDR,10.144.144.0/24,DIRECT-ET,no-resolve`，解决全局 `interface-name: wlo1` 导致经 `:7897` 访问 `10.144.144.13` 超时的问题。

> **v11.8.1 精修**：全面体检 8 项 UI/逻辑/性能/卫生精修——① `NotesWebUi` 悬浮还原胶囊移至顶部居中（`Gravity.TOP | Gravity.CENTER_HORIZONTAL`）避开 OpenWebUI 左上角菜单与右下角小 A；设置弹窗比对生效基地址仅在变更时重载 `/notes`；新增 `WebChromeClient.onShowFileChooser` + `MainActivity.REQ_NOTES_FILE_CHOOSER = 109` 附件上传与 `CookieManager.getInstance().flush()`；WebView 改为 `webViewHost` + `ensureWebView()` 懒加载降低冷启动内存开销（零 `@JavascriptInterface`）；② `LabHubUi` 新增 `shouldSkipSilentUiRebuild(...)` 防止 10 秒静默自动刷新打断输入与收起软键盘，并为批量命令输入框绑定 `TextWatcher`；删除测试场时同步清理关联节点密码凭据、`hostRuntimes`、`kubectlCache`、`hypervisorCache` 与 `k8sSnapshots`；③ `TerminalTabsUi.closeAllSessions()` 改为独立守护线程 `"u39-tty-cleanup"` 异步关闭，避免被 `bg.shutdownNow()` 中断；`ThermalPowerBench` 新增进程级 `procLoadavgBlocked` / `sysThermalBlocked` 缓存并由 `OverviewUi` 与 `MonitorUi` 复用，消除 `SELinux Enforcing` 下的重复 `avc: denied` 刷屏；④ `.gitignore` 追加 `.gemini-task/`，同步 `README.md` 与 `V1181PolishAndAuditRegressionTest`（33 套回归测试）。

> **v11.8.0 新增**：**自适应可收缩侧边栏（`212dp` ↔ `56dp` 图标导轨）与知识笔记自动全屏沉浸栏**——新增纯 Java 壳体布局策略 `ShellChromePolicy`（`SidebarMode.EXPANDED/RAIL/HIDDEN`、`resolve(...)` 统一仲裁测试场大屏优先 / 知识笔记沉浸 / 紧凑竖屏 / 平板导轨与常规布局，及 `evaluateScrollCollapseDelta` 滚动阈值判定）；`MainActivity` 顶部侧栏新增 `«`/`»` 折叠切换（持久化 `shell_sidebar_collapsed`）、长按图标提示工作区名与 56dp 底部迷你电源圆点，进入知识笔记默认全宽沉浸并接入三段返回键；`NotesWebUi` 重构为 ~42dp 单行极简顶栏 + 左上角半透明悬浮还原胶囊（避开右下角小 A 浮窗）+ 零 JS 注入原生 `OnScrollChangeListener` 自动收起，并在设置弹窗新增 3 项沉浸偏好开关。

> **v11.7.0 新增**：测试场 Phase 3 三大能力升级——① **宿主机 Hypervisor VM 发现、电源与快照控制**（纯 Java `LabHypervisorEngine`，支持 Ubuntu KVM/`virsh` 与 Mac `VMPal` CLI 真实 JSON 解析、`DockerClient.shQuote` 防注入转义、快照新建/回滚/删除及一键带跳板机导入测试场，`LabStore` 向后兼容 8 列 → 10 列 `hypervisorNodeId`/`hypervisorType` 持久化）；② **按角色批量并发执行（迷你 Ansible）**（纯 Java `LabBatchExecEngine`，支持 `RoleFilter` 筛选、6 条 K8s/系统/网络常用预设、1..6 有界线程池保序并发与异常隔离、执行前经 `OpsApprovalGate.classifyShellCommand` 硬拦截/L2 二次确认，以及「发给小 A 分析」Markdown 报告联动）；③ **横屏高对比大屏看板（Wallboard）与小 A 只读工具 `lab_hypervisor_list`**（`MainActivity.setLabWallboardMode` 仅切换 `FLAG_KEEP_SCREEN_ON` 绝不弱化 `FLAG_SECURE`，并在 `onPause`/`onBackPressed`/`selectNav` 自动退出大屏；`LabHubUi` 扩充 4 分段子标签与异常 Pod/Warning Events 实时告警流大屏）。

> **v11.6.0 新增**：小 A 通用 **Streamable HTTP MCP 客户端**（纯 Java `McpServerStore` / `McpClient`，支持 `initialize` / `tools/list` / `tools/call`、JSON 与 SSE 响应解析、LAN/Away 双地址自动切换、OpenAI 工具名编码与总计 24 工具上限、`OpsAgentConfigStore` AndroidKeyStore AES-256-GCM 加密 MCP Bearer Token 托管、`OpsApprovalGate` L0/L1/L2 MCP 风险分级与 `OpsAgentOverlay` 内联 MCP 配置面板）及 **0 MB 膨胀在线「知识笔记 (Notes)」一级工作区**（`NotesWebUi`，`NAV_NOTES = 12`，Android 原生 `WebView` 直连 Mint OpenWebUI `:3000` 并保留系统默认安全策略，内置 `MCP 速览` 抽屉与 `LabHubUi` 一键「存为 OpenWebUI 笔记」联动，8 大工作区 / 22 枚线框图标）。

> **v11.5.0 新增**：独立一级工作区 **「测试场 (Lab)」**（`LabStore` / `K8sProbeEngine` / `LabHubUi`），使用隔离存储 `lab_environments.tsv` 与 `lab_hosts.tsv`（`lab:` 前缀 ID，彻底独立于生产集群 `build_nodes.tsv`），支持 K8s / K3s / 纯 Linux 场景管理、IP 段与 `/etc/hosts` 批量导入、跳板机直连、Kubernetes 全景看板（Nodes/Pods/Deployments/Services/Events 与 Pod `InspectorDrawer` 日志/Describe/YAML/Exec/重启），以及小 A 页面感知与 `lab_status` / `k8s_inspect` 只读排错工具联动。

> **v11.4.1 视觉更新**：启用定制 **极客终端立方** 自适应应用图标（`mipmap-anydpi-v26` + `mdpi..xxxhdpi` 全密度 `ic_launcher` / `ic_launcher_round` / `ic_launcher_foreground`，底色 `#101821`），构建脚本与 GitHub Actions CI 均已接入 `aapt2 compile` 资源编译链路。

> **v11.4.0 新增**：内置 **远程无线 ADB** 模块（`RemoteAdbStore` / `RemoteAdbManager` / `RemoteAdbUi`），经回环限定 SSH 反向隧道（`-R 127.0.0.1:15555 → 127.0.0.1:5555`）实现跨公网安全无线调试并支持一键复制远程/同网命令与 Root 启停 `:5555`；重构「新建终端」弹窗为分组可视化卡片选择器（本机 UML/容器 + Android/Root/Debian + 集群 SSH 直连节点），容器 exec 支持点击运行中容器快捷填入。

> **v11.3.0 升级**：小 A 支持**多服务商管理**（独立名称、双地址、模型列表与每服务商 AndroidKeyStore AES-256-GCM 独立加密 API Key，零损迁移旧单服务商）及**双地址自动识别切换**（`主地址 / 局域网` + `在外 / 外网备用`），并在设置与模型面板实时展示当前生效路由；EasyTier 虚拟 IP 端点（如 `10.144.144.13:3425`）直走本地 EasyTier SOCKS5 `:10808` 避开 Mint `wlo1` 绑定。

> **v11.2.1 修复与优化**：Mint 网关新增 `mihomo.service` cgroup `nat/OUTPUT` LOCAL 绕过规则，修复 Mihomo 经 `wlo1` 访问本机 Docker 端口（如 `:3425` Magpie / `:3000` OpenWebUI）超时导致的 502；小 A 在外模式统一走回家代理并强制 `Connection: close` 防连接重置；SSH 在外优先尝试 EasyTier SOCKS5；EasyTier 持久化每设备 `--machine-id`；配置弹窗增加 `/24` 网段一致性警告与保存后自动重启；LAN 在家探测端口改为 `:7897`。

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
  - **v11.2.0 回家网关三模精简与配置 UI 重构**
    - 移除在 Android 上无法接管 `netd` 策略路由的冗余 `EASYTIER_ROOT_TUN` 模式（旧配置自动无损迁移至 `EASYTIER_VPN`），精简为 **整机透明 VPN / 仅本地代理 / SSH 跳板兜底** 三种清晰模式。
    - `HomeGatewayUi.java` 重构为 2×2 圆角状态瓷砖卡片、实时节点胶囊行、3 张可选模式卡片、密钥显示/隐藏切换与默认折叠的「高级网络参数」面板。
  - **v11.1.0 Android 官方 `VpnService` 整机透明回家网关（方案 A）与 `mint` `et0 ↔ Meta` 转发打通**
    - **服务端（`mint`）**：`/opt/mint-gateway/mint-gateway` 在 `MGW_LAN` 中补齐 `et0 ↔ Meta` TCP/UDP/回包 3 条放行规则，使手机（`k70pro` 等）与远端 EasyTier 出口客户端也可整机透明走 `mint` Mihomo。
    - **内置轻量 VPN 隧道库**：`bundle/lib/libhev-socks5-tunnel.so`（ARM64 333 KB，仅打入完整版 APK，`--empty` 维持轻量），通过 `hev/sockstun/TProxyService.java` JNI 桥接。
    - **四模切换与防回环**：`HomeGatewayVpnService.java` 以 Android 官方 `VpnService` 建立 `tun0`（`198.19.0.2/30`，`mapdns` 劫持 DNS 至 `198.19.0.1:53`）并将流量经 `127.0.0.1:7897` → EasyTier P2P → `mint` Mihomo，自身通过 `addDisallowedApplication` 防回环；`HomeGatewayStore` 默认模式升级为 `EASYTIER_VPN`（`整机透明 VPN`），保留 `EASYTIER_NOTUN`、`EASYTIER_ROOT_TUN` 与 `SSH_TUNNEL`。
    - **v11.0.0 基线**：Mint 整机透明网关 + EasyTier 2.6.4（`--bind-device false` 规避内核 4.4.146 `SO_BINDTODEVICE("lo")` EPERM，启动前 Java `InetAddress` 预解析对端/STUN IPv4 绕开 Android 无 `/etc/resolv.conf`，在家自动直连 `mint:11010`）+ `AndroidKeyStore` AES-256-GCM 密钥加密与全家桶联动。
  - **v10.6.0 控制台全指标交互下钻与传感器中文语义百科**
    - `TelemetryGlossary.java`（纯 Java 零 Android 依赖）：映射常见 Linux `hwmon` / ACPI / NVMe / GPU / Wi-Fi / 内存 / 主板 / ARM 热区传感器至中文名称、所属类别、正常/偏高/过热阈值与通俗解释；内置全部控制台指标与常见 TCP 监听端口中文说明字典。
    - `ClusterNodeState.java`：`SensorReading` 向后兼容新增 `chip` 字段（读取 `hwmon*/name`），采集 `U39_RT_SENS|label|val|chip` 并结合 `chip+label` 去重与主传感器挑选。
    - `ConsoleCockpitHelper.java` / `OverviewUi.java`：新增统一详情下钻弹窗 `showMetricDetailDialog`（完整无截断数值、中文含义、参考阈值、`复制数值` 与筛选联动），覆盖顶部 4 张 KPI 卡、堆叠构成条、全部 KV 指标格、温度传感器卡（主标题中文+副标题驱动芯片）、挂载分区/盘 I/O/块设备、监听端口/网卡、GPU、容器及 Top 进程行。
  - **v10.5.0 U39 原生全景运维遥测台**
    - 移除所有用户可见界面文案中的 `"ServerBox"` 命名，统一为 U39 原生运维遥测语义（`本机软硬件全景监控`）。
    - **本机平板与 UML 独立全景遥测**：`OverviewUi` 即使在 UML 关机状态下也实时采集设备/SoC/ABI/内核/宿主运行时长、8 核实时频谱与调速器、`/proc/meminfo` 构成与 Swap、App JVM 堆与线程数、电池电压/电流/实时功率/供电方式与健康态、热区多路传感器、`TrafficStats` 实时收发速率与活跃 IPv4 接口，并提供 5 维筛选条（`全部 | 计算与内存 | 供电与热区 | 存储与网络 | UML 客体`）。
    - **远端 Linux 安全与深度指标补齐**：`ClusterNodeState` 新增 `ContainerBrief`（容器运行实况）、`TelemetryExtra`（UDP Socket、`TCP SYN_RECV`、`nf_conntrack`、SELinux/AppArmor、`oom_kill`、Swap 分页、`pid_max`/`somaxconn`、NTP 同步、`systemd` 定时器、重启需求、`who`/`last` 登录审计与只读挂载异常告警）及 `DiskIoStat.ioUtilPct`（`/proc/diskstats` `io_ticks` 繁忙度）；同步渲染于 `ConsoleCockpitHelper`、`OverviewUi`（32 核逐核频谱）及 `ClusterDetailDrawer`。
  - **v10.4.0 全维度控制台监测驾驶舱**
    - `ClusterNodeState.java`：单次 SSH 采集扩展至 ServerBox+ 全量维度——多挂载点文件系统与 Inode%（`df -hPT` + `df -iP`）、`lsblk`/sysfs 块设备（型号/传输协议/挂载点）、逐盘实时 I/O（`/proc/diskstats`）、全量温度传感器去重、CPU 构成（User/Sys/IOWait/IRQ/Steal）与主频/调速器/`ctxt/s`/`intr/s`、内存构成（Buffers/Cached/Slab/Shmem/Dirty）、PSI 系统压力（`cpu/memory/io avg10`）、虚拟化/时钟/僵尸进程/防火墙/在线用户、Docker 镜像与暂停数、TCP 5 态（含 `CLOSE_WAIT`）、监听端口、网卡 IPv4/IPv6/MAC/MTU/速率/丢包错包及 Top 5 CPU + Top 5 内存双进程榜。
    - `ResourceMonitor.java`：本机 UML 扩展采集 `Buffers`/`Cached`、任务数、FD 句柄、TCP 5 态、累计流量、多挂载点与 Top 5 内存进程。
    - `ConsoleCockpitHelper.java` / `OverviewUi.java` / `ClusterDetailDrawer.java`：控制台 `概览` 升级为目标感知的 ServerBox+ 驾驶舱（4 项动态 KPI、6 维分类筛选条 `全部 | 计算与内核 | 存储与I/O | 网络与端口 | 进程与服务 | 硬件与安全`、3×2 实时趋势矩阵、逐核频谱、堆叠构成条、16 项系统/内核/安全全景格、多传感器网格、逐盘 I/O/块设备、网卡/端口/TCP 分布及双进程榜），`深度遥测` 同步适配远端目标，并接入 `ClusterStateStore` 监听与静默自动刷新。
  - **v10.3.0 「小 A」独立模型切换管理页与 Alma Pro 体验补齐**
    - `OpsAgentOverlay.java`：新增独立内联模型切换与目录页（`Panel.MODELS`），顶部模型胶囊（`◈ <shortName> ▾`）点击直达，支持统一搜索、厂商前缀分组标签（`全部` / `auto` / `codex` / `deepseek` / `其他`）、卡片化已启用模型列表（含 `● 当前` 高亮与一键切换）及服务商模型目录；设置页收敛为服务商配置 + 模型管理入口卡 + 浮窗/审批偏好（磁吸边缘、键盘避让、重置位置）。
    - `OpsWindowLayout.java` / `OpsAgentConfigStore.java`：新增浮标左右边缘磁吸（`snapBubbleToEdge` + `ValueAnimator` 缓动）、软键盘 `WindowInsets.Type.ime()` 自动避让（`adjustWindowForIme`，不覆盖用户基准几何）、模型 ID 拆分与分组、流式速率胶囊（`⚡ N 字/s`）与 3dp 上下文 Token 水位条、`/` 弹层双标签（`快捷指令 | 常用语`，支持持久化增删）及历史会话按节点筛选标签。
  - **v10.2.0 「小 A」自由拖拽/缩放浮窗与 Alma 体验对齐**
    - 全面更名助手为 **`小 A`**（取自 Alma），覆盖浮标、标题抓手、空状态欢迎卡、输入框占位提示、系统提示词与审计弹窗。
    - `OpsWindowLayout.java`（纯 Java 几何/斜杠指令/回合指标引擎）：提供浮标与窗口双端边界裁剪 (`clampBubble` / `clampWindow`)、6 条 `/` 快捷指令（`/巡检` `/异常` `/容器` `/磁盘` `/网络` `/新对话`）及回合耗时/步数格式化 (`formatTurnMeta`)。
    - `OpsAgentConfigStore.java` / `OpsAgentOverlay.java`：浮标 (`✦ 小 A`) 与展开窗口标题栏 (`⋮⋮ ✦ 小 A`) 均支持自由拖拽、右下角独立底栏缩放抓手 (`◢`) 实时无冲突调整宽高并持久化至 `SharedPreferences`；对齐 Alma 交互新增单回合可折叠工具分组汇总（全部成功自动折叠，存在失败保持展开）、回合指标条 (`步数 · 耗时 · 字数`)、`/` 快捷指令内联弹出层与智能自动滚动 (`↓ 回到底部`)。
  - **v10.1.0 AI 运维框架重构（原生 Markdown / 持久会话 / 技能剧本 / 实时探活）**
    - `OpsMarkdownRenderer.java`：纯 Java 块级解析器 + 原生 Android 富文本渲染（标题、粗斜体、行内代码、左强调引用、横滑表格、暗底代码块含 `复制` 与 `终端运行`）。
    - `OpsThreadStore.java` / `OpsSkillCatalog.java`：多会话持久化（`<home>/ops_threads/`，上限 30 会话）与 6 套内置 SRE 剧本（支持 `<home>/ops_skills/*.md` 扩展）。
    - `OpsToolRegistry.java` / `OpsAgentEngine.java`：新增 `probe_cluster`（并发原生 SSH 实时探活并同步控制台）、`fs_search`、`app_navigate` 3 个 L0 工具；所有节点工具结果首行强制标注真实目标身份与耗时；`cluster_status` 明确区分「未探活」与「失联」，杜绝混淆本机 UML 与远端服务器。
    - `OpsAgentOverlay.java`：4 面板精简布局（`CHAT` / `会话` / `技能` / `设置`），`💭 思考过程` 自动折叠为单行胶囊，工具卡中文化时间线，动态 `✦ AI 运维 / 巡检中… / 待审批` 浮标。
  - **v10.0.2 局域网明文 HTTP 放行（`usesCleartextTraffic="true"`）**
    - 修复 Android 11 拦截局域网 OpenAI 网关/Ollama `http://` 请求的问题，补齐 `User-Agent` 头。
  - **v10.0.1 Alma 风格服务商与 Fetch 模型列表重构**
    - `OpsAgentConfigStore.java` / `OpsLlmClient.java` / `OpsAgentOverlay.java`：服务商保存与模型选择彻底解耦——无需手填模型名即可先保存 Base URL 与加密 API Key，支持一键 **`↻ 获取模型列表`**（`GET /v1/models`，兼容 OpenAI `data[]` 与 Ollama `models[]`）、实时关键词筛选、按需 `+ 添加` / `× 移除`、手动添加兜底及浮窗顶部 `model ▾` 一键切换当前模型。
  - **v10.0.0 全局非阻塞浮窗「AI 运维」Agent（OpenAI-Compatible，Alma 核心思想纯 Java 复刻）**
    - `OpsPageContext.java` / `OpsApprovalGate.java`：动态感知当前工作区、子标签、目标节点、已打开 `InspectorDrawer` 及实时摘要（自动脱敏 `sk-`/`Bearer`/PEM 私钥/密码）；借鉴 Alma `toolapproval.go` + `bash_gate.go` 实现 L0 只读自动 / L1 变更审批（支持本会话同类放行）/ L2 高危强制逐次确认（绝不授会话级权限），并硬拦截破坏性命令、受保护写路径及敏感私钥/shadow 读取。
    - `OpsAgentConfigStore.java` / `OpsLlmClient.java`：OpenAI 兼容 Chat Completions 流式 SSE + Function Calling 客户端（零外部依赖，兼容 OpenAI/DeepSeek/OpenRouter/硅基流动/局域网 Ollama），API Key 复用 `AndroidKeyStore AES-256-GCM` 硬件加密并记录 200 条滚动审计日志。
    - `OpsToolRegistry.java` / `OpsAgentEngine.java`：注册 14 个强类型运维工具（直连 `ClusterStateStore`/`ClusterExec`/`DockerClient`/`ServerOpsToolbox`/`FileManagerOps`/`PortForwardStore`/`SshTunnelStore`），单回合步数上限保护、8 KiB 头尾截断与异步审批闩锁。
    - `OpsAgentOverlay.java`：挂载于 `MainActivity.activityRoot` 顶层的透明穿透浮窗（右下角 `✦ AI 运维` 药丸，展开不阻塞底层页面点击），内置 `📍 当前页` 实时感知条、3 个场景化快捷提问、内联配置面板、流式对话气泡、可折叠工具卡与内联 L1/L2 审批卡。顺手修复冷启动远端目标下 `InfraHubUi.currentDir` 初始停在 `/persist` 的问题。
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
