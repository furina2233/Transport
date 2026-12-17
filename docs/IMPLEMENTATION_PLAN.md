# Transport 应用实现方案

## 1. 工程基线与技术栈选型

当前仓库基于 Android Gradle Plugin `9.4.1`、Gradle `9.9.4`，`namespace` 为 `com.lff.transport`，`minSdk = 30`（Android 11+），`compileSdk = 37`，`targetSdk = 36`（Android 16）。

| 模块 | 选型方案 | 说明 |
| :--- | :--- | :--- |
| UI 框架 | Jetpack Compose + Material 3 + Edge-to-Edge | 采用 `enableEdgeToEdge()` 与 `WindowInsets` 适配；AGP 9 内置 Kotlin 支持，仅需引入 `org.jetbrains.kotlin.plugin.compose` 插件并开启 `buildFeatures.compose = true` |
| 导航与架构 | Navigation Compose + MVVM（`ViewModel` + `StateFlow`） | 单 Activity 架构，底部三 Tab 导航（主页、配置、设置） |
| 数据持久化 | DataStore Preferences + Kotlinx Serialization（或 Room） | 持久化运行模式、ROOT 映射配置及虚拟文件夹树结构 |
| 文件选择与访问 | SAF（`ACTION_OPEN_DOCUMENT_TREE` + `DocumentFile`）为主，原生 `File` 通道按需加速 | 持久化 URI 权限；在已授权直接存储访问时可走原生 `java.io.File` 提升大目录遍历与传输吞吐 |
| 常规模式协议 | Apache MINA FtpServer（`ftpserver-core`） | 通过自定义 `FileSystemFactory` / `FileSystemView` / `FtpFile` 挂载应用内的虚拟目录树 |
| Root 权限管理 | `com.github.topjohnwu.libsu:core` | 稳定的 Root Shell 会话管理与结果/错误码回传 |
| mDNS 广播 | `org.jmdns:jmdns` + `WifiManager.MulticastLock` | 显式绑定到热点网卡 IPv4 地址，广播 `.local` 主机名与服务记录 |
| SMB2/3 服务端（ROOT） | 交叉编译轻量 SMB2/3 原生二进制（打包至 `jniLibs/<abi>/libtransport_smb.so`）+ `mount --bind` | 规避 Android 10+ 对应用数据目录执行二进制的 W^X 限制，原生支持 Windows 10/11 必需的 SMB2/3 与 TCP 445 端口 |
| 保活与前台服务 | `ForegroundService`（`dataSync` 类型）+ `WifiLock` | 保持局域网传输稳定，通知栏实时展示映射地址与停止入口 |

> 注：AGP 9.x 已内置 Kotlin 支持，配置 Compose 时不要添加 `org.jetbrains.kotlin.android` 插件，仅需在 `libs.versions.toml` 与模块配置中启用 `org.jetbrains.kotlin.plugin.compose`。

---

## 2. 系统总体架构

```mermaid
flowchart TD
    UI["Compose UI 层 (主页 / 配置页 / 设置页)"] --> VM["ViewModel 与状态层 (StateFlow)"]
    VM --> Repo["配置与虚拟目录树仓库 (DataStore / JSON)"]
    VM --> Power["省电策略与 Root 检测器"]
    VM --> Ctrl["服务控制器 (TransportServiceController)"]

    Ctrl --> FGS["前台服务 (TransportForegroundService)"]
    FGS --> Hotspot["热点状态与网卡 IP 监听器 (HotspotMonitor)"]
    Hotspot -- "热点关闭事件" --> FGS

    FGS --> Mode{"运行模式"}
    Mode -- "常规模式" --> FTP["FTP 引擎 (Apache MINA + 虚拟文件系统)"]
    Mode -- "ROOT: SMB" --> SMB["SMB2/3 引擎 (mount --bind + 445端口/iptables)"]
    Mode -- "ROOT: mDNS" --> MDNS["mDNS 引擎 (JmDNS + 热点组播路由 + FTP/SMB)"]
    Mode -- "ROOT: 固定IP" --> StaticIP["固定IP引擎 (ndc/ip route 静态网关 + 传输服务)"]

    FTP --> VFS["虚拟目录树适配层 (VIRTUAL_DIR / MAPPED_DIR)"]
    SMB --> BindMount["内核级目录树挂载 (mount --bind)"]
```

