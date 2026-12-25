# U39 Linux (`u39-changeOS`)

> **版本**：`v11.3.0` (`versionCode 113`) · **平台**：Android 11+ (API 30) ARM64 · **运行时**：ARM64 User-Mode Linux + Docker / Podman + Compose + 原生 `libu39pty.so` + Debian 13 Chroot + JSch 原生 SSH 集群 + 小 A 运维助手 + EasyTier 2.6.4 透明回家网关 · **协议**：[MIT License](LICENSE)

在保持 **SELinux Enforcing** 的旧款 ARM64 Android 平板（实机验证：优学派 U39 / P738，MT8788，Android 11 / Linux 4.4.146）上，基于 **User-Mode Linux（ARM64 UML, SECCOMP 模式）**、原生真 PTY 引擎与可选 PHH Root / Debian 13 Chroot 集成，构建独立完整的平板 Linux 虚拟机与 Docker / Compose 工作台。

---

## 核心特性（v11.3.0）

- **v11.3.0 小 A 多服务商管理与双地址自动路由（2026-12-26）**：
  - **多服务商独立管理（`OpsAgentConfigStore`、`OpsAgentOverlay`）**：支持新增、切换、编辑与删除多个 OpenAI 兼容服务商，各自维护名称、主/备地址、已启用模型列表与独立的 `AndroidKeyStore` AES-256-GCM 加密 API Key（旧配置与密钥零损迁移至 `default`）。
  - **双地址自动切换与实时路由预览（`OpsAgentEngine`、`OpsLlmClient`）**：每个服务商可同时配置 `主地址 / 局域网 Base URL` 与 `在外 / 外网备用 Base URL`；对话与拉取模型列表自动依据在家/在外状态与回家网关状态选择有效地址并实时展示当前生效路由；EasyTier 虚拟 IP 端点直走本地 SOCKS5 `:10808`，规避远端 Mihomo 的物理网卡绑定冲突。

- **v11.0–v11.2.1 零 DNS 污染 EasyTier 2.6.4 回家透明网关（2026-12-26）**：
  - **Scheme A 免 Root 整机透明 VPN（`HomeGatewayVpnService`、`hev/sockstun/TProxyService`）**：内置官方 `EasyTier v2.6.4` 与 `libhev-socks5-tunnel.so`（`mapdns`），精简为 `整机透明 VPN` / `仅本地代理` / `SSH 跳板兜底` 3 种模式；针对 Android 11 / Linux 4.4 旧内核适配 `--bind-device false`、Java `InetAddress` 预解析与 `0.0.0.0` 端口转发。
  - **生态联动与稳定性加固（`HomeGatewayManager`、`HomeGatewayStore`、`HomeGatewayUi`、`NativeSshManager`）**：每设备持久化唯一 `--machine-id <UUID>`；配置弹窗内建 `/24` 网段一致性警告与保存后自动重启；在家探测端口调整为 Mihomo `:7897`；小 A 在外非回环请求自动经回家代理并强制 `Connection: close` 防连接重置；SSH 在外优先尝试 EasyTier SOCKS5 `:10808`。
  - **实机验证**：U39 真机 5G 热点 + `tun0` 实测 `baidu.com` / `google.com` / 宿主机 Docker 服务（`:3425` / `:3000`）与小 A 流式对话全部正常，`SELinux=Enforcing`，零崩溃。

- **v10.0–v10.6 自由悬浮「小 A」集群运维助手与全景交互监控（2026-12-25）**：
  - **「小 A」悬浮助手（灵感源自 Alma）**：全局可拖拽浮标（支持边缘磁吸）、标题栏自由拖动、右下角缩放、软键盘避让与坐标持久化；内建 L0/L1/L2 风险分级审批门禁、会话持久化、运维剧本（Skills）、`/models` 动态拉取筛选与独立模型管理页。
  - **全景交互监控台**：补齐多维度指标点击查看详情与温度传感器中文释义。

- **v8.0–v9.2 原生 JSch SSH 引擎与 ServerBox 级多主机集群控制台（2026-12-25）**：
  - **原生 SSH 与密钥库（`NativeSshManager`、`SshCredentialVault`）**：连接池复用、密码/私钥按需硬件加密管理、跳板机与备用地址自动故障转移。
  - **多节点集群控制台**：支持本机 UML / 内网 / 公网 Linux 节点平滑切换与按节点自动遥测刷新；全量 **27 套宿主 JVM 回归测试** 全部通过。

- **v7.0.0 macOS 质感 × Linux 云计算运维 UI 全面重构（M1–M4 正式版，2026-12-24）**：
  - **设计系统 `UiKit v2` + 5 栏主壳体（`ThemePalette`、`VectorIcon`、`WorkspaceNav`、`InspectorDrawer`）**：落地深空石墨暗色（默认）与 macOS 冷灰浅色双套 Design Tokens、20 枚纯 Canvas 线框矢量图标、5 大工作区（控制台 / 计算与容器 / 终端 / 存储与网络 / 系统设置）+ 统一顶部 macOS Segmented Control + 常驻 `24dp` 底部运维状态条；竖屏自动切换为顶部精简电源栏 + 底部 5 栏图标导航 + `82%` 高度 BottomSheet 抽屉。
  - **macOS 双栏系统设置与控制台瘦身（`SettingsHubUi`、`OverviewUi`）**：设置页升级为 5 分类双栏布局（横屏左侧 `184dp` 列表 / 竖屏顶部胶囊，`FrameLayout` 显隐切换保活状态）；控制台顶部分段收口为 `[概览 | 深度遥测]`，5s 高频遥测仅在深度遥测面板运行，活跃云服务网格具备状态指纹 diff 防抖。
  - **计算与容器工作台 + `InspectorDrawer` 业务抽屉（`ComputeHubUi`、`SettingsActionsHelper`）**：容器详情（三级端口 + 内嵌二维码 + 挂载 + `exec`）、暗底等宽实时日志（关键字过滤 + 一键复制）、Compose `[compose.yml | .env]` 联排编辑与镜像/模板 9 维 ARM64 预览全面迁入右侧 `420dp`（竖屏 BottomSheet）吸底抽屉，内置单调 `sessionToken` + `targetId` 异步防串台校验。
  - **终端 `260dp` 运维抽屉 + Finder 化存储与网络（`TerminalTabsUi`、`InfraHubUi`）**：终端顶部会话标签补齐 5 色环境圆点（绿=UML / 蓝=Docker / 紫=Debian 13 / 琥珀=Android Root / 灰=SSH），横屏右侧内嵌可折叠 `260dp` 运维抽屉（收拢保存会话 / 快捷命令 / 日志搜索高亮），竖屏复用 `InspectorDrawer` BottomSheet；`/persist` 文件管理器与 Docker 命名卷整体抽离至 `InfraHubUi`，提供 Finder 路径面包屑、64 KiB 安全内联编辑抽屉与卷详情归档抽屉，`MainActivity.java` 瘦身至 ~1,200 行，零底层引擎改动。

