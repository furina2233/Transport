# Transport 项目开发与维护规范

## 1. 版本号管理
- 应用当前版本基准为 `1.2.0`（`app/build.gradle.kts` 中的 `versionName`）。
- 今后每次对项目进行修改后，仅递增最低位版本号（补丁位，如 `1.2.0` → `1.2.1` → `1.2.2`），并同步递增 `versionCode`。
- 前两位版本号（主版本与次版本）不主动增加，仅在用户明确要求时调整。

## 2. 构建与签名约定
- 日常开发与修改后仅执行 `.\gradlew.bat assembleDebug` 构建 Debug 包验证，除非用户明确要求，不主动构建 Release 包。
- 当进行简单的改动（如仅文本描述、数值改动、简单逻辑改动）时，不进行 Debug 构建验证。
- Release 构建已开启 R8 混淆、资源缩减与签名，签名参数从根目录 `local.properties` 读取（`STORE_FILE_PATH`、`STORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`），`local.properties` 严禁提交至 Git。
- `targetSdk` 固定对应 Android 16（API `36`），`minSdk` 为 `30`。

## 3. 代码结构与 UI 规范
- `ui/` 下每个页面的子包名统一以 `page` 结尾（如 `homepage`、`connectpage`、`configpage`、`settingspage`、`logpage`、`licensepage`）。
- 采用 Jetpack Compose + Material 3 + Edge-to-Edge；内层页面 `TopAppBar` 在外层 `Scaffold` 已消费顶部状态栏时必须设置 `windowInsets = WindowInsets(0)`，避免双重状态栏留白。
- 视觉延续柔和雾灰白画布 + 纯白大圆角卡片 + 低饱和雾钢蓝主题；应用图标保持平面风格、单圈圆点与经典浅蓝纸飞机轮廓；严禁使用深蓝紫、深蓝青色。
- 设置页中所有“应用”与“保存”类按钮在当前配置未发生变更（无需应用）时必须处于禁用状态（`enabled = false`）。
- 代码注释使用中文；所有文档与代码注释仅描述当前状态，不记录历史变更过程。

## 4. 服务热重载与 ROOT 引擎安全约束
- 服务运行期间支持全局设置热重载，设置项发生变动时防抖后自动平滑重启服务；配置页虚拟目录树变更实时生效。
- 分享文件接收（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`）必须在 `MainActivity.lifecycleScope` 中独立执行，不得放在会被重组取消的 `LaunchedEffect` 中，并同时兼容 `EXTRA_STREAM` 与 `ClipData`。
- 内嵌静态 `smbd`（`app/src/main/jniLibs/arm64-v8a/libtransport_smb.so`）启动时必须使用标准 `-D` 守护进程模式让其独立调用 `setsid()` 建新进程组，**严禁传递 `--no-process-group`**；停止时必须通过 PID 文件精准 `kill -TERM`，防止误杀系统进程组引发软重启。
- SMB 虚拟目录树使用符号链接指向底层 `/data/media/0`（绕过 FUSE），**严禁对 `/storage/emulated/0` 执行 `mount --bind` / `umount -l`**，避免影响 Android `MS_SHARED` 共享存储挂载树。
- ROOT 固定 IP 模式采用无损叠加 `<fixedIp>/32` 静态地址与本地路由，**严禁清空热点原有网关 IP**，避免已连接设备断网。

## 5. 开源许可证与版本控制
- 本项目采用 `GPL-3.0-only` 开源许可证，根目录 `LICENSE` 与 `app/src/main/assets/LICENSE` 必须保持一致。
- `.idea/`、`.gradle/`、`build/`、`local.properties` 均由 `.gitignore` 排除，不得提交至 Git。
