# 优学派 U39 应用部署事务、OCI 核验、恢复状态机与安全审计修复（v6.0.2）

- 基线提交：`64ce31d4f26b34743b40441a8175b11d6ff9a92a`（v6.0.1）→ `v6.0.2`（`versionCode 61`）
- 更新日期：2026-12-24

## 1. 主动停机意图与开机/解锁恢复（P1-1 / P1-2）
- `DesiredState`（`WANT_RUNNING / USER_STOPPED / AUTO_RECOVER_PAUSED`）与 `RuntimeState`、事件日志严格分离，`recordBootBlocked` 不再覆盖 `USER_STOP`。
- `AndroidManifest.xml` 补齐 `ACTION_USER_UNLOCKED`，`BootReceiver` 增加同开机周期去重与 `boot_delay_sec` 透传。
- **已知 Android 8+ 限制说明**：静态声明的 `ACTION_USER_UNLOCKED` 在部分 Android 11+ 系统策略下仅对动态注册生效，已在文档中诚实保留记录，后续版本可补充服务态动态注册。

## 2. 事务化应用部署与失败回退（P1-3）
- `DeployTransaction` 实现 `DRAFT → VALIDATING → PREPARING → PULLING → CREATING → STARTING → HEALTH_CHECKING → INSTALLED / FAILED → ROLLING_BACK → ROLLED_BACK`。
- 仅在健康检查通过后提交 `InstalledAppStore` 并删除草稿；失败仅释放本次新分配的未使用端口、清理临时容器（绝不附带 `-v`）并保留草稿；更新失败恢复旧版 `compose.yml`。

## 3. 真实 OCI 架构分类（P1-4）
- `AppCompatibility.ArchEvidence` 严格区分 9 类证据，`GitHubUi` 精选应用「部署向导」改为先异步执行 `OciRegistryClient.inspect(...)` 再进入分析。

## 4. 独立源码审计安全与可靠性修复（v6.0.2 一并收口）
- **流式分块加密备份（`BackupEncryption.java` + `MainActivity.java`）**：新增 `VERSION_STREAM = 2`（64 KiB 分块 + 每块独立 IV 异或 + AAD），解决数百 MB 完整备份 `readAllBytes` OOM 风险，并将可选口令加密导出/导入（`.u39enc`）接入设置页备份入口。
- **禁用未闭环的全局备份导出（`MainActivity.java`）**：在完整多实例恢复实现前，移除了 `BackupScope.GLOBAL` 导出选项，避免用户导出后无法直接还原。
- **通知栏直达终端去重（`AndroidManifest.xml` + `MainActivity.java`）**：为 `MainActivity` 增加 `android:launchMode="singleTop"` 及 `onNewIntent()` / `handleNavIntent()`，点击前台通知「打开终端」不再叠加重复 Activity。
- **UML 重启确定性等待（`MainActivity.java`）**：将 `restartUml()` 中硬编码的 `4.5s postDelayed` 替换为 `500ms` 轮询等待 `GuestService.idle()`（最长 30s）。
- **路径穿越与解压 Slip 防护（`FileManagerOps.java`）**：`normalizePath()` 改用 `ArrayDeque` 折叠 `.` 与 `..`，阻止 `/persist/apps/../docker/...` 绕过保护；`buildExtractCommand()` 解压前先校验归档条目路径，拦截绝对路径与 `..`。
- **Docker `extraCmd` Shell 注入防护（`DockerClient.java`）**：引入带引号感知的分词器 `splitShellArgs()` 并对每个参数逐一 `shQuote()`。
- **跨线程可见性与日志同步（`GuestService.java`）**：共享状态字段补齐 `volatile`，`log()` 加锁保护 `events`。
- **测试临时目录自动清理（`LauncherTest.java`）**：增加 JVM shutdown hook 自动清理 `test-*` 临时目录，并清理历史残留 `197` 个目录（释放 `100.2 GB`）及旧版本归档（释放约 `6.6 GB`）。
