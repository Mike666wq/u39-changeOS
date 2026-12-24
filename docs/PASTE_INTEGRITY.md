# 优学派 U39 终端粘贴完整性与目标锁定验收报告（v6.0.2）

- 基线提交：`64ce31d4f26b34743b40441a8175b11d6ff9a92a`（v6.0.1）→ `v6.0.2`（`versionCode 61`）
- 验证时间：2026-12-24
- 设备环境：优学派 U39 / P738（MT8788 / Android 11 GSI / Linux 4.4.146 / `SELinux=Enforcing` / `sudaemon=running`）

## 1. 修复架构摘要

1. **目标与连接代次锁定（`TerminalPasteController.java`）**：开始粘贴前一次性快照目标会话 ID、`connectionGeneration`、环境身份、Root 权限标识与 `TerminalWriteQueue`；粘贴期间切换标签、开关广播或重连均不会改投目标。
2. **每会话有序写入队列（`TerminalWriteQueue.java`）**：以有界队列（默认 256）+ 单线程 FIFO 写入器替代 `Executors.newCachedThreadPool()`，真实传播 `IOException` / Broken pipe / 关闭状态，如实区分 `QUEUED / SENDING / WRITTEN / CANCELLED / FAILED / PARTIAL`。
3. **统一批量输入入口（`TerminalView.java` + `TerminalTabsUi.java`）**：拦截 `InputConnection.commitText` 多行或大段文本（保留普通单字与中文输入法组合编辑）、拦截外接键盘 `Ctrl+V` 与 `Shift+Insert`，支持 `CSI ? 2004 h/l` Bracketed Paste Mode，不自动追加 `\r`/`\n`，且不将粘贴明文写入日志。

## 2. 自动化回归测试（`V602RegressionTest`）

| 测试项 | 规模 / 场景 | 结果 |
| :--- | :--- | :---: |
| 分块有序写入 + SHA-256 核对 | 1 KB / 10 KB / 100 KB / 1 MB（4 KiB 帧） | **PASS** |
| 目标锁定与切换隔离 | 粘贴中途切标签/切广播，非目标会话接收 0 B | **PASS** |
| 中途关闭与主动取消 | 目标会话关闭或用户取消后立即中止，返回 `CANCELLED / PARTIAL` | **PASS** |
| 重连代次隔离 | 连接代次递增后旧粘贴任务不会写入新会话 | **PASS** |
| 双会话并发独立粘贴 | 两路同时粘贴各自完整且互不串台 | **PASS** |
| Bracketed Paste + IME 路径 | `CSI ? 2004 h/l` 包裹、不追加 `\r/\n`、普通单字/中文直通 | **PASS** |

## 3. U39 真机 UML PTY 实测（`req_485_verify_v602_real`）

通过 U39 真机 `127.0.0.1:39489` (`AUTH <32-hex-token> PTY`) 真实帧通道向运行中的 ARM64 UML 客体发送大段多行文本并由客体端 `cat` 落盘计算 `sha256sum`：

| 真机实测项 | 字节数（预期 / 实收） | SHA-256（前 16 位） | 耗时 | 判定 |
| :--- | :---: | :---: | :---: | :---: |
| U39 真机 UML PTY 100 KB 粘贴 | `102,450 / 102,450` | `89daae6117bd25dc == 89daae6117bd25dc` | `0.01s` | **PASS** |
| U39 真机 UML PTY 1 MB 粘贴 | `1,048,650 / 1,048,650` | `fd0e40b35e198f1e == fd0e40b35e198f1e` | `0.04s` | **PASS** |

## 4. 尚未在本轮覆盖的交互验证项（诚实标注）

- 平板端真实触摸 IME / 蓝牙键盘 `Ctrl+V` 与 Activity 旋转重建时的端到端 UI 手工演练：**NOT TESTED**（核心状态机与 `InputConnection` 路由已通过 `V602RegressionTest` 单元测试，将在 `v6.1` 终端真机交互验收中补齐）。
