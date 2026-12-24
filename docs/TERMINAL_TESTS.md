# 优学派 U39 终端交互与粘贴安全测试报告（v6.1）

- 实测版本：`v6.1`（`versionCode 62`，`local.u39.containers`）
- 实测设备：优学派 U39 / P738（Android 11 GSI，`SELinux Enforcing`，`sudaemon=running`，`libu39pty.so` + `u39pty`）
- 实测日期：2026-12-24（桥接记录 `req_496_rebuild_v61_pty`、`req_497_verify_v61_full`）

## 真机与单元测试回归表

| 测试项目 | 状态 | 实测证据与说明 |
| :--- | :--- | :--- |
| **PC JVM 单元测试全集** | `PASS` | `LauncherTest` 80/80 + `V602RegressionTest` 11/11 + `V61RegressionTest` 4/4（合计 **95/95 PASS**，`LEFTOVER_TEST_DIRS=0`） |
| **有状态 UTF-8 流式解码（分包边界）** | `PASS` | `Utf8StreamDecoder` 接入 `TerminalView.feed()` 与会话日志；`V61RegressionTest` 覆盖 3 字节中文、4 字节 Emoji 拆包与非法字节恢复；真机 `REAL_PTY_UTF8: ok=True` |
| **真 PTY 动态窗口缩放 (`SIGWINCH`)** | `PASS` | 真机 `REAL_PTY_RESIZE: ok=True initial_30x100=True resized_40x120=True` |
| **交互式 `vi` 编辑 / 保存 / 退出** | `PASS` | 真机在 UML PTY 中启动 `vi`，输入 ASCII + UTF-8 中文内容并 `:wq` 保存退出后校验文件内容一致（`REAL_PTY_VI: ok=True`） |
| **交互式 `top` 渲染与 `q` 干净退出** | `PASS` | 真机启动 `top` 实时渲染后发送 `q` 退出且无残留进程（`REAL_PTY_TOP: ok=True rendered=True clean_exit=True`） |
| **交互式 `less` 翻页、`/` 搜索与 `q` 退出** | `PASS` | 真机 `less` 首屏渲染、`/` 关键词定位并 `q` 退出（`REAL_PTY_LESS: ok=True`） |
| **真 PTY `Ctrl+C` (`0x03`) 中断信号** | `PASS` | 修复 `runtime/u39pty.c` 后台启动继承 `SIG_IGN` 缺陷（新增 `reset_child_signals()`）；真机实测 `PTY_SIGIGN=0000000000284004 SIGINT_IGNORED=False ENV_OK=True`，`Ctrl+C` 在 `0.9s` 内中断 `sleep 20`（`REAL_PTY_CTRLC: ok=True`） |
| **真 PTY `Tab` (`0x09`) 原生补全** | `PASS` | 真机 `REAL_PTY_TAB: ok=True` |
| **DECCKM / DECTCEM / DSR / DA1 / `xenl` / 宽字符** | `PASS` | `TerminalView` 与 `TerminalSessionManager.encodeSpecialKey` 支持 `CSI ? 1 h/l`、`CSI ? 25 h/l`、单会话 `DSR/DA1` 回应（不广播）、`pendingWrap` 与 CJK 宽字符覆写清理；`V61RegressionTest` 4/4 通过 |
| **SSH 会话命令防注入构造** | `PASS` | `TerminalSessionManager.buildSafeSshCommand()` 拒绝 Shell 元字符并对全部参数 `shQuote`，`V61RegressionTest` 覆盖 |
| **目标锁定粘贴（100 KB / 1 MB）** | `PASS` | v6.0.2 真机 UML PTY 100 KB (`89daae6117bd25dc`) 与 1 MB (`fd0e40b35e198f1e`) 100% SHA-256 一致；`V602RegressionTest` 11/11 回归通过 |
| **外接物理蓝牙键盘与触摸手势录屏** | `NOT TESTED` | 已在 `TerminalView.dispatchKeyEvent` 与 `TerminalSessionManager` 实现 `F1–F12`/`ESC`/`DEL`/`DECCKM` 方向键映射并通过单测；真实物理蓝牙键盘按键事件需人工外设接入测试 |
