# U39 Linux (`u39-changeOS`)

> **版本**：`v1.1` (`versionCode 11`) · **平台**：Android 11+ (API 30) ARM64 · **运行时**：ARM64 User-Mode Linux + Docker / Compose · **协议**：[MIT License](LICENSE)

在无需 Root、保持 **SELinux Enforcing** 的旧款 ARM64 Android 平板（实机验证：优学派 U39 / P738，MT8788，Android 11 / Linux 4.4.146）上，基于 **User-Mode Linux（ARM64 UML, SECCOMP 模式）** 运行独立完整的 Linux 虚拟机、交互式真 PTY 终端与 Docker / Compose 桌面级管理工作台。

---

## 核心特性（v1.1）

- **独立 Linux 虚拟机电源与可调资源**
  - 左下角总开关 **「启动 Linux / 关闭 Linux」** 仅控制底层 ARM64 UML 虚拟机电源，默认**纯净启动 Linux 与终端**（约 22s 就绪），不再强制拉起示例容器。
  - 在 **「设置 → Linux 虚拟机资源与启动（UML）」** 中可自由调节 **CPU（`1 / 2 / 4 核`）**、**内存（`512 / 768 / 1024 MiB`）** 及 **「开机自动部署默认 Compose 项目」** 开关，重启虚拟机即通过 `ncpus=` / `mem=` / `u39_nocompose=1` 内核参数生效。
- **参考 Docker Desktop / OrbStack 的横屏平板工作台**
  - 采用**左侧常驻导航栏 + 底部虚拟机电源栏 + 右侧独立工作区**布局，涵盖 6 个正交模块：
    - **容器**：状态表格、启停/重启/日志/`docker exec -it` 终端/详情挂载点浏览，以及支持端口、多行卷挂载、环境变量与实时 `docker run` 命令预览的 **「+ 运行容器」向导**。
    - **编排（Compose）**：左右分栏项目库与 `compose.yml` 实时编辑器，内置 3 套 ARM64 常用模板，支持保存、校验（`docker compose config -q`）、热部署（`up -d`）与停止（`down`）。
    - **镜像**：本地镜像管理（一键 **「▶ 运行」** 拉起创建向导、删除、清理悬空、离线 `.tar` 导入）+ 镜像商店（手动拉取、Docker Hub 搜索、ARM64 官方常用目录）。
    - **数据卷与持久目录**：`/persist` 持久化目录文件管理器（浏览、新建目录/文件、内联 UTF-8 编辑器、一键 **「▶ 用 Nginx 挂载此目录」**）+ Docker 命名卷管理。
    - **终端**：原生 `TerminalView` 真 PTY 登录 Shell（`xterm-256color`，支持 ANSI 色彩、`vi`、`docker exec -it`、快捷功能键与底部命令输入框）。
    - **设置**：UML 资源配置、网络代理（系统/手动/Clash 快捷填充 + 连通性自检）、Docker 镜像加速源与自检、2 GiB 数据盘快照与原子回滚、明暗主题与防截图开关。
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
│   │       ├── GuestService.java   # UML 虚拟机生命周期与前台服务
│   │       ├── GuestFiles.java     # 镜像/参数校验、2 GiB 快照与项目库
│   │       ├── GuestProtocol.java  # 客体事件协议解析
│   │       ├── PtyClient.java      # 本地回环真 PTY 客户端（令牌鉴权）
│   │       ├── TerminalView.java   # 原生 ANSI 终端渲染视图
│   │       ├── OfficialCatalog.java# ARM64 官方常用镜像目录
│   │       ├── StatusCheck.java    # 本机端口与健康检测
│   │       └── ThemePalette.java   # 明/暗双主题色板
│   ├── tests/LauncherTest.java     # 单元测试（协议、快照回滚、项目库）
│   └── build-local.sh              # aapt2 + javac + d8 + zipalign + apksigner 一键构建脚本
├── runtime/                        # ARM64 UML 客体启动脚本与原生组件源码
│   ├── init.sh                     # UML initrd 早期挂载与 switch_root
│   ├── service.sh                  # 客体网络、代理、dockerd、u39pty 与可选 Compose 启动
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
将以下 ARM64 UML 运行时文件放入 `bundle/`（来源见下方致谢）：
- `bundle/lib/`: `librouter.so`, `libuml-4k.so`, `libumlstub-4k.so`, `libqemu-system-aarch64.so`, `libslirp.so`
- `bundle/assets/`: `check.gz`, `system.sq`, `nginx.tar`

### 3. 编译 APK 与运行单元测试

```bash
# 运行单元测试（协议、快照原子回滚、项目库迁移）
mkdir -p /tmp/u39t
javac -encoding UTF-8 -d /tmp/u39t \
  launcher/app/src/main/java/local/u39/containers/GuestProtocol.java \
  launcher/app/src/main/java/local/u39/containers/GuestFiles.java \
  launcher/tests/LauncherTest.java
java -ea -cp /tmp/u39t local.u39.containers.LauncherTest

# 编译并签名完整安装包（仅验证空壳 APK 可加 --empty）
cd launcher
bash ./build-local.sh
```

---

## 实机验证基线（v1.1）

- **设备**：优学派 U39（P738 / MT8788 / `1920×1200` 横屏 / Android 11 / Linux 4.4.146 / SELinux `Enforcing`）
- **冷启动耗时**：`558ms`
- **纯净启动 Linux（4 核 / 768 MiB / `u39_nocompose=1`）**：约 `22s` 就绪（`U39:DOCKER` → `U39:PTY` → `U39:READY`）
- **实机内核参数核验**：`libuml-4k.so mem=768M ncpus=4 ... u39_nocompose=1`
- **正常关机**：`5s` 退出，零残留进程，零崩溃

更多历史验证详情请参阅 [`进度.md`](进度.md) 与 [`使用说明.md`](使用说明.md)。

---

## 致谢与上游组件

- ARM64 UML 内核上游：[zalexdev/linux-um-arm64](https://github.com/zalexdev/linux-um-arm64/tree/32e5e10b81d8882bdaf77b71e4106a941840c750)
- 4K UML 内核、stub、网络组件与 Alpine 运行时打包参考：[ExTV/Podroid v1.3.0](https://github.com/ExTV/Podroid/releases/tag/v1.3.0)

## 开源协议

本项目原创代码与文档基于 [MIT License](LICENSE) 开源；第三方运行时组件各自遵循其原始开源协议。
