# 优学派 U39 ARM64 容器兼容性实测矩阵（v5.9）

- 实测设备：优学派 U39 / P738（MediaTek ARM64 八核 `MT8183`，4 GB RAM，128 GB UFS，Android 11 GSI，`SELinux Enforcing`）
- 客体环境：ARM64 UML（4 核 / 1024 MiB，`995.2 MiB` 可用内存），Docker + Podman（实测 `podman version 5.8.9`）
- 实测日期：2026-12-24
- 诚实声明：仅对真机实际运行并抓包验证的项目标记 `PASS`；其余目录中收录但未在本轮真机拉取启动的项目明确标记 `NOT TESTED`。

## 真机兼容性实测表

| 项目 / 镜像 | 来源 | 架构 | 镜像体积 | 实测内存 / CPU | 兼容评级 | 实测状态 | 证据与备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Nginx Alpine** (`nginx:alpine`) | Docker Hub | `linux/arm64` | `102 MB` | `6.266 MiB` / `0.00%` | 完全兼容 | `PASS` | `u39-arcade` 长期运行（`LAN :39488 -> HTTP/1.0 200 OK 4210 B`）；隔离测试容器 `u39_v59_iso_web` 实测 `HTTP/1.1 200 OK`，测后已清理 |
| **Memos** (`neosmemo/memos:stable`) | Docker Hub / GitHub | `linux/arm64` | `126 MB` | `19.43 MiB` / `0.00%` | 完全兼容 | `PASS` | `u39-memos` 实测持续运行，`LAN :39500 -> HTTP/1.1 200 OK 38541 B` |
| **BusyBox** (`busybox:1.37.0`) | Docker Hub | `linux/arm64` | `6.14 MB` | — | 完全兼容 | `PASS` | 2026-12-24 13:35 隔离容器 `u39_v601_iso_bb` 实测 `uname -m` 返回 `aarch64` 且 `BUSY_ISO=OK`（`--rm` 自动清理） |
| **Magpie** (`ghcr.io/yetone/magpie:edge`) | GHCR | `linux/arm64` | `578 MB` | — | 有条件兼容 | `PARTIAL` | 镜像已拉取（历史退出态 `flamboyant_yalow`），体积较大，建议 1024 MiB 档位运行 |
| **File Browser** (`filebrowser/filebrowser`) | Docker Hub / GitHub | `linux/arm64` | — | — | 理论兼容（未实测） | `NOT TESTED` | 已收录于精选 ARM64 目录与 9 维评估模型，本轮未在真机额外拉取 |
| **Homepage** (`ghcr.io/gethomepage/homepage`) | GHCR | `linux/arm64` | — | — | 理论兼容/需额外配置（未实测） | `NOT TESTED` | 如挂载 `docker.sock` 需注意 Podman 兼容 socket 提示 |
| **Uptime Kuma** (`louislam/uptime-kuma`) | Docker Hub / GitHub | `linux/arm64` | — | — | 理论兼容/需额外配置（未实测） | `NOT TESTED` | 预估内存 ~256 MiB，建议均衡或高性能档位 |
| **FreshRSS / Vaultwarden / Redis / PostgreSQL** | Docker Hub / GHCR | `linux/arm64` | — | — | 理论兼容/需额外配置（未实测） | `NOT TESTED` | 含数据库服务在部署向导与更新确认中触发高风险备份提醒 |

## 运行时兼容性说明（Docker vs Podman）

- **Docker**：U39 UML 内主力容器运行时，支持 Compose 多服务编排、命名卷 4 状态检查与隔离网络。
- **Podman**：实测 UML 内已预置 `podman version 5.8.9`。`AppCompatibility.Report.podmanCompatibilityNote()` 会针对声明 `docker.sock`、`privileged` 或特殊设备的项目自动提示 Docker / Podman 差异，避免盲目迁移失败。