### 包结构规划（`com.lff.transport`）

- `ui/theme/`：Material 3 亮/暗配色方案（清新浅蓝主色调，避免深蓝紫与深蓝青）、排版与 Edge-to-Edge 封装。
- `ui/components/`：浅蓝纸飞机与向心呼吸圆点动画图标、通用弹窗、分段选择卡片。
- `ui/homepage/`：主页界面与 `HomeViewModel`（`ui/` 下各页面子包统一带 `page` 后缀）。
- `ui/configpage/`：配置页界面、路径面包屑、文件夹列表与 `ConfigViewModel`。
- `ui/settingspage/`：设置页界面（运行模式、映射方式、自定义端口、传输与安全、连接与保活、外观与通知、运行日志、允许所有分区、关于卡片）与 `SettingsViewModel`。
- `ui/logpage/`：运行日志独立页面（`LogScreen`、`LogViewModel`），支持日志实时展示与右上角一键保存。
- `ui/licensepage/`：开源许可证原文展示页面（`LicensePage`），从 `assets/LICENSE` 加载并展示 GPL-3.0-only 原文。
- `data/model/`：虚拟节点模型（`VirtualNode`）、运行模式枚举、ROOT 映射配置模型。
- `data/repository/`：配置仓库与虚拟目录树持久化仓库。
- `core/hotspot/`：热点状态监听、热点网卡识别与 IPv4 提取。
- `core/vfs/`：虚拟目录树解析、SAF Tree URI 转人类可读完整路径工具、`FtpFile` 适配器。
- `core/server/`：统一 `ShareServer` 接口及各模式引擎实现（`FtpShareServer`、`SmbShareServer`、`MdnsShareServer`、`StaticIpShareServer`）。
- `core/root/`：`libsu` 封装、Root 权限检测、`iptables` / `ndc` / `mount --bind` 命令执行器与清理器。
- `core/power/`：电池优化状态检查与各手机品牌省电策略跳转路由。
- `core/log/`：应用内结构化运行日志收集器（环形缓冲 + 文件导出）与端口可用性探测工具。
- `service/`：`TransportForegroundService` 与通知管理。

---

## 3. 图标、视觉与各页面详细设计

### 3.1 应用图标与视觉主题
- **应用图标**：
  - 静态桌面图标使用 Android Adaptive Icon（`ic_launcher_foreground.xml` + `ic_launcher_background.xml`）：中心为浅蓝色纸飞机矢量图，外侧环绕一圈尺寸与透明度向中心递进的圆点阵，呈现向心汇聚视觉。
  - 主页启动按钮内嵌同款 Compose `Canvas` 动态组件：使用 `rememberInfiniteTransition` 驱动外圈圆点按半径向中心循环收缩与淡入淡出，体现“向中心呼吸”的动效。
- **主题与 Edge-to-Edge**：
  - `MainActivity` 中调用 `enableEdgeToEdge()`，根容器使用 Material 3 `Scaffold`，顶部栏与底部 `NavigationBar` 正确消费 `WindowInsets`，内容区域延伸至状态栏与导航栏下方。

### 3.2 启动权限检测与主页（HomeScreen）
- **管理所有文件权限检测**：
  - 每次进入应用（`Lifecycle.Event.ON_START`）检测一次 `Environment.isExternalStorageManager()`（`minSdk = 30` 原生支持）。
  - 未授权时弹出 Material 3 `AlertDialog`，提供**确定**（关闭弹窗继续使用）和**跳转**两个按钮。
  - 点击**跳转**时，优先尝试拉起本应用专属设置页 `Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))`；若失败则兜底拉起系统总入口 `Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)`，均不可用时给出提示。
- **核心交互**：
  - 中央放置大尺寸圆形启动/停止按钮（直径约 `160.dp`–`180.dp`），未运行时呈现启动态，运行中呈现呼吸动效与停止态。
  - 按钮下方展示运行状态文本：
    - 未运行：`服务未运行`
    - 运行中：首行 `服务运行中：`，次行展示完整映射地址（如 `ftp://192.168.137.1:2121`、`\\192.168.43.1\Transport`、`ftp://transport.local:2121`），支持点击复制地址到剪贴板并弹出轻提示。