- **v6.8.0 横竖屏自适应 UI 重构 + 6 套常用 ARM64 自托管服务模板（2026-12-24）**：
  - **竖屏自适应布局（`MainActivity`、`UiKit`、`OverviewUi`、`InstanceHubUi`）**：覆写 `onConfigurationChanged` 实时切换横屏左侧边栏与竖屏顶部精简导航栏，释放 100% 全宽内容区；全应用页头升级为双行可滚动操作栏，编排页竖屏自动切换为上下分栏，环境中心 5 子标签与模板按钮行支持横向滚动，真机竖屏（`1172×1660`）实测标题/副标题 `1136px` 全宽零挤压。
  - **新增 6 套 ARM64 自托管模板（`TemplateCatalog`，内置总数达 17 套）**：新增 **Vaultwarden**（密码库，`:18081`，支持随机强密码 `ADMIN_TOKEN`）、**Syncthing**（P2P 同步，`:18384`）、**Navidrome**（音乐流媒体，`:14533`）、**FreshRSS**（RSS 阅读器，`:18082`）、**IT-Tools**（开发工具箱，`:18083`）、**Gitea**（私有 Git，`:13000`）。
  - **实机验证**：10 套单元测试 **`132/132 PASS`**；U39 真机实测竖屏多页布局与 Vaultwarden 环境变量向导全流程 `PASS`，LAN `:39488` / `:39500` 均 HTTP 200，`SELinux=Enforcing`，零崩溃。

- **v6.7.4 模板分类筛选、YAML 预览、必填校验与随机强密码（2026-12-24）**：
  - **模板浏览与预览升级（`InstanceHubUi`、`TemplateCatalog`）**：新增横向分类筛选条（`全部` / `Web` / `远程访问` / `开发` / `文件互通` 等）与每张卡片的 **「预览 YAML」** 按钮；环境变量字典扩展至覆盖通义千问、PostgreSQL/MySQL/Redis、时区与 PUID/PGID。
  - **环境变量向导与编排 `.env` 体验加固（`InstanceHubUi`、`DevWorkspaceUi`、`MainActivity`）**：模板向导新增必填项校验、密钥 **「显示/隐藏」**、**「粘贴」** 与 **「随机强密码」** 一键生成；AI Agent 配置弹窗同步支持显示/隐藏密钥与一键粘贴；编排 `.env` 弹窗升级可滚动布局并新增 **「一键补齐 YAML 缺失变量」**。
  - **实机验证**：10 套单元测试 **`132/132 PASS`**；U39 真机实测点击「远程访问」筛选 → 打开 Cloudflare 环境变量向导弹窗全流程 `PASS`，LAN `:39488` / `:39500` 均 HTTP 200，`SELinux=Enforcing`，零崩溃。

- **v6.7.3 环境变量说明与填写向导 + `opencode` 官方安装脚本修复（2026-12-24）**：
  - **发行版与模板环境变量向导（`TemplateCatalog`、`InstanceHubUi`、`MainActivity`）**：每个模板卡片直接显示变量需求摘要（开箱即用 / 默认值 / 必填）并新增 **「变量说明」** 与 **「配置环境变量并导入」** 向导弹窗（含中文说明、获取步骤、默认值预填与掩码输入）；Compose `.env` 弹窗自动识别 YAML 中的 `${VAR:-default}` 并生成中文指南与注释模板。
  - **AI Agent 沙箱预置修复与说明补全（`DevWorkspaceCatalog`、`DevWorkspaceUi`）**：`opencode` 切换为官方脚本 `curl -fsSL https://opencode.ai/install | bash`（U39 真机 `102s` 实装 `opencode v2.6.7` **`PASS`**）；`dsh` 修复为 `@deepseek-ai/dsh@latest` 避开 `ETARGET`；9 款预设全部补齐中文环境变量说明与获取方法。
  - **实机验证**：10 套单元测试 **`132/132 PASS`**（`LEFTOVER_TEST_DIRS=0`）；U39 真机 UI 抓树实测确认「环境中心 → 发行版与模板」卡片与按钮已生效；LAN `:39488` / `:39500` 均 HTTP 200，`SELinux=Enforcing`，零崩溃。

- **v6.7.2 AI Agent 预设扩充至 9 个 + Podman 副标题联动（2026-12-24）**：
  - **`DevWorkspaceCatalog` 扩充至 9 款预设**：保留 `opencode`、`claude-code`、`codex-cli`、`python-agent`，新增 **`dsh`（DeepSeek Harness）**、**`antigravity`（Google Antigravity CLI `agy`，Debian glibc）**、**`alma-server`（官方 ARM64 镜像，仅绑定 `127.0.0.1:23001:23001`）**、**`gemini-cli`**、**`qwen-code`**。
  - **容器页副标题动态联动（`MainActivity`）**：切换 Docker / Podman 时副标题同步更新为 `管理全部 Docker / Podman 容器、端口与挂载卷`。
  - **实机验证**：U39 真机 UI 点按切换 Docker (`2/8`) ⇄ Podman (`0/0`) 通过；`claude-code`（`2.1.358`, `102s`, `344.3M`）与 `codex-cli`（`0.180.0`, `221s`, `434.2M`）在 `node:22-alpine` ARM64 容器内实装启动通过；`opencode-ai` 在 240s 窗口内超时待复测。

- **v6.7.1 三处核心调用链闭环修复（2026-12-24）**：
  - **AI Agent 预设 `.env` 与 Compose 项目 ID 绑定**：`DevWorkspaceUi` → `InstanceHubUi` → `MainActivity` 改为经 `files.importYaml(...)` 获取真实项目 ID 后写入 `projects/<id>/.env`，彻底消除路径错位。
  - **Docker / Podman 运行时真实切换**：容器页工具栏新增持久化 **「引擎: Docker / Podman」** 切换按钮，`DockerClient` 列表查询跟随 `ContainerRuntime.active()` 动态切换。
  - **`DeviceProfile` 动态内存档位**：`GuestService` 读取设备真实 `totalMem` 并动态传入 `DeviceProfile.genericArm64(...)` 给看门狗压力评估。

