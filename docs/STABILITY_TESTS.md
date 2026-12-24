# 优学派 U39 Linux 管理器 — 稳定性与无人值守测试报告（v6.3）

- 测试设备：优学派 U39 / P738（MediaTek ARM64 八核 `MT8183` / `mt8788`，4 GB RAM，128 GB UFS，Android 11 LineageOS 18.1 Google GSI，内核 `4.4.146`，`SELinux Enforcing`）
- 应用版本：`v6.3`（`versionCode 64`，`local.u39.containers`，`userId=10201`）
- 记录日期：2026-12-24
- 诚实声明：下表严格区分“本次已实际执行的真机实测（`PASS` / `PARTIAL`）”与“需要数小时连续驻留、物理重启或物理断网而尚未执行的项目（`NOT TESTED`）”。绝不将短时运行外推为 2 小时 / 8 小时 / 24 小时稳定。

## 稳定性与故障恢复矩阵（S01–S18）

| 编号 | 测试场景 | 状态 | 实测时间 / 证据与说明 |
| :--- | :--- | :--- | :--- |
| S01 | Android 正常使用下运行 30 分钟 | `NOT TESTED` | 需连续 30 分钟真机驻留观测，本轮未做时间外推 |
| S02 | 息屏待机运行 2 小时 | `NOT TESTED` | 需开启 WakeLock / 电池优化白名单后连续息屏 2 小时实测 |
| S03 | 插电连续运行 8 小时 | `NOT TESTED` | 需 8 小时连续插电观测温度、内存与端口可达性 |
| S04 | 插电连续运行 24 小时 | `NOT TESTED` | 需 24 小时跨日观测与日志采集 |
| S05 | 仅运行 Debian Chroot | `NOT TESTED` | 需独立验证仅启动 Debian Chroot 时的长期驻留 |
| S06 | 仅运行 UML + Docker | `PARTIAL` | v6.3 实测（`req_520`）：冷启动 `28.7s` 就绪，宿主可用内存 `1439–1498 MB`、客体可用内存 `850–873 MB`、电池 `26.0°C`；洁净停机 `5s`（`WAKELOCK_RESIDUAL=False`），重启 `19s` 就绪后 `:39488` / `:39500` 自动恢复 HTTP 200；长时驻留未测 |
| S07 | 同时运行 Debian Chroot 与 UML | `NOT TESTED` | 4 GB RAM 双环境并发长时压力测试尚未执行 |
| S08 | 切换多个 Android 应用 | `NOT TESTED` | 需在多款大型 Android 应用前台切换下观测 LMK 回收行为 |
| S09 | 应用退到后台再回到前台 | `PASS` | v5.8 实测 `KEYCODE_HOME` 切后台 3s 后：`S09_UML_ALIVE_IN_BG=True`，后台期间 `LAN :39488 -> HTTP 200`，恢复前台零崩溃 |
| S10 | 切换 Wi-Fi / 断网重连 | `NOT TESTED` | 需物理断网/切换 SSID 实测端口转发与容器网络恢复 |
| S11 | 重启平板后验证恢复 | `NOT TESTED` | `BootReceiver` 已接入 `ServerPolicy.evaluateBootGate` 与 `ACTION_USER_UNLOCKED` 并通过单元测试，物理重启真机实测待安排 |
| S12 | 多容器同时运行与重启自动恢复 | `PASS` | v6.3 实测（`req_520`）：8 个既有容器完整保留，`u39-arcade` 与 `u39-memos` 双容器并行运行；修复 `runtime/service.sh` 关机保留 `unless-stopped` 语义后，洁净关机并重启 UML，`:39488` (`3974 B`) 与 `:39500` (`38304 B`) 均自动恢复返回 HTTP 200 |
| S13 | 大文件读写 / 解压 / 编译 | `NOT TESTED` | 需在隔离测试目录执行大体积 IO 与编译压测 |
| S14 | 容器崩溃后自动重启 | `PASS` | v5.8 实测隔离容器 `u39_v58_iso_svc`（`--restart on-failure:2`）崩溃后自动拉起（`RestartCount=1|Status=running`）并彻底清理 |
| S15 | 异常断电或强制结束服务后恢复 | `NOT TESTED` | `RecoveryManager` 指数退避与 `UnattendedWatchdog` 心跳 3 次失联告警已通过单元测试，真实 `kill -9` 演练待安排 |
| S16 | 权限被撤销后状态更新 | `NOT TESTED` | 待在 PHH Superuser 中撤销授权后做端到端复测 |
| S17 | 低内存压力下的表现 | `NOT TESTED` | `UnattendedWatchdog` 4 GB RAM 三级压力策略已通过单测，真机主动触发 Android LMK 压测待安排 |
| S18 | 长时间终端会话稳定性 | `NOT TESTED` | v6.1 已通过全套交互 PTY 短时实测，长时间挂机与息屏重连待安排 |

## v6.3 无人值守看门狗与加密备份演练摘要

- **后台 PTY 心跳看门狗**：`GuestService` 在 UML 就绪后按 60 秒周期检查客体状态并更新前台通知栏，连续 3 次失联触发异常通知；停机与销毁路径完整释放定时器与 WakeLock（真机实测 `STOPPED_CLEAN=True WAKELOCK_RESIDUAL=False`）。
- **流式加密备份往返演练**：`UnattendedWatchdog.verifyEncryptedBackupRoundTrip()` 在隔离临时文件上验证 `.u39enc v2` 加密 → 解密 → SHA-256 一致性 → 错误口令拒绝 → 字节篡改拒绝（`V63RegressionTest` 全量 `PASS`）。