- **热点前置校验与自动停止**：
  - 点击启动时，先通过 `HotspotMonitor` 检查当前热点是否已开启；若未开启，弹出 `AlertDialog` 提示先开启手机热点，不启动前台服务。
  - 服务运行期间，一旦监听到热点关闭或热点网卡掉线，立即触发安全停止流程（关闭端口监听、卸载 `mount --bind`、清理 `iptables` 规则、关闭前台服务），界面自动切回 `服务未运行`。

### 3.3 配置页（ConfigScreen）
- **顶部栏与菜单**：
  - 右侧 `+` 图标按钮，点击弹出 `DropdownMenu`：
    1. `添加文件夹`：弹出输入框，在当前虚拟目录下创建一个普通虚拟文件夹节点（校验同级重名与非法路径字符）。
    2. `添加要映射的文件夹`：拥有管理所有文件权限或开启全分区时弹出内置目录选择器（支持显示隐藏目录与任意目录选择），否则调用系统 SAF 选择器。
    3. `添加快速访问文件夹`：自动检查并创建 `/storage/emulated/0/Transport`，在当前目录添加名为 `Transport` 的快速访问节点（`VirtualNodeType.QUICK_ACCESS_DIR`，使用专属星标文件夹图标与暖琥珀强调色，不可点击进入且下方灰色显示完整路径）。
  - **系统分享接收**：在 `AndroidManifest.xml` 中为 `MainActivity` 注册 `ACTION_SEND` 与 `ACTION_SEND_MULTIPLE`（`*/*`），接收相册等应用分享的文件时自动确保 `/storage/emulated/0/Transport` 存在、在列表根位置创建快速访问节点并将分享文件复制到该目录下。
- **路径栏**：
  - 位于列表顶部，格式为 `<映射前缀>/<当前虚拟路径>`，以 `ip地址:端口号`（服务运行中取实时地址，未运行时取当前热点 IP 与预设端口或占位地址）开头，以当前所在虚拟路径结尾；支持点击返回上一级目录。
- **文件夹列表**：
  - **普通文件夹（`VIRTUAL_DIR`）**：使用普通文件夹图标，点击后进入该目录并更新路径栏；支持重命名、删除（递归删除子节点）。
  - **映射文件夹（`MAPPED_DIR`）**：使用带链接/映射标识的专属文件夹图标，不可点击进入；文件夹名称下方以灰色副标题显示完整手机物理路径（例如 `/storage/emulated/0/Download/Docs`，通过解析 SAF `treeUri` 的卷标与文档路径生成）；支持重命名映射显示名、移除映射（同时按需释放不再被引用的持久化 URI 权限）。