- **v6.7 Telegram 告警、AI Agent 沙箱工作台、Podman 抽象与本地回环桥接（2026-12-24）**：
  - **Telegram Bot API Webhook 支持（`WebhookNotifier`）**：识别 `api.telegram.org` 并提取 `chat_id` 生成标准 `sendMessage` 载荷。
  - **AI Agent 沙箱工作台（`DevWorkspaceCatalog`、`DevWorkspaceUi`）**：内置 `opencode`、`claude-code`、`codex-cli`、`python-agent` 4 款 ARM64 非特权隔离预设（不挂载 `docker.sock`、限制 `/persist/workspaces/<name>`、配合 `ComposeEnvStore` 隔离保存 `.env` 密钥）。
  - **Docker / Podman 运行时抽象（`ContainerRuntime`）**：统一 `DOCKER` 与 `PODMAN` 命令构造与容器引用防注入校验。
  - **本地回环文件桥接与去机型化（`LocalBridgeCatalog`、`TemplateCatalog`、`DeviceProfile`、`UnattendedWatchdog`）**：新增 `127.0.0.1` 回环 WebDAV (`:18085`) 与 FileBrowser (`:18086`) 模板；抽离 `DeviceProfile` 供后续跨机型适配。全量 **10 个测试套件（`120/120 PASS`）** 通过。

- **v6.6 工程解耦与 GitHub Actions CI 流水线（2026-12-24）**：
  - **备份与加密 UI 控制器抽离（`BackupUiController`、`MainActivity`）**：将分级备份、流式 AES-256-GCM 加解密、预览恢复与 `global_backup.undo` 治理整体抽离为独立控制器，降低 `MainActivity` 维护复杂度。
  - **GitHub Actions CI（`.github/workflows/ci.yml`）**：自动编译全部源码与测试、运行全部 **9 个测试套件（`114/114 PASS`）**、校验零临时目录残留并构建验证 `U39-Containers-empty.apk`。

- **v6.5 容器资源治理、Compose `.env` 隔离与 `code-server` IDE 模板（2026-12-24）**：
  - **单容器资源硬限额（`DockerClient`、`AppDeployWizard`、`MainActivity`）**：运行容器向导与图形化部署向导新增 `--memory`/`--cpus` 及 `mem_limit`/`cpus` 硬限额校验与快捷预设，防止单容器耗尽 4 GB 平板内存。
  - **Compose `.env` 隔离编辑与同步（`ComposeEnvStore`、`PtyClient`、`MainActivity`）**：按实例隔离存储项目 `.env` 并支持语法校验与敏感密钥脱敏，同步至客体 `/persist/projects/<id>/.env`（`chmod 600`）。
  - **内置 `code-server` ARM64 浏览器 IDE 模板（`TemplateCatalog`）**：挂载 `/persist/workspace` 并预设 `512m / 2.0 核` 限额；全量 **`112/112`** 单元测试通过。

- **v6.4 HomeLab 远程运维增强与全局恢复治理（2026-12-24）**：
  - **无人值守 Webhook 远程推送（`WebhookNotifier`、`GuestService`、`MainActivity`）**：纯 Java 零依赖支持飞书 / 钉钉 / Bark / 通用 JSON Webhook，自动 URL 密钥脱敏与 15 分钟同事件冷却限流；接入看门狗连续 3 次 PTY 心跳失联与温控/宿主内存 `CRITICAL` 高危告警，设置页支持配置与一键测试推送。
  - **HomeLab 外网安全穿透模板（`TemplateCatalog`）**：新增内置 ARM64 模板 `cloudflare-tunnel`（`cloudflare/cloudflared:latest`）与 `tailscale-node`（`TS_USERSPACE=true` 用户态免 TUN）。
  - **全局撤销副本 UI 治理与长稳监控脚本（`BackupManager`、`MainActivity`、`docs/scripts/u39_endurance_monitor.py`）**：设置页实时展示 `global_backup.undo` 体积并支持一键回退或清理；新增 PC 侧只读 ADB 长稳采样脚本；全量 **`109/109`** 单元测试通过。

- **v6.3.1 独立审计剩余缺陷收口（2026-12-24）**：
  - **全局多实例备份原子恢复闭环（`BackupManager`、`MainActivity`）**：新增 `importGlobal()` 原子恢复与 `global_backup.undo` 失败回滚、补齐 `ports.tsv` 打包与白名单校验，设置页重新开放全局多实例备份导出与二次确认恢复。
  - **Debian 13 `u39ctl` 白名单透传 `TERM`**：升级 `/data/local/u39ctl` 白名单透传 `xterm-256color`（真机 `tput colors = 256`）同时兼容管道模式并拦截恶意串。
  - **开机广播与多实例端口隔离加固（`AndroidManifest`、`BootReceiver`、`PortForwardStore`、`GuestService`、`build-local.sh`）**：移除无效静态 `USER_UNLOCKED`、`BootReceiver` 改用 `goAsync()` 防 ANR、`PortForwardStore` 按实例目录隔离并去重防超限、`build-local.sh` 支持独立 Release Keystore 环境变量；全量 **`106/106`** 单元测试通过。

- **v6.3 无人值守看门狗、`unless-stopped` 自动恢复修复与真机可靠性验收（2026-12-24）**：
  - **修复洁净关机破坏 `unless-stopped` 自动恢复的底层缺陷（`runtime/service.sh`）**：移除停机时显式 `docker stop` 调用，改为直接向 `dockerd` 发送 `SIGTERM` 并 `wait`，在保持 `U39:CLEAN` 洁净卸盘的同时完整保留 Docker `unless-stopped` 容器重启自动恢复语义。
  - **无人值守看门狗与 4 GB RAM/热控策略（`UnattendedWatchdog.java`、`GuestService.java`）**：新增 60 秒后台 PTY 心跳巡检、连续 3 次失联有界告警、4 GB 宿主/客体/电池温度三维压力评估及隔离式 `.u39enc v2` 加密往返与篡改拦截演练。
  - **实测验收**：`103/103` 单元测试通过（`LEFTOVER_TEST_DIRS=0`）；U39 真机实测冷启动 `28.7s`、洁净关机 `5s`（零活跃 WakeLock 残留）、重启 `19s` 后 `u39-memos`（`:39488`）与 `u39-arcade`（`:39500`）均自动恢复返回 HTTP 200（`CRASH_LOG: NONE`）；连续 `>=2h / >=8h` 过夜耐力如实标注为 `NOT TESTED`。

