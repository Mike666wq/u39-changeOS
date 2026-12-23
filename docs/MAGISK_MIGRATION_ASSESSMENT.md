# 优学派 U39（P738）Magisk 迁移可行性与风险评估（只读研究）

> **声明**：本文档为纯只读技术研究与迁移预案，**未对 U39 执行任何分区刷写、Boot/Recovery 修补或 Magisk 安装操作**。当前 U39 继续保持已验证的 PHH Root、SELinux `Enforcing` 与原厂分区基线。

## 1. 实机硬件与只读分区基线（2026-12-23 实测归档）

归档目录：`E:\U39\backups\device_partitions_20261223\`

| 项目 | 实测基线值 |
|---|---|
| 设备 / 平台 | 优学派 U39（P738），MediaTek ARM64 八核，4 GB RAM / 128 GB UFS |
| 系统与内核 | Android 11 LineageOS 18.1 GSI（`lineage_arm64_bgS`），原厂 Linux `4.4.146`，SELinux `Enforcing` |
| Bootloader | 已解锁 |
| 当前 Root | PHH Root（`/system/bin/phh-su`，`init.svc.sudaemon = running`，`uid=0(root)`） |
| `boot.img`（`/dev/block/sdc28`） | `33,554,432` B（32 MiB），SHA-256 `737f9a173281454eb840773c6fb16598393430b5096629528e91bd361dff628b`，**Boot Ramdisk = 0 字节** |
| `recovery.img`（`/dev/block/sdc2`） | `33,554,432` B（32 MiB），SHA-256 `0dab26a87bd39e6fd7f640f0c5e213d287a68e57e4a2794ca7beaae27cc6200f`，**独立 Recovery Ramdisk = 9,405,846 字节** |
| `dtbo.img`（`/dev/block/sdc30`） | `8,388,608` B（8 MiB），SHA-256 `a4589efd0af06054a6e8d431a576a4b4847be20819fcf9977d69204ab0a52e2f` |
| `gpt_sdc_head_1m.bin` | `1,048,576` B（1 MiB），SHA-256 `93489163674c911a8f95a4acb727921b209ab4da5c9a71506dbb89d6d5884f2c` |

## 2. 技术可行性结论

1. **禁止采用常规 `boot.img` 修补路径**：U39 原厂 `boot.img` 的 Ramdisk 长度为 `0` 字节（典型的 Android 9/10+ System-as-Root 无 Boot Ramdisk 结构），直接对 `boot.img` 打 Magisk 补丁无法按常规方式注入 `magiskinit`。
2. **理论可行路径为 Recovery Mode（修补 `recovery.img`）**：U39 拥有独立的 `recovery.img`（含 `9,405,846` 字节 Ramdisk）。若未来确需迁移 Magisk，必须采用 Magisk 官方 **Recovery Mode** 流程：
   - 仅对已校验备份的 `recovery.img` 副本离线修补，**不修改 `boot.img` 与 `dtbo.img`**；
   - 每次正常开机需通过组合键触发 Recovery 引导路径进入带 Magisk 的系统（按键松手时机敏感，操作体验弱于 Boot Ramdisk 方案）。
3. **PHH Root 共存冲突风险（高）**：当前 `arm64_bgS` GSI 内置 PHH Root（`/system/bin/phh-su` + `sudaemon`）。若不先妥善隔离或关闭 PHH Root，同时运行 Magisk 会导致双 `su` 守护进程冲突、权限弹窗互相覆盖以及 SELinux 策略异常。
4. **GPT 分区表提醒**：实机 `gpt_sgdisk_print.txt` 显示联发科 UFS 4K 扇区原始布局（`boot_para` 起始于 sector 8），**严禁对 `/dev/block/sdc` 执行任何 `sgdisk` 自动修复或分区重排**。

## 3. U39 Linux v4.0–v4.2 架构就绪度（为何当前无需急于刷入 Magisk）

- **PHH Root 已在 v4.2 彻底打通普通应用授权**：实机核验确认此前应用侧 `Permission denied` 仅因 GSI 缺失配套 `me.phh.superuser` 授权管理器（v1.0.3.3 / `versionCode 1033`）；安装该 APK 并配合 v4.2 `RootManager` 45s 交互超时与真身份握手后，`local.u39.containers` 已可在 SELinux `Enforcing` 下稳定完成授权弹窗、拒绝、撤销、重授权、Android Root 终端及 Debian Chroot 探测，无需仅为了应用 Root 授权而冒险修补 `recovery.img` 刷入 Magisk。
- **UML / Docker / Podman 零宿主 Root 依赖**：U39 Linux 的核心容器与 Linux 虚拟机能力完全运行在独立 ARM64 UML 客体内核中，不依赖宿主 Magisk，也不破坏 SELinux `Enforcing`。
- **`RootManager` 已完成多后端解耦（v3.2–v4.2）**：
  - 彻底移除新版管理器中的 PHH 路径硬编码，并补齐 Android 11 `<queries>` 包可见性与授权管理器状态识别；
  - 支持 `PHH_ROOT`、`MAGISK`、`KERNELSU`、`UNKNOWN_SU` 与 `NONE` 五类后端动态探测、符号链接去重与双后端共存冲突告警；
  - 严格校验真实 `uid=0` 且有效 `euid=0`，绝不伪造未安装后端的「已支持」状态；
  - 即使未来用户选择在实机刷入 Magisk，U39 Linux 无需修改代码即可直接识别、校验并切换后端。

## 4. 未来若决定执行迁移的前置安全门禁

1. 再次核验 `E:\U39\backups\device_partitions_20261223\SHA256SUMS.txt` 与原盘镜像完整可读；
2. 提前确认 U39 物理按键可稳定进入 `fastboot` 模式且 PC 端 `fastboot devices` 正常识别（用于一键 `fastboot flash recovery recovery.img` 回退）；
3. 导出当前 U39 Linux 全量 `.zip` 备份并用 v3.6 `auditArchiveIntegrity` 复核 SHA-256；
4. 仅在明确需要 Zygisk / Magisk 模块生态且已接受 Recovery Mode 组合键启动代价时，再实施真机迁移。
