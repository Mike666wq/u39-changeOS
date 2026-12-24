# 已知问题与待推进项（截至 v5.7）

## 已修复（v5.7）
- [x] Docker 命名卷长名称截断及查询失败误判为空闲（改用 `VolumeRepository` 批量 `docker inspect` 4 状态模型）。
- [x] Debian 终端进入后未在目标空间二次核验即显示 `CONNECTED`（改为 6 阶段握手 + 失败强制销毁宿主 Root 会话）。
- [x] 左侧导航栏底部「设置」入口在部分视口下被挤压/缺少滚动提示。
- [x] 长卷名挤压状态徽章布局。

## 当前已知限制 / 后续阶段规划
1. **v5.8 待推进**：服务器运行模式（手动 / 常驻 / 节能 / 自定义）、开机/解锁恢复策略、有界自动故障恢复与退避、资源配置档（轻量/均衡/高性能）及真机连续运行稳定性测试（S01–S18）。
2. **v5.9 待推进**：GitHub 仓库 / GHCR / Docker Hub / OCI 统一 10 步部署向导、真实 ARM64 项目兼容性矩阵实测（File Browser / Homepage / Uptime Kuma / FreshRSS / Redis / PostgreSQL 等）与应用中心版本更新/回退。
3. **v6.0 待推进**：初次使用向导、普通模式/专业模式切换、完整能力降级验收与正式发布整合。
4. **架构治理进行中**：`MainActivity.java` 仍承载较多 UI 编排代码，后续版本将继续抽离 `EngineController` / `ContainerRepository` / `FileRepository` / `ComposeRepository`。
5. **终端真机交互专项**：`vim` / `top` / `less` / 100KB 分块粘贴 / 外接键盘 / 广播输入安全护栏需在后续迭代中补充真机专项回归记录。