- **v6.2 多服务 Compose 持久化闭环、应用生命周期与原生局域网 QR（2026-12-24）**：
  - **纯 Java 原生 QR 码与局域网直连（`QrCodeEncoder`、`NetworkDiagnostics`、`PortForwardStore`、`NetworkCenterUi`）**：零第三方依赖生成 ISO/IEC 18004 二维码，网络中心与已安装应用支持一键 **「扫码访问」**、自动探测本机局域网 IP 与 **「开放局域网 / 改仅本机」** 显式切换（新端口默认保持 `127.0.0.1`）。
  - **多服务 Compose 向导与更新/回退闭环（`AppDeployWizard`、`MainActivity`）**：多服务 Compose 支持主端口自动同步；修复多服务容器终端动态解析与更新后镜像摘要/修订版本持久化。
  - **实测验收**：`99/99` 单元测试通过；U39 真机实测双服务 Compose 栈部署、跨重建持久化、`v1 → v2` 更新、`v2 → v1` 回退及网络中心 QR/局域网 UI 全部 `PASS`。

- **v6.1 完整终端交互、`u39pty` 信号修复与真机 PTY 验收（2026-12-24）**：
  - **修复 UML 后台 PTY 忽略 `Ctrl+C` 缺陷（`runtime/u39pty.c`）**：在子进程路径新增 `reset_child_signals()` 重置 `SIGINT/SIGQUIT/SIGTSTP` 等信号为 `SIG_DFL` 并显式设置 `SHELL`/`LANG=C.UTF-8`，重编 `u39pty` 并打包入 `check.gz`；真机实测 `SIGINT_IGNORED=False`，`Ctrl+C` 在 `0.9s` 内中断前台进程。
  - **流式 UTF-8 与完整 VT100/ANSI 终端能力（`Utf8StreamDecoder`、`TerminalView`、`TerminalSessionManager`、`TerminalTabsUi`）**：接入有状态增量 UTF-8 解码器消除跨包中文/Emoji 乱码；支持 `DECCKM`、`DECTCEM`、单会话 `DSR/DA1`、`xenl` 延迟换行、CJK 宽字符清理、硬件键盘 `F1–F12` 及防注入 `buildSafeSshCommand()`。
  - **实测验收**：`95/95` 单元测试通过；U39 真机全套交互 PTY（动态缩放 `30x100→40x120`、`vi` 中文编辑保存、`top`、`less` 搜索、`Ctrl+C`、`Tab` 补全、分包 UTF-8）全量 `PASS`。

- **v6.0.2 核心正确性、安全审计收口与真机 PTY 粘贴验收（2026-12-24）**：
  - **目标锁定粘贴与每会话有序写入（`TerminalPasteController`、`TerminalWriteQueue`）**：锁定目标会话 ID、连接代次与写入队列，解决大段粘贴中途切标签/切广播/重连串台与并发乱序风险；统一菜单粘贴、外接键盘 `Ctrl+V` / `Shift+Insert` 与 IME 批量输入并支持 Bracketed Paste Mode（`CSI ? 2004 h/l`）；U39 真机 UML PTY 实测 `100 KB` 与 `1 MB` 落盘 `SHA-256` 100% 一致。
  - **事务化部署、9 态 OCI 核验与恢复状态机分离（`DeployTransaction`、`AppCompatibility`、`RecoveryManager`、`BootReceiver`）**：将用户主动停机意图（`DesiredState`）与运行日志解耦；精选应用进入向导前异步执行真实 OCI Registry 探测；部署失败自动回退临时容器与新分配端口且绝不删除用户数据卷。
  - **流式分块 AES-256-GCM 加密备份与安全边界加固**：`BackupEncryption` 升级 64 KiB 分块流式加密（`VERSION_STREAM = 2`）并接入设置页 `.u39enc` 导出/导入；补齐 `FileManagerOps` 路径穿越折叠与解压 Zip-Slip/Tar-Slip 防护、`DockerClient` `extraCmd` Shell 注入防护、`MainActivity` `singleTop` 通知直达终端、`restartUml` 状态机轮询与 `GuestService` 并发可见性修复。
  - **测试与发布治理**：`LauncherTest`（`80/80 PASS`，自动清理 `test-*` 临时目录）+ `V602RegressionTest`（`11/11 PASS`）；`releases/` 仅保留最新已验证版本目录。

- **三层架构 UI 解耦（v3.0.1 优化）**：Android 宿主层直接只读浏览/搜索 GitHub 与检测 OCI ARM64 兼容性（无需启动 UML 或开启 UML 联网开关）；UML Linux 虚拟机拥有独立电源、终端、监控与统一网络/代理；容器层运行于 UML 内部并继承 UML 网络与代理。

- **平板独立 3.0 里程碑：AES-256-GCM 加密备份引擎与一键 3.0 自检（v3.0 新增）**
  - 内置 `BackupEncryption`（`PBKDF2WithHmacSHA256` + `AES-256-GCM` 认证加密容器 `.u39enc`），支持错误口令与任意字节篡改拦截。
  - 「总览仪表盘」顶部新增 **「3.0 自检」** 一键平板独立自检，脱离电脑实时核验多实例隔离、洁净卸盘、回环端口安全、AES-256-GCM 引擎、多发行版规范与耐力阶段并支持一键复制报告。

- **平板独立总览仪表盘与镜像页双层导航优化（v2.9 新增）**
  - 侧栏新增首屏 **「总览」** 仪表盘：一屏汇聚 4 格核心 KPI（Linux 与健康、容器与应用、存储与数据盘、稳定性与功耗）、6 项触控快捷操作台、平台健康巡检建议（未洁净卸盘/局域网暴露/内存与温升提醒及一键跳转）与已安装应用/端口速览。
  - 镜像与应用中心顶部拆分为「标题 + 操作栏」与「独立子标签栏」，并优化 GitHub 开源项目卡片长镜像路径换行布局。

