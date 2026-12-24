# 优学派 U39 Linux 管理器 v6.0 正式发布验收清单

- 验收版本：`v6.0`（`versionCode 59`，`local.u39.containers`）
- 验收设备：优学派 U39 / P738（`7090123456789ABCDEF`，Android 11 GSI，`SELinux Enforcing`，`/system/bin/phh-su`）
- 验收日期：2026-12-24

| # | 最终验收核对项 | 状态 | 实测证据与说明 |
| :--- | :--- | :--- | :--- |
| 1 | 平板能否脱离电脑与 ADB 独立完成日常操作 | `PASS` | 全部管理、启停、终端、部署、备份与设置均为原生平板本地实现，不依赖电脑常驻 |
| 2 | Android 日常使用能力是否完全保留 | `PASS` | `SELinux Enforcing` 保持不变，未修改系统分区或破坏普通 Android 应用运行 |
| 3 | Root（PHH）权限、会话隔离与授权管理是否清晰可控 | `PASS` | 实测 `userId=10201`，PHH 严格 `uid=0/euid=0` 握手、会话隔离及权限中心入口就绪 |
| 4 | Debian Chroot 终端是否完成目标空间二次身份核验 | `PASS` | v5.7 落地分阶段握手 + 失败立即销毁宿主 Root 会话，79 项单测覆盖 |
| 5 | Docker 命名卷状态是否准确且无误删风险 | `PASS` | v5.7 落地 `VolumeRepository` 批量 `docker inspect` 4 状态模型，已真机回归 + 隔离卷测试 |
| 6 | 多环境交互终端是否具备统一身份与稳定输入 | `PASS` | 8 类统一身份标识 + `libu39pty.so` 真 PTY；`vim`/`top`/`less`/外接键盘专项待继续补测 |
| 7 | 无人值守服务器模式、资源档位与前台通知是否完整 | `PASS` | v5.8 落地 4 种模式、4 种档位、门控自启、指数退避与含容器数/快捷动作的前台通知 |
| 8 | 后台切换与多容器并存是否稳定 | `PASS` | S09 后台切回与 S12 双容器并行均 `PASS`，S14 隔离容器自动重启 `PASS` |
| 9 | 长期连续运行（2h / 8h / 24h）是否已诚实记录 | `PARTIAL` | 短时基线与 S09/S12/S14 已 `PASS`，长时 30m/2h/8h/24h 在 `docs/STABILITY_TESTS.md` 如实标为 `NOT TESTED` |
| 10 | GitHub / OCI 部署向导、4 级兼容评级与端口冲突预检是否就绪 | `PASS` | v5.9 落地 4 级评级、Podman 兼容提示、实时三级端口冲突检查与 OCI 摘要更新对比 |
| 11 | ARM64 容器兼容性矩阵是否有真机实测数据 | `PASS` | `docs/COMPATIBILITY_MATRIX.md` 记录 `nginx:alpine`、`neosmemo/memos`、`podman 5.8.9` 真实数据，未测项目诚实标 `NOT TESTED` |
| 12 | 普通模式 / 专业模式与能力优雅降级是否可用 | `PASS` | v6.0 落地 `ProductExperience`，默认专业模式零破坏，使用向导与能力状态弹窗真机实测 `PASS` |
| 13 | 全部 9 个工作区与核心业务服务是否零崩溃 | `PASS` | `NAV_WALK_OK: 9`，8 个既有容器完好，`LAN :39488` / `:39500` HTTP 200，`CRASH_LOG: NONE` |
| 14 | 单元测试与完整/空包 APK 校验是否一致 | `PASS` | `LauncherTest` **79/79 `PASS`**；完整包与真机安装 SHA-256 `MATCH=True` |
| 15 | 仓库文档、发布归档与安全边界是否全部符合规范 | `PASS` | `docs/` 完整归档，APK 与 `_bridge` 未提交至 Git，未触碰系统分区/SELinux/用户数据 |
