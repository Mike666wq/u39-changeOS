# 优学派 U39 终端交互与粘贴安全测试报告（v6.0.1）

- 实测版本：`v6.0.1`（`versionCode 60`，`local.u39.containers`）
- 实测设备：优学派 U39 / P738（Android 11 GSI，`SELinux Enforcing`，`libu39pty.so`）
- 实测日期：2026-12-24

## 真机与单元测试回归表

| 测试项目 | 状态 | 实测证据与说明 |
| :--- | :--- | :--- |
| **Shell 环境（`/bin/bash`、`/bin/sh`）** | `PASS` | 2026-12-24 13:35 实测 UML 客体已就绪 `/bin/bash` 与 `/bin/sh`，命令执行退出码 `0` |
| **中文 UTF-8 宽字符输出** | `PASS` | 实测输出 `UTF8_TEST=优学派U39终端中文宽字符OK`，无乱码或截断 |
| **`vi` 编辑器启动与退出** | `PASS` | 实测 `/usr/bin/vi -c ':q!' /tmp/u39_vi_t.txt` 返回 `VI_RC=0`，临时文件已清理 |
| **`top` 系统监控输出** | `PASS` | 实测 `/usr/bin/top -b -n 1` 正常输出内存、CPU 与 Load average |
| **`less` 分页器（含中文）** | `PASS` | 实测 `/usr/bin/less` 正常输出 `中文L2`，退出码 `0` |
| **100 KB 大段 UTF-8 安全分块粘贴** | `PASS` | `TerminalSessionManager.splitPasteChunks`（512 B UTF-8 边界安全切分 + 12ms 节流 + 多行/超长预览确认）已通过 `LauncherTest` 80/80 单元测试 |
| **8 类统一身份模型与 Debian 二次握手** | `PASS` | v5.7 落地并在 `LauncherTest` 覆盖；Android 普通/Root、Debian Root/普通、UML、Docker、Podman、SSH 清晰区分 |
| **交互式 `Ctrl+C` / 外接蓝牙键盘物理实测** | `NOT TESTED` | VT100/ANSI 编码（含 `CTRL_C=\u0003`、方向键、修饰键）已通过单元测试；物理外接蓝牙键盘与屏幕手势全套录制待补充 |