- **长期运行历史趋势图与充放电功耗分桶（v2.8 新增）**
  - 「监控」页新增 **「长期运行历史趋势与充放电功耗分桶（2.8）」** 卡片：原生 `Canvas` 绘制 **客体内存占用 (%)** 与 **电池温度 (°C)** 双折线历史趋势（持久保留最近 `120` 点，支持一键清空）。
  - 严格区分 **电池供电运行**、**插电充电运行** 与 **停机基线** 三类功耗/温升桶，防止插电发热污染电池续航数据，并自动追踪耐力阶段（短期采样 / ≥30m / ≥2h / ≥8h 过夜）。

- **多发行版兼容规范、持久化开发环境与终端体验升级（v2.7 新增）**
  - 建立 **Alpine Linux / Debian / Ubuntu ARM64** 多发行版兼容规范与实时评估器（核验 CPU 架构、SquashFS 格式、`/sbin/u39-init`、`u39pty`、运行库与内存门槛），在「环境 → 发行版与模板」提供规范徽标与完整规范查阅。
  - 「开发与性能」新增一键初始化 `/persist/dev` 持久化开发环境（`profile.sh`、`pip-cache`、`npm-cache`、`venv` 重启不丢），AI Agent 隔离工作区升级支持 **Python 3.12 / Node.js 22 / Shell+Git** 三种非特权、限内存运行模板。
  - 「终端」新增 **剪贴板粘贴**、**`A-` / `A+` 动态字号缩放（自动同步 PTY 尺寸）** 与 **命令历史 / 开发快捷命令弹窗**。

- **独立网络中心、轻量文件管理器与多目录挂载（v2.6 新增）**
  - 侧栏新增 **「网络」** 专属中心：清晰展示三级端口转发链路（`Android 端口 → UML 客体端口 → Docker 容器端口`），内置服务访问与 HTTP 健康检查、自动端口分配/释放、局域网默认关闭安全横幅、Docker 网络列表与详情检查、DNS/代理/镜像源诊断以及 `/proc/net/dev` 实时 RX/TX 流量统计。
  - 「数据卷」升级为 **轻量文件管理器**：提供 6 类存储分类快捷栏（持久数据、应用数据、Compose 项目、开发工作空间、共享交换目录、临时文件），支持文件搜索、属性/权限/属主查看、重命名、复制、移动、`.tar.gz`/`.zip` 压缩与解压，并严格保护 Docker 内部元数据路径防止误删。
  - 挂载管理支持多行 `:rw`/`:ro` 挂载、目标路径冲突检测、卷被哪些容器使用展示，且默认采用 `/persist/apps/<应用>` 独立业务目录而不直接暴露整个 `/persist`。

- **GitHub 开源应用部署中心、9 维兼容性报告与已安装应用管理（v2.5 新增）**
  - 支持输入 GitHub 仓库链接、`owner/repo`、关键词、GHCR / Docker Hub 镜像与远程 Compose 链接；内置 12 款 ARM64 开源候选应用（Memos、Uptime Kuma、File Browser、Gitea、Miniflux、Homepage、Syncthing、IT-Tools、Nginx、Redis、PostgreSQL、Node-RED）。
  - 提供 **9 维结构化兼容性报告**（ARM64 支持、内核/特权、内存、磁盘、数据库/缓存依赖、网络、持久化、镜像证据、部署方式）与 **图形化部署向导**（三级端口映射、`/persist/apps/<id>` 隔离目录、环境变量、实时 Compose 预览、草稿自动保存恢复）。
  - 新增按实例隔离的 **「已安装应用」** 管理面板，记录镜像摘要与配置版本，支持启停、重启、含数据库高风险确认的更新、配置版本回退、日志、终端、打开 Web 与保留数据卸载。

- **统一实例上下文、多实例数据隔离与分级备份体系（v2.4 新增）**
  - 引入统一 `InstanceContext`，将所有实例的 `data.img`、离线扩容、快照、`e2fsck` 恢复检查、开机自检、诊断报告与 `.zip` 备份严格绑定到当前活跃实例目录（`default` 兼容 `files/`，非默认实例独占 `files/instances/<id>/`），彻底消除切换实例后误操作默认磁盘的风险。
  - 备份体系升级为单实例数据盘快照 + 3 种 `.zip` 作用域（**实例完整备份**、**仅项目与配置备份**、**全局多实例备份**），导入前支持归档内容预览，并提供「恢复到当前实例」与「恢复为新实例」（含失败自动回滚与预留加密元数据字段）；健康状态机新增切实例防旧回调覆盖及初始化容器正常退出区分。

- **数据卷与目录通用容器挂载（v2.3 新增）**
  - 「数据卷」页 `/persist` 目录栏、子目录行及 **Docker 命名卷** 列表全部改为镜像无关的 **「▶ 挂载到容器…」 / 「挂载到容器」** 入口，不再硬编码 `nginx:alpine`；拉起运行容器向导默认预填 `<目录或卷名>:/data`，内置本地镜像快捷标签与选择器、按所选镜像自动适配默认容器路径与端口，并提供 `→ /data`、`→ /workspace`、`→ /app`、`→ /usr/share/nginx/html` 一键改写容器内挂载点。

- **一键脱敏诊断报告与版本元数据动态化（v2.2 新增）**
  - 设置页支持一键查看/复制结构化脱敏诊断报告（应用版本、SELinux、活跃实例、端口表、六维健康状态、恢复记录与温度/功耗基线），内置正则引擎自动擦除 `u39_tok`、代理凭据、Bearer 令牌与私钥块；完整环境备份包动态写入当前真实版本号。

- **开发工具链、AI Agent 隔离工作区、USB 只读探测与温度/功耗基线（v2.1 新增）**
  - 「环境」页新增 **「开发与性能」** 子标签：支持 Python 3 / Git / Node.js / C-C++ 只读版本探测与命令复制；支持在 `/persist/workspaces/<name>` 幂等初始化 AI Agent 隔离工作区并一键载入非特权 ARM64 Python 编排模板。
  - 内置只读温度、功耗与性能基线记录器（`files/bench_history.tsv`），自动对比停机基线与 UML 运行态的温升、估算功率差值与启动耗时；支持通过 `UsbManager` 只读枚举已接入的 USB/OTG 外设。