### 3.4 设置页（SettingsScreen）
1. **运行模式卡片**（参考 `PROJECT-images/1.png`）：
   - 卡片外置标题 `运行模式`，卡片内顶部为双段 `SingleChoiceSegmentedButtonRow`（`常规` | `ROOT`），中间动态展示当前选中模式的简短说明，底部居中为 `应用` 按钮。
   - **应用常规模式**：
     - 检查 `PowerManager.isIgnoringBatteryOptimizations(packageName)`。
     - 若未设为无限制，根据 `Build.MANUFACTURER` / `Build.BRAND` 依次尝试打开对应厂商的本应用省电策略设置页，再兜底尝试 `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 或 `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`。
     - 若所有 Intent 均无法跳转（捕获 `ActivityNotFoundException` / `SecurityException`），弹出提示窗口建议用户手动前往系统设置将本应用电池优化改为“无限制”。
   - **应用 ROOT 模式**：
     - 通过 `libsu` 检测并申请 ROOT 权限；失败时弹出提示窗口告知未获取到 ROOT 权限，保持原模式；成功则保存为 ROOT 模式并显示下方的“映射方式”卡片。
2. **映射方式卡片**（参考 `PROJECT-images/2.png`，仅在 ROOT 模式生效时显示）：
   - 卡片外置标题 `映射方式`，顶部为三段 `SingleChoiceSegmentedButtonRow`（`SMB` | `mDNS` | `固定IP`），分割线下方展示对应配置项，底部居中为 `应用` 按钮：
     - **SMB**：共享名称（默认 `Transport`）、是否启用匿名访问、用户名/密码配置、端口模式（445 透明转发或直接绑定）。
     - **mDNS**：自定义局域网主机名（默认 `transport`，对应 `transport.local`）、服务端口配置。
     - **固定 IP**：目标热点网关 IP（默认 `192.168.43.1`）、传输端口配置（默认 `2121` 或 21 端口转发）。
3. **自定义端口卡片（常规模式）**：
   - 仅在常规模式下显示或生效，提供端口号输入（合法范围 `1024–65535`，默认 `2121`）与居中 `应用` 按钮。
   - 点击 `应用` 时先校验端口范围，再在 IO 协程中通过 `ServerSocket` 尝试绑定检测端口可用性（若目标端口即当前运行中服务所占用的自身端口，则直接视为可用）；不可用时弹窗或提示端口已被占用，可用则持久化保存（若服务运行中则提示重启生效或平滑重启）。
4. **传输与安全卡片**：
   - **只读模式**：默认开启；开启后 FTP 的 `VirtualFileSystem` 拒绝写入/删除/建目录/重命名，SMB 配置输出 `read only = yes`。
   - **快速访问文件夹始终可写**：启用时，在只读模式下对 `QUICK_ACCESS_DIR` 路径放行写入、上传、新建目录、重命名与删除（普通映射目录仍保持只读保护）。
   - **访问认证（匿名访问 / 账号密码）**：Windows 文件资源管理器无需安装额外软件即可原生通过匿名或弹窗账号密码访问 FTP，并原生支持账号密码访问 SMB（Windows 10/11 默认限制不安全 SMB 匿名访客登录，卡片内提示 SMB 场景建议关闭匿名并启用账号密码）。关闭匿名访问时可配置用户名与密码（本地安全存储）。
   - **文件名编码兼容**：提供 `UTF-8`（默认）与 `GBK` 切换，控制 FTP 服务端控制通道字符集，兼容不同 Windows 客户端的中文目录编码。
5. **连接与保活卡片**：
   - **息屏防断流**：开关控制服务运行时是否持有 `WifiManager.WifiLock` 与 `PowerManager.PARTIAL_WAKE_LOCK`。
   - **空闲自动停止**：提供 `关闭` / `15分钟` / `30分钟` / `60分钟` 选项；服务运行期间记录最后一次协议交互或文件传输时间戳，超过阈值且无活跃传输时自动停服并更新通知与主页状态。
6. **外观与通知卡片**：
   - **主题模式**：支持 `跟随系统` / `浅色` / `深色` 切换（可选动态取色开关）。
   - **通知栏设置**：控制是否在常驻通知中展示连接状态与快捷操作（一键复制映射地址、停止服务）。
7. **运行日志卡片**：
   - **查看运行日志**：点击通过 Navigation Compose 跳转至独立页面 `ui/logpage/LogScreen`（隐藏底部导航栏，顶部栏含返回按钮与右上角**保存日志**按钮），实时展示服务启停、热点状态、客户端连接/错误及 ROOT 命令日志。
   - **日志保存位置**：显示当前保存目录，点击呼出系统文件夹选择器（`OpenDocumentTree`）并持久化 URI 权限；点击日志页右上角保存按钮时，将日志以时间戳命名（如 `transport-log-yyyyMMdd-HHmmss.txt`）写入该目录，未自定义时默认写入应用外部文档目录。
8. **允许所有分区卡片**（位于关于卡片之前）：
   - 包含标题 `允许所有分区`、说明文字及 Material 3 `Switch` 开关。
   - **权限与禁用策略**：非 ROOT 环境下受 Android 沙盒与 SELinux 限制无法访问 `/system`、`/data` 等非共享存储分区，因此**仅在 ROOT 模式下可用**；常规模式下禁用该卡片（视觉置灰、开关不可点击，并提示“仅 ROOT 模式下可用”），从 ROOT 模式切回常规模式时自动关闭并禁用。
   - 开启后，配置页的“添加要映射的文件夹”开放全分区目录浏览（从 `/` 起可选任意分区），并在服务映射时通过 ROOT 权限挂载或读取对应分区路径。
9. **关于卡片**：
   - 展示应用版本号（`BuildConfig.VERSION_NAME`）、构建时间（北京时间 `yyyy-MM-dd HH:mm:ss`）以及许可证项（`GPL-3.0-only`，点击跳转至 `ui/licensepage/LicensePage` 展示完整原文）。
   - 在 `app/build.gradle.kts` 中通过 `ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))` 生成 `buildConfigField("String", "BUILD_TIME_CST", ...)` 自动注入。

---

## 4. 核心引擎与关键技术方案

### 4.1 热点状态检测与 IP 获取（`HotspotMonitor`）
采用**双通道融合检测**：
1. **广播监听**：动态注册 `android.net.wifi.WIFI_AP_STATE_CHANGED`，解析 `wifi_state`（`13` 为已开启，`11` 为已关闭）。
2. **网卡探测与兜底**：遍历 `NetworkInterface.getNetworkInterfaces()`，筛选 `isUp && !isLoopback`，按热点常见接口前缀优先级匹配（`ap*`、`swlan*`、`softap*`、`wlan1`/`wlan2` 等非主 Wi-Fi 客户端接口，或具备 `192.168.x.1` 网关特征的接口）提取 IPv4 地址；ROOT 模式下借助 `ip -4 addr show` 与 `ip route` 精确锁定热点网卡名称与地址。
3. **运行期守护**：服务启动后结合广播与轻量心跳检查（每 2–3 秒校验热点网卡与 IP 在线状态），确保热点意外关闭时及时停服与回收系统资源。

### 4.2 常规模式：基于虚拟目录树的 FTP 服务
- 引入 **Apache MINA FtpServer**，默认监听非特权端口（如 `2121`），配置 UTF-8 编码与被动模式（PASV）地址为当前热点 IPv4 地址。
- 自定义 `VirtualFileSystemView` 与 `VirtualFtpFile` 实现：
  - 将配置页保存的虚拟树根节点映射为 FTP 根目录 `/`。
  - 访问 `VIRTUAL_DIR` 时，返回其下的虚拟子节点列表；禁止直接在纯虚拟层级上传散落文件。
  - 访问 `MAPPED_DIR` 及其任意深度的子路径时，将相对路径透明路由到底层存储：
    - 默认通过 SAF `DocumentFile` 与 `ContentResolver` 完成列举、读取、写入、建目录与删除（配目录索引缓存缓解 `DocumentFile` 频繁 Binder IPC 开销）。
    - 当设备已授予直接文件路径访问权限且路径可解析为标准文件系统路径时，自动切换至原生 `java.io.File` 通道，提升大目录浏览与大文件传输吞吐。

### 4.3 ROOT 模式三大映射方式

#### 1. SMB 映射
- **目录树构建**：服务启动时在应用受控运行目录（`/data/local/tmp/transport_smb/mnt`）按配置页结构创建普通虚拟文件夹，并为每个 `MAPPED_DIR` 创建指向底层真实物理路径（`/storage/emulated/0` 自动映射为 `/data/media/0` 绕过 FUSE）的符号链接，配合 Samba `follow symlinks` 与 `wide links` 透明穿透，避免 `mount`/`umount` 影响 Android 系统存储挂载树。
- **SMB2/3 服务与端口**：内置 `arm64-v8a` 完全静态编译的 Samba `smbd`（`jniLibs/arm64-v8a/libtransport_smb.so`），通过 `libsu` 以 root 权限直接监听 TCP 445 端口并动态生成 `smb.conf` 与 `smbpasswd`（支持只读/读写、匿名与 NTLMv2 账号密码），停服时按 PID 文件精准终止进程并清理临时符号链接树。

#### 2. mDNS 映射
- 获取 `WifiManager.MulticastLock`，使用 `JmDNS.create(hotspotInetAddress, hostName)` 显式绑定热点网卡 IP，发布主机名（如 `transport.local`）及 `_ftp._tcp.local.`（或 `_smb._tcp.local.`）服务记录。
- 利用 ROOT 权限补充热点网卡的组播路由与防火墙放行（如 `ip route replace 224.0.0.0/4 dev <ap_iface>`、`iptables` 放行 UDP 5353），提升 Windows 客户端在热点网络下的 `.local` 解析成功率。
- 电脑端直接通过 `ftp://<主机名>.local:<端口>` 访问。

