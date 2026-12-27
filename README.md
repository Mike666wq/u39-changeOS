# U39 Linux (`u39-changeOS`)

> **当前版本**：`v11.8.1` (`versionCode 120`) · **平台**：Android 11+ (API 30) ARM64 · **安全基线**：非 Root 运行 UML / `SELinux Enforcing` · **下载与版本记录**：[GitHub Releases](https://github.com/Mike666wq/u39-changeOS/releases) · **协议**：[MIT License](LICENSE)

在保持 **SELinux Enforcing** 的旧款 ARM64 Android 平板（实机验证：优学派 U39 / P738，MT8788，Android 11 / Linux 4.4.146）上，基于 **User-Mode Linux（ARM64 UML, SECCOMP 模式）**、原生真 PTY 引擎与可选 PHH Root / Debian 13 Chroot，构建集 **8 大工作区（控制台、服务器集群、测试场、知识笔记、计算与容器、终端、存储与网络、系统设置）**、**自适应可收缩侧边栏（`212dp ↔ 56dp` 图标导轨）**、**自由悬浮「小 A」Streamable HTTP MCP 运维助手**、**零 DNS 污染透明回家网关**与**远程无线 ADB**于一体的移动运维控制台。

---

## 核心能力

### 1. 本机 ARM64 Linux 虚拟机与容器工作台
- **独立 UML 虚拟机电源与资源调配**：默认纯净启动 ARM64 Linux（约 18–22s 就绪），支持按需调节 CPU（`1 / 2 / 4 核`）、内存（`512 / 768 / 1024 MiB`）与开机自启；提供前台保活通知、60s 无人值守看门狗与 Webhook 告警推送。
- **Docker / Podman 双引擎与 Compose 编排**：统一运行时抽象、单容器 CPU/内存硬限额、Compose 多项目严格隔离、`[compose.yml | .env]` 联排编辑与版本回退。
- **开源应用发现、模板生态与 AI 沙箱**：内置 **17 套** ARM64 自托管服务模板（Vaultwarden、Syncthing、Navidrome、Gitea、Cloudflare Tunnel、code-server 等）与 **9 款**非特权 AI Agent 隔离工作区；纯 Java OCI Registry v2 客户端执行 9 维 ARM64 兼容性探测。
- **存储隔离、安全扩容与加密备份**：支持多实例独占数据盘（`2–16 GiB` 离线 `e2fsprogs` 安全扩容 + 撤销副本）、Finder 化 `/persist` 文件管理器（64 KiB 编辑护栏与防 Zip-Slip）、流式分块 AES-256-GCM 加密备份（`.u39enc v2`）及原生局域网访问二维码。

### 2. 多主机 SSH 集群控制台与全景监控
- **原生 JSch SSH 引擎与硬件密钥库**：连接池复用、密码与私钥分离并经 `AndroidKeyStore` AES-256-GCM 加密保存；支持跳板机（ProxyJump）与备用地址自动故障转移。
- **全维度全景遥测**：本机 UML、内网与公网 Linux 节点一键切换，提供可交互的 CPU / 内存 / 存储 I/O / 网络 / 进程服务 / 温度传感器（含中文释义）实时监控，并在 `SELinux Enforcing` 设备上缓存无权限探测以消除重复 `avc: denied` 日志刷屏。
- **自适应可收缩侧边栏与真 PTY 终端**：横屏平板支持侧边栏 `212dp ↔ 56dp` 图标导轨一键收缩（含迷你电源指示点与长按提示）；内置原生 `libu39pty.so`（`xterm-256color`、增量 UTF-8、目标锁定防串台大段粘贴、独立守护线程非中断会话清理），新建终端按「本机 UML/容器 / Android 与 Debian 13 / 集群 SSH 节点」三大分组直观呈现。

### 3. 测试场 (Lab)：K8s / KVM / VMPal / 迷你 Ansible / 大屏看板
- **隔离测试场存储**：独立 `lab_environments.tsv` 与 `lab_hosts.tsv`（彻底隔离于生产集群），支持 K8s / K3s / 纯 Linux 场景、IP 段与 `/etc/hosts` 批量导入及跳板机直连，删除测试场时同步清理关联节点密码凭据与全部运行时缓存。
- **Kubernetes 全景看板与 Hypervisor 管控**：一站式巡检 Nodes / Pods / Deployments / Services / Events（Pod 详情抽屉支持日志/Describe/YAML/Exec/重启）；集成 Ubuntu KVM/`virsh` 与 Mac `VMPal` VM 发现、电源与快照控制。
- **按角色批量并发执行（迷你 Ansible）与大屏看板**：支持按节点角色筛选、1..6 有界线程池并发执行（经 `OpsApprovalGate` 审批门禁护航、10s 静默刷新不打断用户输入）及横屏高对比 Wallboard 大屏看板。

### 4. 在线「知识笔记 (Notes)」与「小 A」Streamable HTTP MCP 运维助手
- **0 MB 膨胀在线知识笔记**：Android 原生 `WebView` 懒加载直连 OpenWebUI `/notes`（零 `@JavascriptInterface`），支持默认全宽沉浸、顶部居中半透明悬浮还原胶囊（避开左上角菜单与右下角小 A）、原生滚动自动收起顶栏、文件/图片上传（`onShowFileChooser`）、`CookieManager.flush()` 持久化以及内置 `MCP 速览` 抽屉。
- **自由悬浮「小 A」与 MCP 客户端**：全局浮标可拖拽磁吸，展开窗口支持自由拖动、缩放与软键盘避让；内置通用 **Streamable HTTP MCP 客户端**（支持 `initialize` / `tools/list` / `tools/call`、JSON & SSE、LAN/Away 双地址路由、AndroidKeyStore 加密 Bearer Token 与 L0/L1/L2 审批门禁），同时支持多 OpenAI 兼容服务商与双地址自动切换。

### 5. 零 DNS 污染 EasyTier 回家透明网关 & 远程无线 ADB
- **EasyTier 2.6.4 + `VpnService` 透明回家网关**：内置官方 `libeasytier.so` 与 `libhev-socks5-tunnel.so`（`mapdns`），提供 **整机透明 VPN（推荐） / 仅本地代理 / SSH 跳板兜底** 三种模式；通过 Java `InetAddress` 预解析、`--bind-device false` 兼容旧内核，支持每设备持久化 `--machine-id`、`/24` 网段一致性警告与保存后自动重启。配套服务端配置见 [LAN-agent](https://github.com/Mike666wq/LAN-agent)。
- **生态联动**：在外模式下小 A、MCP、知识笔记与远端 SSH 自动经回家网关接入家中服务与节点（EasyTier 虚拟 IP 直走本地 SOCKS5 `:10808`），强制 `Connection: close` 避免切网后连接重置。
- **远程无线 ADB 反向隧道**：实时探测本机 `adbd :5555` 与局域网 IP，支持可选 Root 启停 `:5555` 并一键建立**仅绑定远端 `127.0.0.1`** 的加密 SSH 反向隧道（`-R`），一键复制电脑端连接命令。

---

## 架构总览

```mermaid
flowchart LR
  subgraph Host["Android 11 宿主 (SELinux Enforcing)"]
    UI["UiKit v2 · 8 大工作区 + 可收缩侧边栏 (212dp↔56dp)<br/>控制台 · 集群 · 测试场 · 知识笔记 · 计算 · 终端 · 存储网络 · 设置"]
    XA["悬浮「小 A」助手 + Streamable HTTP MCP 客户端<br/>多服务商 · 双地址路由 · L0/L1/L2 门禁"]
    LAB["测试场引擎 (LabHubUi)<br/>K8s 看板 · KVM/VMPal · 迷你 Ansible · 大屏看板"]
    NOTES["知识笔记 (NotesWebUi)<br/>懒加载 WebView · 沉浸全屏 · 文件上传 · MCP 速览"]
    SSH["NativeSshManager (JSch)<br/>集群终端 · 跳板机 · 无线 ADB -R 隧道"]
    HGW["回家网关 (EasyTier 2.6.4)<br/>VpnService + mapdns · :7897 / :8080 / :10808"]
    SVC["GuestService (前台服务)<br/>看门狗 · 备份 · 扩容 · 端口转发"]
    RTR["librouter.so + QEMU Slirp<br/>127.0.0.1:39488 → 18080 / :39489 → 18089"]
    UI <--> SVC
    UI <--> XA
    UI <--> LAB
    UI <--> NOTES
    UI <--> SSH
    UI <--> HGW
    LAB --> SSH
    SVC --> RTR
  end

  subgraph Guest["ARM64 UML 虚拟机 (非 Root · SECCOMP)"]
    INIT["init.sh / service.sh (Alpine)"]
    DOCKER["dockerd / podman + compose"]
    PTY["u39pty (:18089 · 128-bit token)"]
    DISK["ubd0: 2–16 GiB ext4 (/persist)"]
    INIT --> DOCKER
    INIT --> PTY
    DOCKER --- DISK
  end

  RTR <== "vec0 socketpair" ==> Guest
  HGW -. "P2P / 中转" .-> Home["家中 Mint 网关 (Mihomo + OpenWebUI + MCP)"]
  SSH -. "加密隧道" .-> Remote["纳管 Linux / K8s / KVM / VMPal 节点"]
```

---

## 下载、安装与版本记录

所有编译好的安装包（APK）、校验文件（`SHA256SUMS.txt`）与各版本更新说明统一发布于 **[GitHub Releases](https://github.com/Mike666wq/u39-changeOS/releases)**：

- `U39-Containers-<version>-arm64.apk`：完整版（含 UML 虚拟机、离线 `e2fsprogs`、EasyTier 2.6.4 与 `hev-socks5-tunnel` 原生库）。
- `U39-Containers-<version>-empty.apk`：空壳构建验证包（不含大体积运行时二进制）。

```bash
# 校验下载完整性
sha256sum -c SHA256SUMS.txt

# 无损覆盖安装/升级（保留所有实例数据与 AndroidKeyStore 加密凭据）
adb install -r U39-Containers-<version>-arm64.apk
```

> 历史早期开发过程与验收流水保留在 [进度.md](进度.md)、[实机验证.md](实机验证.md) 和 [使用说明.md](使用说明.md)，模块边界说明见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

---

## 仓库目录结构

```text
.
├── launcher/                       # Android 客户端源码（纯 Android SDK + JSch）
│   ├── app/src/main/
│   │   ├── AndroidManifest.xml
│   │   └── java/local/u39/containers/
│   │       ├── MainActivity.java           # 8 工作区主壳体、可收缩侧边栏与横竖屏自适应
│   │       ├── ShellChromePolicy.java / ThemePalette.java / UiKit.java / VectorIcon.java / InspectorDrawer.java
│   │       ├── OverviewUi.java / ComputeHubUi.java / InfraHubUi.java / SettingsHubUi.java
│   │       ├── LabHubUi.java / LabStore.java / K8sProbeEngine.java / LabHypervisorEngine.java / LabBatchExecEngine.java
│   │       ├── NotesWebUi.java / McpServerStore.java / McpClient.java
│   │       ├── GuestService.java / GuestFiles.java / GuestProtocol.java / RecoveryManager.java
│   │       ├── DockerClient.java / ContainerRuntime.java / ComposeEnvStore.java / FileGuard.java
│   │       ├── BackupManager.java / BackupEncryption.java / DiskExpander.java / PortForwardStore.java
│   │       ├── InstanceStore.java / DistroStore.java / TemplateCatalog.java / DevWorkspaceCatalog.java
│   │       ├── TerminalTabsUi.java / TerminalSessionManager.java / TerminalView.java / PtyClient.java
│   │       ├── NativeSshManager.java / SshCredentialVault.java / SshTunnelStore.java / ClusterNodeState.java
│   │       ├── OpsAgentOverlay.java / OpsAgentEngine.java / OpsAgentConfigStore.java / OpsLlmClient.java
│   │       ├── HomeGatewayManager.java / HomeGatewayStore.java / HomeGatewayUi.java / HomeGatewayVpnService.java
│   │       └── RemoteAdbManager.java / RemoteAdbStore.java / RemoteAdbUi.java
│   │   └── java/hev/sockstun/TProxyService.java   # hev-socks5-tunnel JNI 封装
│   ├── tests/                      # 33 套宿主 JVM 回归测试
│   ├── release-tools.sh            # 版本校验、归档与防降级安全安装脚本
│   └── build-local.sh              # aapt2 + javac + d8 + zipalign + apksigner 构建脚本
├── runtime/                        # ARM64 UML init/service 脚本、u39pty.c 与 router 源码
├── docs/                           # 架构说明（docs/ARCHITECTURE.md）与辅助脚本
├── workflows/                      # 开发与验证工作流说明
├── .github/workflows/ci.yml        # GitHub Actions 自动编译与测试流水线
├── 使用说明.md / 实机验证.md / 进度.md
└── LICENSE                         # MIT License
```

---

## 本地构建与回归测试

> Git 仓库仅跟踪源码与文档，不提交大体积二进制（`bundle/` 与 `.apk`）。

### 1. 环境依赖
- JDK 17+ 与 Android SDK（`platforms/android-34`、`build-tools/34.0.0`）
- （可选，仅重编 `runtime/` 时需要）Python 3.11+ 与 Zig 0.13.0

### 2. 准备 `bundle/` 运行时文件
- `bundle/lib/`：`libu39pty.so`、`librouter.so`、`libuml-4k.so`、`libumlstub-4k.so`、`libqemu-system-aarch64.so`、`libslirp.so`、`libe2fsck.so`、`libresize2fs.so`、`libblkid.so`、`libuuid.so`、`libandroid-posix-semaphore.so`、`libeasytier.so`、`libeasytiercli.so`、`libhev-socks5-tunnel.so`
- `bundle/assets/`：`check.gz`、`system.sq`、`nginx.tar`

### 3. 运行全量回归测试与打包

```bash
# 运行全部 33 套宿主 JVM 回归测试
cd launcher
ANDROID_JAR="$HOME/Library/Android/sdk/platforms/android-34/android.jar"
LIBS_CP="$(echo libs/*.jar | tr ' ' ':')"
TMP_CLS="$(mktemp -d)"
javac -encoding UTF-8 --release 8 -classpath "$ANDROID_JAR:$LIBS_CP" -d "$TMP_CLS" \
  app/src/main/java/local/u39/containers/*.java \
  app/src/main/java/hev/sockstun/*.java \
  tests/*.java
for tf in tests/*.java; do
  java -ea -cp "$TMP_CLS:$ANDROID_JAR:$LIBS_CP" "local.u39.containers.$(basename "$tf" .java)"
done
rm -rf "$TMP_CLS"

# 构建完整版 APK（或加 --empty 仅构建空壳校验包）
# 如需覆盖安装已有设备，请传入匹配的签名证书环境变量
U39_KEYSTORE=/path/to/debug.keystore U39_KEYSTORE_PASS=pass:android bash ./build-local.sh
```

---

## 实机验证基线与安全说明

- **参考实机**：优学派 U39（P738 / MT8788 / `1920×1200` / Android 11 / Linux 4.4.146 / `SELinux Enforcing`）。
- **安全边界**：UML 与端口转发默认仅监听 `127.0.0.1`（局域网暴露需显式开启）；SSH 凭据、API Key、MCP Token 与 EasyTier `network_secret` 全部通过 `AndroidKeyStore` AES-256-GCM 硬件加密存储；远程无线 ADB 反向隧道默认仅绑定远端 `127.0.0.1`；知识笔记 WebView 严格保持零 `@JavascriptInterface`。

---

## 许可

本项目源码与文档采用 [MIT License](LICENSE)。内置或引用的第三方上游组件（EasyTier、hev-socks5-tunnel、JSch、QEMU、e2fsprogs 等）按各自开源协议使用。