- **多 Linux 实例、多发行版 ARM64 SquashFS 与版本化模板生态（v2.0 新增）**
  - 「环境」页升级为 **Linux 实例 / 发行版与模板 / 跨环境入口** 三子标签；支持新建多个独立 Linux 实例（独占 `files/instances/<id>/data.img`、独立端口 `:39500+`、独立 128-bit 会话令牌与可调 CPU/内存），保留 `default` 默认实例不可删除，仅在停机态允许安全切换与删除。
  - 内置 `Alpine Linux 3.24.2`（`files/system.sq`），支持通过 Android SAF 导入自定义 ARM64 SquashFS (`.sq`) 发行版镜像，严格校验魔数（`hsqs`/`sqsh`）、1.5 GiB 上限与 SHA-256，并阻止删除仍被实例引用的发行版。
  - 内置 6 套经过 ARM64 校验的 `v2.0.0` Compose 模板（含版本号、建议内存与 SHA-256），支持一键导入编排编辑器及自定义模板版本递增。

- **跨环境统一入口：UML Alpine / Debian Chroot / Android 宿主（v1.7 新增，补全 1.6 里程碑）**
  - 侧栏新增「环境」页面，清晰区分并展示 UML 客体 root、Debian Chroot（`/data/local/linux/deb13` + `/data/local/u39ctl`）与 Android 宿主沙箱 UID 的真实身份与真实路径。
  - 默认以普通应用 UID 执行只读探测，绝不静默提权；权限拒绝自动标记 `权限受限（可恢复）` 并提供按需只读自检、按需 Root 探测及跳转原 Debian 管理器（`local.u39.manager`）/ Termux 入口。

- **多会话终端与限频只读资源监控（v1.6 新增）**
  - 支持最多 6 个并发独立 PTY 会话标签，Linux 主机 Shell 与容器 `docker exec` 会话分离，关闭单个会话不影响其他并发会话；关机前自动释放终端与监控连接确保 `U39:CLEAN` 洁净卸盘。
  - 新增「监控」只读仪表盘（最小 5s 限频、切页自动停止轮询），展示平板电池电量与温度、Linux 启动耗时、客体 CPU 负载/内存、`/persist` 使用量、端口转发状态及 Docker 容器实时 CPU/内存/网络/磁盘 IO。

- **后台保活、数据盘预检、有界异常恢复与可选开机启动（v1.5 新增）**
  - 前台通知实时展示资源与运行状态并提供快捷「停止 Linux」操作；可选 **Partial WakeLock 息屏保活**（停机严格释放零泄漏）与系统电池优化白名单入口。
  - 新增停机态一键离线只读 ext4 检查（`e2fsck -f -n`）与异常退出/未洁净卸载状态持久化；可选异常自动恢复（10 分钟内最多 2 次，脏盘或主动停机自动停止）与 Android 开机自启（先检查数据盘，异常即阻止并告警，绝不覆盖原盘）。

- **数据盘离线安全扩容与可变容量备份（v1.4 新增）**
  - 解除 2 GiB 固定容量假设，支持 `2–16 GiB`（1 MiB 对齐）可变容量数据盘、快照与完整环境 `.zip` 备份（兼容旧 2 GiB 与新扩容备份包）。
  - 内置 Android Bionic 版 `e2fsprogs 1.47.4` 离线工具链（`libe2fsck.so` + `libresize2fs.so`），在 Linux 停机后通过隔离副本执行 `e2fsck -f -p → resize2fs → e2fsck -f -n` 完整校验，保留 `data.img.undo` 撤销副本并原子切换，支持一键回退。
- **GitHub 开源项目镜像发现与 ARM64 检测（v1.3 新增）**
  - 「镜像与应用中心」默认以 **GitHub 开源项目** 为首页，支持粘贴仓库链接、`owner/repo`、`ghcr.io/...` 或关键词搜索；严格依据仓库官方 `compose.yml` 与 `README.md` 提取镜像证据，通过纯 Java OCI Registry v2 客户端核验 `linux/arm64` 架构兼容性，自动拦截仅 `amd64` 镜像、标注敏感配置（`privileged`、`docker.sock`）并支持单容器预填或多服务 Compose 一键导入。
- **动态端口转发与 HTTP 健康检测（v1.3 新增）**
  - `librouter.so` 支持通过 `U39_HOSTFWDS` 动态配置多条 Android 本机回环端口映射（保留 `39489 -> 18089` PTY 通道，兼容 `39488 -> 18080`），提供冲突拦截、重启生效状态追踪、独立后台 TCP + HTTP 健康探测与可选局域网开放（默认关闭）。

- **独立 Linux 虚拟机电源与可调资源**
  - 左下角总开关 **「启动 Linux / 关闭 Linux」** 仅控制底层 ARM64 UML 虚拟机电源，默认**纯净启动 Linux 与终端**（约 18–22s 就绪），不再强制拉起示例容器。
  - 在 **「设置 → Linux 虚拟机资源与启动（UML）」** 中可自由调节 **CPU（`1 / 2 / 4 核`）**、**内存（`512 / 768 / 1024 MiB`）** 及 **「开机自动部署默认 Compose 项目」** 开关，重启虚拟机即通过 `ncpus=` / `mem=` / `u39_nocompose=1` 内核参数生效。
- **P0 工程可靠性与数据安全（v1.2 新增）**
  - **Compose 多项目隔离**：移除全局 `COMPOSE_FILE` / `COMPOSE_PROJECT_NAME`，始终显式指定 `--project-name` 与 `--file`；稳定项目名映射（`compose_map.tsv`）防止改 YAML 导致命名卷孤立；编排页拆分 **「停止 stop」** 与 **「移除 down」**；关机自动优雅 `docker stop` 全部容器。
  - **安全文件编辑器（`FileGuard`）**：严格限制 64 KiB 编辑上限，超限自动只读预览并禁写、拒绝二进制/非法 UTF-8、保存前检测并发修改冲突并通过 SHA-256 校验原子落盘。
  - **完整环境备份与恢复（`BackupManager`）**：与 2 GiB 仅数据盘快照明确分离，支持通过 Android SAF 导出/导入含 `data.img`、全部 Compose 项目、脱敏设置与 SHA-256 清单的完整 `.zip` 环境包并原子回滚。
  - **六维健康状态机（`HealthState`）**：独立追踪 `Linux`、`磁盘`、`Docker`、`PTY`、`项目`、`端口` 六维状态，异步独立探测 `docker info` 并核验关机洁净卸载信号 `U39:CLEAN`。
  - **版本治理与防降级（`launcher/release-tools.sh`）**：提供 `verify-release` / `archive-release` / `safe-install`，自动核验 `aapt2` 版本号、`zipalign`、v3 签名、`bundle/` 全量哈希，默认阻止静默降级。