#### 3. 固定 IP 地址映射
- 热点开启后识别实际热点接口名 `<ap_iface>`（如 `ap0` / `wlan1` / `swlan0`）并从 `/data/misc/net/rt_tables` 读取 `local_network` 路由表 ID。
- 通过 `libsu` 按序执行 `ndc interface clearaddrs`、`ndc interface setcfg <ap_iface> <fixed_ip> 24 up` 及 `ip route replace <subnet>.0/24 dev <ap_iface> table <local_table>`，同步更新接口地址与 `netd` 路由状态，使热点网关稳定为配置地址（如 `192.168.43.1`）。
- 随后启动绑定到该固定 IP 的传输服务（支持将 21 端口通过 `iptables` 转发至服务端口），停服时清理转发规则。

---

## 5. 省电策略厂商跳转设计

采用策略表驱动设计，按 `Build.MANUFACTURER` / `Build.BRAND`（转小写）匹配候选 `ComponentName` 列表，逐个尝试 `startActivity` 并用 `try-catch` 保护：
- **小米 / Redmi / POCO**：`com.miui.powerkeeper/.ui.HiddenAppsConfigActivity` → `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity`
- **华为 / 荣耀**：`com.huawei.systemmanager/.startupmgr.ui.StartupNormalAppListActivity` → `com.huawei.systemmanager/.optimize.process.ProtectActivity`
- **OPPO / 一加 / realme**：`com.coloros.powercalculator/.backgroundapp.BackgroundAppDetailActivity` → `com.coloros.safecenter/.permission.startup.StartupAppListActivity`
- **vivo / iQOO**：`com.vivo.abe/com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity` → `com.vivo.permissionmanager/.activity.BgStartUpManagerActivity`
- **三星**：`com.samsung.android.lool/com.samsung.android.sm.ui.battery.BatteryActivity`
- **通用兜底**：`Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` → `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` → 全部失败时弹出 `AlertDialog` 引导用户手动设置“无限制”。

