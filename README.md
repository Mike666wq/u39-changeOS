# U39 Linux (`u39-changeOS`)

> **平台**：Android 11+ (API 30) ARM64 · **安全基线**：非 Root 运行 UML / `SELinux Enforcing` · **下载与版本记录**：[GitHub Releases](https://github.com/Mike666wq/u39-changeOS/releases) · **协议**：[MIT License](LICENSE)

在保持 **SELinux Enforcing** 的旧款 ARM64 Android 平板（实机验证：优学派 U39 / P738，MT8788，Android 11 / Linux 4.4.146）上，基于 **User-Mode Linux（ARM64 UML, SECCOMP 模式）**、原生真 PTY 引擎与可选 PHH Root / Debian 13 Chroot，构建集**本机 Linux 虚拟机、容器编排、多主机 SSH 集群、自由悬浮 AI 运维助手、零 DNS 污染透明回家网关与远程无线 ADB**于一体的移动运维控制台。

---

## 核心能力

### 1. 本机 ARM64 Linux 虚拟机与容器工作台
- **独立 UML 虚拟机电源与资源调配**：默认纯净启动 ARM64 Linux（约 18–22s 就绪），支持按需调节 CPU（`1 / 2 / 4 核`）、内存（`512 / 768 / 1024 MiB`）与开机自启；提供前台保活通知、60s 无人值守看门狗与 Webhook 告警推送。
- **Docker / Podman 双引擎与 Compose 编排**：统一运行时抽象、单容器 CPU/内存硬限额、Compose 多项目严格隔离、`[compose.yml | .env]` 联排编辑与版本回退。
- **开源应用发现、模板生态与 AI 沙箱**：内置 **17 套** ARM64 自托管服务模板（Vaultwarden、Syncthing、Navidrome、Gitea、Cloudflare Tunnel、code-server 等）与 **9 款**非特权 AI Agent 隔离工作区；纯 Java OCI Registry v2 客户端执行 9 维 ARM64 兼容性探测。
- **存储隔离、安全扩容与加密备份**：支持多实例独占数据盘（`2–16 GiB` 离线 `e2fsprogs` 安全扩容 + 撤销副本）、Finder 化 `/persist` 文件管理器（64 KiB 编辑护栏与防 Zip-Slip）、流式分块 AES-256-GCM 加密备份（`.u39enc v2`）及原生局域网访问二维码。

### 2. 多主机 SSH 集群控制台与全景监控
- **原生 JSch SSH 引擎与硬件密钥库**：连接池复用、密码与私钥分离并经 `AndroidKeyStore` AES-256-GCM 加密保存；支持跳板机（ProxyJump）与备用地址自动故障转移。
- **ServerBox 级全景遥测**：本机 UML、内网与公网 Linux 节点一键切换，提供可交互的 CPU / 内存 / 存储 I/O / 网络 / 进程服务 / 温度传感器（含中文释义）实时监控。
- **分组可视化「新建终端」与真 PTY 引擎**：内置原生 `libu39pty.so`（`xterm-256color`、增量 UTF-8、目标锁定防串台大段粘贴、完整 `Ctrl+C` / `vi` / `top` / `less`）；新建终端按「本机 UML/容器 / Android 与 Debian 13 / 集群 SSH 节点」三大分组直观呈现。

### 3. 自由悬浮「小 A」集群运维助手（灵感源自 Alma）
- **自由浮窗交互**：全局浮标可拖拽磁吸，展开窗口支持标题栏自由拖动、右下角缩放、软键盘避让与坐标持久化，不遮挡任何工作区。
- **页面感知与安全门禁**：自动读取当前页面/节点上下文并执行敏感凭据脱敏；内置 `L0` 只读自动、`L1` 变更审批、`L2` 高危逐次确认三档审批门禁与审计日志，支持会话存档与运维剧本（Skills）。
- **多服务商管理与双地址自动路由**：支持添加/切换/删除多个 OpenAI 兼容服务商（独立模型列表与独立硬件加密 API Key），每个服务商可同时填写「主地址 / 局域网」与「在外 / 外网备用」双地址，随网络状态自动切换并实时显示生效路由。

### 4. 零 DNS 污染 EasyTier 回家透明网关 & 远程无线 ADB
- **EasyTier 2.6.4 + `VpnService` 透明回家网关**：内置官方 `libeasytier.so` 与 `libhev-socks5-tunnel.so`（`mapdns`），提供 **整机透明 VPN（推荐） / 仅本地代理 / SSH 跳板兜底** 三种模式；通过 Java `InetAddress` 预解析、`--bind-device false` 兼容旧内核，支持每设备持久化 `--machine-id`、`/24` 网段一致性警告与保存后自动重启。配套服务端配置见 [LAN-agent](https://github.com/Mike666wq/LAN-agent)。
- **生态联动**：在外模式下小 A 与远端 SSH 自动经回家网关接入家中服务与节点（EasyTier 虚拟 IP 直走本地 SOCKS5 `:10808`），强制 `Connection: close` 避免切网后连接重置。
- **远程无线 ADB 反向隧道**：实时探测本机 `adbd :5555` 与局域网 IP，支持可选 Root 启停 `:5555` 并一键建立**仅绑定远端 `127.0.0.1`** 的加密 SSH 反向隧道（`-R`），一键复制电脑端连接命令。

---

## 架构总览

```mermaid
flowchart LR
  subgraph Host["Android 11 宿主 (SELinux Enforcing)"]
    UI["UiKit v2 工作台<br/>控制台 · 集群 · 计算 · 终端 · 存储网络 · 设置"]
    XA["悬浮「小 A」助手<br/>多服务商 · 双地址路由 · L0/L1/L2 门禁"]
    SSH["NativeSshManager (JSch)<br/>集群终端 · 跳板机 · 无线 ADB -R 隧道"]
    HGW["回家网关 (EasyTier 2.6.4)<br/>VpnService + mapdns · :7897 / :8080 / :10808"]
    SVC["GuestService (前台服务)<br/>看门狗 · 备份 · 扩容 · 端口转发"]
    RTR["librouter.so + QEMU Slirp<br/>127.0.0.1:39488 → 18080 / :39489 → 18089"]
    UI <--> SVC
    UI <--> XA
    UI <--> SSH
    UI <--> HGW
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
  HGW -. "P2P / 中转" .-> Home["家中 Mint 网关 (Mihomo + LAN)"]
  SSH -. "加密隧道" .-> Remote["纳管 Linux 节点 / 公网中转"]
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
│   │       ├── MainActivity.java           # 5/6 工作区主壳体与横竖屏自适应
│   │       ├── ThemePalette.java / UiKit.java / VectorIcon.java / InspectorDrawer.java
│   │       ├── OverviewUi.java / ComputeHubUi.java / InfraHubUi.java / SettingsHubUi.java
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
│   ├── tests/                      # 28 套宿主 JVM 回归测试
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
# 运行全部 28 套宿主 JVM 回归测试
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
- **安全边界**：UML 与端口转发默认仅监听 `127.0.0.1`（局域网暴露需显式开启）；SSH 凭据、API Key 与 EasyTier `network_secret` 全部通过 `AndroidKeyStore` AES-256-GCM 硬件加密存储；远程无线 ADB 反向隧道默认仅绑定远端 `127.0.0.1`。

---

## 许可

本项目源码与文档采用 [MIT License](LICENSE)。内置或引用的第三方上游组件（EasyTier、hev-socks5-tunnel、JSch、QEMU、e2fsprogs 等）按各自开源协议使用。