- **参考 Docker Desktop / OrbStack 的横屏平板工作台**
  - 采用**左侧常驻导航栏 + 底部虚拟机电源栏 + 右侧独立工作区**布局，涵盖 6 个正交模块：
    - **容器**：状态表格、启停/重启/日志/`docker exec -it` 终端/详情挂载点浏览，以及支持端口、多行卷挂载、环境变量与实时 `docker run` 命令预览的 **「+ 运行容器」向导**。
    - **编排（Compose）**：左右分栏项目库与 `compose.yml` 实时编辑器，内置 3 套 ARM64 常用模板，支持保存、校验（`docker compose config -q`）、热部署（`up -d`）、停止（`stop`）与移除（`down`）。
    - **镜像**：本地镜像管理（一键 **「▶ 运行」** 拉起创建向导、删除、清理悬空、离线 `.tar` 导入）+ 镜像商店（手动拉取、Docker Hub 搜索、ARM64 官方常用目录）。
    - **数据卷与持久目录**：`/persist` 持久化目录文件管理器（浏览、新建目录/文件、安全内联 UTF-8 编辑器、一键 **「▶ 挂载到容器…」**）+ Docker 命名卷管理（浏览文件、挂载到任意容器、新建与清理）。
    - **终端**：原生 `TerminalView` 真 PTY 登录 Shell（`xterm-256color`，支持 ANSI 色彩、`vi`、`docker exec -it`、快捷功能键与底部命令输入框）。
    - **设置**：UML 资源配置、网络代理（系统/手动/Clash 快捷填充 + 连通性自检）、Docker 镜像加速源与自检、2 GiB 数据盘快照、完整环境 `.zip` 导出/导入、六维健康状态与防截图开关。
- **本地优先与安全基线**
  - 默认**离线启动**；开启联网后也仅监听 Android 本机回环 `127.0.0.1`（`39488 -> 18080` Web 转发、`39489 -> 18089` PTY 终端），不暴露局域网。
  - PTY 通道每次开机动态生成 128-bit 随机 `u39_tok` 令牌鉴权；应用默认开启 `FLAG_SECURE` 防截屏；关机自动清理全部 `libuml-4k` / `librouter` / `u39pty` 进程，零残留。

---

## 架构总览

```mermaid
flowchart LR
  subgraph Host["Android 11 宿主 (非 Root · SELinux Enforcing)"]
    UI["MainActivity / UiKit / TerminalView<br/>(6 模块桌面工作台)"]
    SVC["GuestService (前台服务)<br/>ncpus / mem / u39_tok / proxy"]
    RTR["librouter.so + QEMU Slirp<br/>127.0.0.1:39488 -> 18080<br/>127.0.0.1:39489 -> 18089"]
    UI <--> SVC
    SVC --> RTR
  end

  subgraph Guest["ARM64 UML 虚拟机 (Linux 7.2 SECCOMP)"]
    INIT["init.sh / service.sh<br/>(Alpine Linux 用户态)"]
    DOCKER["dockerd + docker compose"]
    PTY["u39pty (:18089 · 128-bit token)"]
    DISK["ubd0: 2 GiB ext4 (/persist)"]
    INIT --> DOCKER
    INIT --> PTY
    DOCKER --- DISK
  end

  RTR <== "vec0 socketpair" ==> Guest
```

---

## 仓库目录结构

```text
.
├── launcher/                       # Android 客户端源码（纯 Android SDK，零第三方依赖）
│   ├── app/src/main/
│   │   ├── AndroidManifest.xml
│   │   └── java/local/u39/containers/
│   │       ├── MainActivity.java   # 主界面与 6 大模块工作区
│   │       ├── UiKit.java          # 桌面风格 UI 原语组件库
│   │       ├── DockerClient.java   # Docker / Compose / 卷文件命令封装
│   │       ├── FileGuard.java      # 文件编辑 64 KiB 护栏、UTF-8 校验与并发冲突检测
│   │       ├── BackupManager.java  # 可变容量完整环境 .zip 导出/导入与原子回滚
│   │       ├── DiskExpander.java   # 离线安全扩容引擎（e2fsck + resize2fs + 撤销保护）
│   │       ├── DiskExpandUi.java   # 设置页数据盘扩容与撤销副本交互面板
│   │       ├── RecoveryManager.java# 数据盘状态预检、离线修复与有界异常恢复引擎
│   │       ├── RecoveryUi.java     # 设置页后台保活、异常恢复与开机启动面板
│   │       ├── BootReceiver.java   # 可选 Android BOOT_COMPLETED 预检自启接收器
│   │       ├── TerminalSessionManager.java # 多会话终端模型（主机/容器分离与上限控制）
│   │       ├── TerminalTabsUi.java # 多标签真 PTY 终端工作区
│   │       ├── ResourceMonitor.java# 客体/容器只读指标解析与 5s 限频器
│   │       ├── MonitorUi.java      # 资源监控仪表盘（电池温度、CPU/内存/容器 stats）
│   │       ├── PortForwardStore.java # 动态端口转发表持久化与冲突保护
│   │       ├── PortForwardUi.java  # 设置页端口转发与健康探测交互面板
│   │       ├── OciRegistryClient.java # 纯 Java OCI Registry v2 ARM64 架构检测
│   │       ├── GitHubCatalog.java  # GitHub 开源项目仓库解析与 Compose 证据提取
│   │       ├── GitHubUi.java       # 镜像与应用中心 GitHub 项目浏览与导入面板
│   │       ├── HealthState.java    # 六维统一健康状态机（Linux/磁盘/Docker/PTY/项目/端口）
│   │       ├── GuestService.java   # UML 虚拟机生命周期与前台服务
│   │       ├── GuestFiles.java     # 可变容量数据盘（2–16 GiB）、快照、项目库与稳定名映射
│   │       ├── GuestProtocol.java  # 客体事件协议解析
│   │       ├── PtyClient.java      # 本地回环真 PTY 客户端（令牌鉴权与 SHA-256 同步）
│   │       ├── TerminalView.java   # 原生 ANSI 终端渲染视图
│   │       ├── OfficialCatalog.java# ARM64 官方常用镜像目录
│   │       ├── StatusCheck.java    # 本机端口与健康检测
│   │       ├── EnvironmentHub.java # 跨环境探测与权限拒绝可恢复核心（UML/Debian/Android）
│   │       ├── EnvironmentUi.java  # 跨环境统一入口视图
│   │       ├── InstanceStore.java  # 多 Linux 实例注册表、独占盘与端口隔离
│   │       ├── DistroStore.java    # ARM64 SquashFS 发行版导入、魔数与 SHA-256 校验
│   │       ├── TemplateCatalog.java# 版本化 ARM64 Compose 模板目录与自定义版本管理
│   │       ├── InstanceHubUi.java  # 环境页四子标签统一工作区（实例/发行版与模板/跨环境/开发与性能）
│   │       ├── DevWorkspaceCatalog.java # ARM64 开发工具链预设与 AI Agent 隔离工作区生成器
│   │       ├── ThermalPowerBench.java   # 只读温度、功耗与性能基线对比追踪器
│   │       ├── DevWorkspaceUi.java      # 开发工具链、AI Agent、USB 探测与性能对比面板
│   │       ├── DiagnosticsReport.java   # 结构化脱敏诊断报告与敏感令牌擦除引擎
│   │       └── ThemePalette.java   # 明/暗双主题色板
│   ├── tests/LauncherTest.java     # 26 组单元测试（覆盖 P0 #1–#4、1.3–1.7、2.0–2.2 全模块）
│   ├── release-tools.sh            # 版本校验、归档与防降级安全安装脚本
│   └── build-local.sh              # aapt2 + javac + d8 + zipalign + apksigner 一键构建脚本
├── runtime/                        # ARM64 UML 客体启动脚本与原生组件源码
│   ├── init.sh                     # UML initrd 早期挂载与 switch_root
│   ├── service.sh                  # 客体网络、代理、dockerd、u39pty 与多项目 Compose 隔离
│   ├── u39pty.c                    # 客体 PTY 守护进程（带会话令牌鉴权）
│   ├── router-app.c                # 宿主端 UML vec0 <-> QEMU Slirp 转发桥
│   └── build-v07.py                # 交叉编译 u39pty/librouter 并重打包 check.gz
├── workflows/                      # 开发与验证工作流说明
├── 双服务示例.yml                   # 内置双服务共享卷 Compose 示例
├── 在线拉取示例.yml                 # 联网拉取镜像 Compose 示例
├── 使用说明.md                      # 平板端详细使用指南
├── 实机验证.md                      # 早期 U39 非 Root UML 实测报告
├── 进度.md                          # 版本演进与每次真机验收日志
└── LICENSE                         # MIT 开源协议
```

