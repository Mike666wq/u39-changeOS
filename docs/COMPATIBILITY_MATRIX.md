# 优学派 U39 ARM64 容器兼容性实测矩阵（v7.0.0）

- 实测设备：优学派 U39 / P738（MediaTek ARM64 八核 `MT8183`，4 GB RAM，128 GB UFS，Android 11 GSI，`SELinux Enforcing`）
- 客体环境：ARM64 UML（`Linux 7.2.0-rc4 aarch64` / `Alpine Linux v3.24.2`，`995 MiB` 总内存），`Docker 29.9.3` + `Docker Compose v5.6.1` + `Podman 5.8.9`
- 实测日期：2026-12-24 / 2026-12-25
- 诚实声明：仅对真机实际拉取运行并抓包验证的项目标记 `PASS` / `FAIL`；其余目录中收录但未在本轮真机拉取启动的项目明确标记 `NOT TESTED`。

## 真机兼容性实测表

| 项目 / 镜像 | 来源 | 架构 | 镜像体积 | 实测内存 / CPU | 兼容评级 | 实测状态 | 证据与备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Nginx Alpine** (`nginx:alpine`) | Docker Hub | `linux/arm64` | `102 MB` | `6.078 MiB` / `0.00%` | 完全兼容 | `PASS` | `u39-arcade` 长期运行（`LAN :39500 -> HTTP 200 'U39 街机游戏厅 · Arcade Hub'`），冷重启 `21.4s` 自动恢复 |
| **Memos** (`neosmemo/memos:stable`) | Docker Hub / GitHub | `linux/arm64` | `126 MB` | `16.95 MiB` / `0.00%` | 完全兼容 | `PASS` | `u39-memos` 实测持续运行（`LAN :39488 -> HTTP 200 'Memos'`），冷重启 `21.4s` 自动恢复 |
| **BusyBox** (`busybox:1.37.0`) | Docker Hub | `linux/arm64` | `6.14 MB` | — | 完全兼容 | `PASS` | 隔离容器 `u39_v601_iso_bb` 实测 `uname -m` 返回 `aarch64` 且 `BUSY_ISO=OK`（`--rm` 自动清理） |
| **File Browser** (`filebrowser/filebrowser:latest`) | Docker Hub / GitHub | `linux/arm64` | `53.1 MB` | `13 MiB` | 完全兼容 | `PASS` | 2026-12-24 真机拉取启动（`-p 18095:80`），`127.0.0.1:18095/` 返回 `HTTP/1.1 200 OK`，测后已清理 |
| **Cloudflare Tunnel** (`cloudflare/cloudflared:latest`) | Docker Hub | `linux/arm64` | `106 MB` | — | 完全兼容 | `PASS` | 2026-12-24 真机拉取并运行 `--version`，返回 `cloudflared version 2026.12.2`（`rc=0`），测后已清理 |
| **Vaultwarden** (`vaultwarden/server:alpine`) | Docker Hub / GitHub | `linux/arm64` | `349 MB` | `10.29 MiB` / `0.00%` | 完全兼容（需挂卷） | `PASS` | 2026-12-25 真机实测：无挂载卷启动会触发 `No persistent volume!` 主动退出；挂载 `-v <dir>:/data` 后正常运行，`/alive` 返回 `HTTP/1.1 200 OK`（`server: Rocket`），测后已清理 |
| **Magpie** (`ghcr.io/yetone/magpie:edge`) | GHCR | `linux/arm64` | `578 MB` | — | 有条件兼容 | `PARTIAL` | 镜像已拉取（历史退出态 `flamboyant_yalow`），体积较大，建议 1024 MiB 档位运行 |
| **Homepage** (`ghcr.io/gethomepage/homepage`) | GHCR | `linux/arm64` | — | — | 理论兼容/需额外配置（未实测） | `NOT TESTED` | 如挂载 `docker.sock` 需注意 Podman 兼容 socket 提示 |
| **Uptime Kuma** (`louislam/uptime-kuma`) | Docker Hub / GitHub | `linux/arm64` | — | — | 理论兼容/需额外配置（未实测） | `NOT TESTED` | 预估内存 ~256 MiB，建议均衡或高性能档位 |
| **FreshRSS / Redis / PostgreSQL** | Docker Hub / GHCR | `linux/arm64` | — | — | 理论兼容/需额外配置（未实测） | `NOT TESTED` | 含数据库服务在部署向导与更新确认中触发高风险备份提醒 |

## 运行时兼容性说明（Docker vs Podman）

- **Docker**：U39 UML 内主力容器运行时（实测 `Docker 29.9.3` + `Compose v5.6.1`）。2026-12-25 真机实测双服务 Compose 栈（`web` + `probe`）跨容器内网 DNS 解析、只读卷挂载、端口映射及 5 容器并发（总客体内存仅用 `172/995 MiB`）全部通过。
- **Podman**：实测 UML 内已预置 `podman version 5.8.9`（`graphDriver=overlay` / `cgroup=v2` / `oci=crun` / `network=netavark`），2026-12-25 真机实测 `podman run --rm docker.io/library/busybox:1.37.0` 返回 `aarch64` 与 `PODMAN_RUN_OK`（`rc=0`）。`AppCompatibility.Report.podmanCompatibilityNote()` 会针对声明 `docker.sock`、`privileged` 或特殊设备的项目自动提示 Docker / Podman 差异，避免盲目迁移失败。