---

## 6. 权限与清单规划

`AndroidManifest.xml` 中需声明的核心权限：
- 网络与状态：`INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_MULTICAST_STATE`
- 前台服务与通知：`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS`（Android 13+ 运行时申请）
- 省电白名单：`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
- 存储访问：声明 `MANAGE_EXTERNAL_STORAGE` 并在每次进入应用时检测引导授权，已授权时优先使用原生 `java.io.File` 通道以提升目录遍历与传输性能；未授权时仍可通过 SAF 持久化 URI 权限访问所选目录。

---

## 7. 开发实施顺序

1. **工程与主题脚手架**：配置 AGP 9 + Compose Compiler + Material 3 + Navigation + `BUILD_TIME_CST`，完成 Edge-to-Edge 底部三 Tab 框架与浅蓝纸飞机向心呼吸图标。
2. **配置页与虚拟目录树**：实现虚拟目录模型持久化、SAF 文件夹选择与真实路径解析、普通/映射文件夹差异化列表与面包屑路径栏。
3. **热点监听与常规 FTP 模式**：实现 `HotspotMonitor`、`TransportForegroundService` 及 Apache MINA FtpServer 虚拟文件系统适配，打通主页启停与热点关闭自动停服闭环。
4. **设置页交互与省电/Root 检测**：实现运行模式卡片（含厂商省电跳转与兜底弹窗）、映射方式卡片与关于卡片。
5. **ROOT 模式三大引擎**：依次接入 `libsu`、固定 IP 路由同步、mDNS 热点组播广播、SMB2/3 二进制与 `mount --bind` + `iptables` 445 端口转发及停服清理机制。