---

## 构建与测试

> **注意**：由于 GitHub 单文件 100 MB 限制，本仓库仅跟踪源码与文档，不包含预编译的大体积运行时二进制（`bundle/` 目录与成品 `.apk`）。

### 1. 环境要求
- Android SDK（`platforms/android-34` + `build-tools/34.0.0`）与 JDK 17+
- Git Bash（Windows）或 Linux / macOS Shell
- （可选，仅修改 `runtime/` 时需要）Python 3.11+ 与 Zig 0.13.0（用于交叉编译 `aarch64-linux-musl` 的 `u39pty` 与 `librouter.so`）

### 2. 准备运行时二进制 (`bundle/`)
将以下 ARM64 UML 运行时与离线 ext4 工具文件放入 `bundle/`（来源见下方致谢）：
- `bundle/lib/`: `librouter.so`, `libuml-4k.so`, `libumlstub-4k.so`, `libqemu-system-aarch64.so`, `libslirp.so`, `libe2fsck.so`, `libresize2fs.so`, `libblkid.so`, `libuuid.so`, `libandroid-posix-semaphore.so`
- `bundle/assets/`: `check.gz`, `system.sq`, `nginx.tar`

### 3. 编译 APK、单元测试与安全安装

```bash
# 运行全部 7 组单元测试
mkdir -p /tmp/u39t
javac -encoding UTF-8 -d /tmp/u39t \
  launcher/app/src/main/java/local/u39/containers/GuestProtocol.java \
  launcher/app/src/main/java/local/u39/containers/GuestFiles.java \
  launcher/app/src/main/java/local/u39/containers/FileGuard.java \
  launcher/app/src/main/java/local/u39/containers/HealthState.java \
  launcher/app/src/main/java/local/u39/containers/BackupManager.java \
  launcher/tests/LauncherTest.java
java -ea -cp /tmp/u39t local.u39.containers.LauncherTest

# 编译并签名完整安装包（仅验证空壳 APK 可加 --empty）
cd launcher
bash ./build-local.sh

# 校验归档并防降级安全安装到真机
cd ..
bash launcher/release-tools.sh archive-release launcher/U39-Containers.apk releases/1.2
bash launcher/release-tools.sh safe-install launcher/U39-Containers.apk
```

---

## 实机验证基线（v1.2）

- **设备**：优学派 U39（P738 / MT8788 / `1920×1200` 横屏 / Android 11 / Linux 4.4.146 / SELinux `Enforcing`）
- **冷启动耗时**：`786ms`
- **纯净启动 Linux（4 核 / 768 MiB / `u39_nocompose=1`）**：约 `18–20s` 就绪（`U39:DOCKER` → `U39:PTY` → `U39:READY`）
- **实机内核参数核验**：`libuml-4k.so mem=768M ncpus=4 ... u39_proj=u3972a2b9cdaf43 u39_nocompose=1`
- **Compose 隔离部署与停止**：`部署 up -d` 后 2s 内 `http://127.0.0.1:39488/` 返回 `HTTP/1.1 200 OK`（Nginx `1.31.11`）；`停止 stop` 仅停容器不删卷
- **正常关机**：`3–14s` 退出并记录 `U39:STOPPING` → `U39:CLEAN`，零残留进程，零崩溃

更多历史验证详情请参阅 [`进度.md`](进度.md) 与 [`使用说明.md`](使用说明.md)。

---

## 致谢与上游组件

- ARM64 UML 内核上游：[zalexdev/linux-um-arm64](https://github.com/zalexdev/linux-um-arm64/tree/32e5e10b81d8882bdaf77b71e4106a941840c750)
- 4K UML 内核、stub、网络组件与 Alpine 运行时打包参考：[ExTV/Podroid v1.3.0](https://github.com/ExTV/Podroid/releases/tag/v1.3.0)

## 开源协议

本项目原创代码与文档基于 [MIT License](LICENSE) 开源；第三方运行时组件各自遵循其原始开源协议。
