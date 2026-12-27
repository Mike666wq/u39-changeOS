# U39 Containers (`u39-changeOS`) 项目协作与发布规范

## 1. 强制发布策略（APK 跟随 Release · 本地零留存）

**每个版本发布时必须严格执行完整闭环：**

1. **全量测试通过**：使用 JDK 17（`javac -encoding UTF-8 --release 8`）编译全部源码与测试，确保 `.github/workflows/ci.yml` 中的全部回归测试套 `PASS` 且无残留临时目录。
2. **版本号同步**：更新 `launcher/build-local.sh` 中的 `--version-code` 与 `--version-name`，同步更新 `docs/ARCHITECTURE.md`（必要时同步 `README.md`）。
3. **签名双包构建**：使用原签名密钥构建完整包与空壳包，确认 `resources.arsc` 为 `Stored`、`apksigner` `v3` 验证通过：
   ```bash
   U39_KEYSTORE=/Users/bbben/Desktop/workspace/U39/.android/debug.keystore \
   U39_KEYSTORE_PASS=pass:android \
   ./launcher/build-local.sh && \
   U39_KEYSTORE=/Users/bbben/Desktop/workspace/U39/.android/debug.keystore \
   U39_KEYSTORE_PASS=pass:android \
   ./launcher/build-local.sh --empty
   ```
4. **真机验收**：覆盖安装至 U39 平板并确认 `versionName`、`SELinux Enforcing` 与 `CRASH_COUNT=0`。
5. **推送代码与 Tag**：显式 `git add` 项目文件（禁止提交 `.gemini-task/` 或任何 `.apk` / `.keystore`），提交并打 annotated tag `v<version>`，经代理推送 `origin main v<version>`：
   ```bash
   GIT_SSH_COMMAND='ssh -o ProxyCommand="nc -X connect -x 192.168.31.60:7897 ssh.github.com 443"' \
     git push origin main "v<version>"
   ```
6. **发布 GitHub Release 并清理本地 APK**：运行 `./launcher/publish-release.sh <version> [notes-file]`：
   - 自动暂存 `U39-Containers-v<version>-arm64.apk`、`U39-Containers-v<version>-empty.apk`、`SHA256SUMS.txt`；
   - 上传至 GitHub Release `v<version>`（标记 `--latest`）并核验 `assets` 状态与 `sha256`；
   - **立即删除本地暂存目录及 `launcher/U39-Containers*.apk`，本地不保留历史 APK 版本。**

## 2. 工程与安全不变量

- **Java 8 兼容**：所有代码与测试必须通过 `--release 8` 编译，禁止使用 Java 9+ API（如 `List.of`、`Map.of`、`var`、`String.isBlank`）。
- **纯 Java 测试边界**：纯 Java 引擎类与回归测试类禁止引入 `android.*` 与 `org.json.*`（JSON 解析统一复用 `MiniJson` / `OpsAgentJson`，Shell 转义统一复用 `DockerClient.shQuote`）。
- **安全基线**：
  - 保持 `SELinux Enforcing` 与 `MainActivity` 默认 `FLAG_SECURE`（`setLabWallboardMode` 仅允许切换 `FLAG_KEEP_SCREEN_ON`，不得触碰 `FLAG_SECURE`）。
  - `NotesWebUi` 的 WebView 严禁添加 `@JavascriptInterface`。
  - `McpClient` 严禁发送 `Origin` 请求头。
  - `LabHypervisorEngine` 对 Mac VMPal CLI 必须使用无 `eval` 的 `vmpal_run()` 函数与 `DockerClient.shQuote`。
- **脚本权限**：修改 `launcher/build-local.sh` 或 `launcher/publish-release.sh` 后保持可执行权限（`chmod +x`）。
