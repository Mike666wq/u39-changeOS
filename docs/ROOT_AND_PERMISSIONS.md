# Root 权限与 Debian 终端身份核验（当前基线：v5.7）

## 1. 宿主 Root 现状与边界

- 设备环境：优学派 U39 / P738，Android 11 LineageOS 18.1 GSI，SELinux `Enforcing`。
- 当前 Root 后端：`/system/bin/phh-su`（`init.svc.sudaemon=running`），配套授权管理器 `me.phh.superuser` 1.0.3.3。
- 严格安全边界：
  - 不替换系统 `su`，不关闭 SELinux，不篡改 PHH `su.sqlite`。
  - 不伪造第三方应用授权列表；需管理其他应用授权时引导打开 PHH Superuser。
  - 普通 UML Linux 与 Docker 容器默认在非 Root 应用 UID（`10201`）下运行，不强依赖宿主 Root。

## 2. Debian 终端分阶段身份核验（v5.7）

`LocalShellSession` 对 `DEBIAN_CHROOT` 会话执行严格分阶段握手，并在终端顶部实时显示阶段：

`IDLE` → `REQUESTING_ROOT` → `VERIFYING_ANDROID_ROOT` → `CHECKING_DEBIAN` → `ENTERING_DEBIAN` → `VERIFYING_DEBIAN` → `CONNECTED`（任一阶段失败立即转 `FAILED`）

1. **宿主 Root 核验**：同会话内验证 `uid=0` 且 `euid=0`。
2. **Debian 状态预检**：通过 `/data/local/u39ctl status deb13` 确认处于 `RUNNING`；若缺失 `u39ctl` 或未运行，拒绝裸 `chroot` 并立即中止。
3. **进入并空间内二次核验**：执行 `exec /system/bin/sh /data/local/u39ctl run deb13` 后，在同一活会话内校验随机 Nonce 标记、`/etc/os-release`（`ID=debian`）或 `/etc/debian_version`、`id` 输出，以及 `/system/build.prop` **不存在**（防止悄悄停留在 Android Root Shell）。
4. **失败强制清理**：任一核验失败或超时立即销毁子进程，不执行用户初始化命令，不伪装为 `CONNECTED`。

## 3. 统一终端身份标识

终端顶部状态栏统一显示：`Android 普通`、`Android Root`、`Debian Root`、`Debian 普通用户`、`UML Linux`、`Docker 容器`、`Podman 容器`、`SSH 远程会话`。
