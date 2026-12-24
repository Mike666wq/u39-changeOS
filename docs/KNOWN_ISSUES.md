# 已知问题与待推进项（截至 v5.9）

## 已修复 / 已完成（v5.7 – v5.9）
- [x] **v5.7**：Docker 命名卷 4 状态批量 inspect（修复长名截断与失败误判为空闲）、Debian 终端分阶段握手与失败强制清理、左侧导航栏「设置」可见性修复。
- [x] **v5.8**：4 种服务器运行模式、4 种资源档位、开机/解锁门控保护、指数退避自动恢复与暂停开关、增强型前台服务通知、`docs/STABILITY_TESTS.md`。
- [x] **v5.9**：4 级容器兼容评级与 Podman 运行时建议、部署向导实时三级端口冲突预检、已安装应用 OCI 远端摘要更新检查、`docs/COMPATIBILITY_MATRIX.md`。

## 当前已知限制 / 后续阶段规划
1. **v6.0 待推进（正式产品整合与稳定发布）**：初次使用引导与能力降级说明、普通模式 / 专业模式视图切换、完整用户指南（`docs/USER_GUIDE.md`）与发布检查清单（`docs/RELEASE_CHECKLIST.md`）、最终全量自检与稳定版验收。
2. **长时稳定性测试（S01–S04 等）**：见 `docs/STABILITY_TESTS.md`，30 分钟 / 2 小时 / 8 小时 / 24 小时连续驻留项保持如实标记 `NOT TESTED`。
3. **ARM64 兼容矩阵扩展实测**：`nginx:alpine` 与 `neosmemo/memos:stable` 已真机实测 `PASS`，其余精选目录项目（File Browser / Homepage / Uptime Kuma 等）待按需拉取实测。
4. **架构治理进行中**：`MainActivity.java` 仍可继续抽离控制器与仓库层，避免单文件过重。
