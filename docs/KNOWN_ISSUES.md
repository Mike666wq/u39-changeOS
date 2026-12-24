# 已知问题与后续演进（v6.0 正式版）

## 已在 v5.7 – v6.0 闭环解决
- [x] **v5.7**：Docker 命名卷 4 状态批量 inspect（修复长名截断与失败误判为空闲）、Debian 终端分阶段握手与失败强制销毁、左侧导航栏「设置」可见性修复。
- [x] **v5.8**：4 种服务器运行模式、4 种资源档位、开机/解锁门控保护、指数退避自动恢复与暂停开关、含容器数与快捷动作的增强型前台服务通知、`docs/STABILITY_TESTS.md`。
- [x] **v5.9**：4 级容器兼容评级与 Podman 运行时建议、部署向导实时三级端口冲突预检、已安装应用 OCI 远端摘要更新检查、`docs/COMPATIBILITY_MATRIX.md`。
- [x] **v6.0**：专业模式 / 普通模式视图切换、6 维设备能力优雅降级自检、使用向导与安全边界弹窗、`docs/USER_GUIDE.md`、`docs/RELEASE_CHECKLIST.md`。

## 仍保持诚实标注的待测项与后续优化
1. **长时稳定性测试（S01–S04 / S07 / S08 / S10 / S11 / S13 / S15–S18）**：已在 `docs/STABILITY_TESTS.md` 中如实标记为 `NOT TESTED`，需结合日常长期插电/息屏/重启场景逐步补充实测记录。
2. **ARM64 兼容矩阵扩展实测**：精选目录中尚未在本轮真机额外拉取的项目（File Browser / Homepage / Uptime Kuma / FreshRSS / Redis / PostgreSQL 等）在 `docs/COMPATIBILITY_MATRIX.md` 中如实标记为 `NOT TESTED`。
3. **终端交互专项回归**：`vim` / `top` / `less` / 100KB 分块粘贴 / 外接蓝牙键盘专项可在后续维护版本（v6.0.x）补充真机录像与用例记录。
4. **代码模块化持续治理**：`MainActivity.java` 仍可进一步将剩余 UI 编排拆分为独立控制器与仓库类。
