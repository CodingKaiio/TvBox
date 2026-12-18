# AGENTS.md — TVBox AI 模型全局工程手册与同步契约

> **致所有进入本仓库的 AI 模型 / Coding Agent（必读）**：
> 本文件是 **TVBox 双端同源工程（TV 横屏极光版 + 手机竖屏移动版）** 的最高优先级行动指南与架构真相源（Single Source of Truth）。开始任何编码、排查或重构前，请先通读本文件。

---

## 0. 铁律：代码与本文档强同步契约（Mandatory Doc-Code Sync Rule）

**任何模型或开发者在本项目中完成代码修改后，在结束任务或提交代码前，必须检查并同步更新本文件 `AGENTS.md`（若涉及深层架构图变更，同步更新 `ARCHITECTURE.md`），确保文档与代码 100% 实时对应！**

### 触发同步更新的场景清单（只要命中任一项，必须改本文档）：
1. **文件/目录变动**：新增、删除、重命名或移动了 Screen、Component、Engine、DAO、Service、工具类或模块。
2. **路由与页面变动**：修改了 `AppRoutes.kt`、`AppNavHost.kt` 导航栈、手机底栏 Tab 或横竖屏切换策略。
3. **数据库结构变动**：新增/修改了 Room `@Entity` / `@Dao`，或递增了 `AppDataBase.java` 的 `version`（当前为 **`v4`**）。
4. **构建与包名变动**：修改了 `app/build.gradle` 中的 `productFlavors`、SDK 版本、依赖库、`.so` 编译参数或产物命名规则。
5. **核心链路变动**：修改了爬虫加载（`JarLoader` / `JsLoader` / `:quickjs`）、播放解析（`PlayUrlResolver` / `ExoPlayerEngine`）、离线下载（`OfflineDownloadManager`）或局域网服务（`9978` / `12345` 端口）。
6. **新踩坑与红线沉淀**：修复了具有普适警示意义的兼容性崩溃（如 JNI、DEX 类加载、Android 高版本权限限制），必须补充到下方「第 2 节：架构与兼容性红线」。

> **体积约束**：保持 `AGENTS.md` 总大小 **< 22 KB**，确保各类 AI Agent 的 `always_on` 规则加载器能将全文完整注入上下文而不发生截断。

---

## 1. 工程速览与编译/安装命令

### 1.1 双渠道 × 双 ABI 矩阵（同源双端、同机并存）
工程包含 3 个 Gradle 模块：`:app`（主工程）、`:quickjs`（C/C++ 源码编译 QuickJS 引擎）、`:xwalk`（可选网页嗅探内核扩展）。
`app/build.gradle` 采用 `flavorDimensions = ["mode", "abi"]`：

| 维度组合 (`mode` + `abi`) | `applicationId` | 应用名 | 默认屏幕方向 & 密度策略 | 适用设备 |
| :--- | :--- | :--- | :--- | :--- |
| **`tvArm64`** / **`tvArmeabi`** | `com.quick.tvbox` | `TVBox` | `sensorLandscape` 沉浸全屏；`min(w/960, h/540)` 大屏等比缩放 (`IS_MOBILE=false`) | 智能电视、电视盒子、投影仪（云视听极光风格 D-Pad 交互） |
| **`mobileArm64`** / **`mobileArmeabi`** | `com.quick.tvbox.mobile` | `TVBox 移动版` | 默认 `portrait` 竖屏保留状态栏，全屏视频自动切横屏沉浸；原生像素密度 (`IS_MOBILE=true`) | Android 手机、平板（腾讯视频风格竖屏 5-Tab 触控 + 离线缓存） |

- **同机并存机制**：`AndroidManifest.xml` 中 `FileProvider` 使用 `${applicationId}.fileprovider`，本地代理端口冲突时 `ControlManager` 自动从 `9978` 递增并在 `PlayUrlResolver` 中动态重写映射，因此 **TV 版与手机版可在同一台设备上同时安装运行零冲突**。
- **SDK 与工具链**：`minSdk 23` / `compileSdk 37` / `targetSdk 37` | AGP `8.10.1` | Gradle `8.11.1` | Kotlin `2.1.0` + **KSP** | **JDK 17** | NDK `28.1.13356709`（全量 `.so` 16 KB 页对齐）。

### 1.2 标准编译与 ADB 调试命令
> **硬性要求**：修改任何公共代码后，**必须同时编译验证 `tv` 与 `mobile` 两个渠道**，确保双端零编译错误、零回归！

```bash
# JDK 17；Release 共用仓库外密钥（见 README），禁用调试签名兜底
./gradlew testTvArm64DebugUnitTest testMobileArm64DebugUnitTest
./gradlew assembleTvArm64Debug assembleMobileArm64Debug
./gradlew :app:assembleRelease # 四包用 apksigner 核对 v1/v2/v3 及证书一致

# 产物：app/build/outputs/apk/<渠道与ABI>/<构建类型>/TVBox_<构建类型>-<渠道>-<ABI>.apk

# 3. ADB 安装与启动（手机版 / TV 版）
adb install -r -t app/build/outputs/apk/mobileArm64/debug/TVBox_debug-mobile-arm64.apk
adb shell am start -n com.quick.tvbox.mobile/com.quick.tvbox.MainActivity

adb install -r -t app/build/outputs/apk/tvArm64/debug/TVBox_debug-tv-arm64.apk
adb shell am start -n com.quick.tvbox/com.quick.tvbox.MainActivity
```

---

## 2. 绝对不可破坏的架构与二进制兼容红线（Hard Red Lines）

### 红线 1：严禁对外部 `csp.jar` 做 DEX 包名重映射（保护 `DexNative` JNI 加固壳）
- 全网大量第三方订阅源下发的 `csp.jar` 内置 C++ `.so` 加固壳（如 `com.github.catvod.spider.DexNative`），其原生代码在 `JNI_OnLoad` / 静态初始化时硬编码调用 `env->FindClass("com/github/catvod/spider/DexNative")` 并通过 `InMemoryDexClassLoader` 内存解密加载继承自 `com.github.catvod.crawler.Spider` 的爬虫类。
- **规则**：
  1. **严禁删除或重命名** `app/src/main/java/com/github/catvod/crawler/Spider.java` 与 `SpiderDebug.java`（仅此 2 个宿主二进制 ABI 桥接类）。
  2. `JarLoader.java` 加载 `csp.jar` 时**必须直接加载只读原文件（`jarFile.setReadOnly()`）**，严禁经过 `DexPackageRemapper` 改写字节码，统一由 `JarLoader.ExternalSpiderBridge` 零开销桥接至内部 `com.quick.tvbox.catvod.crawler.Spider`。
  3. `DexPackageRemapper.java` **仅用于 `JsLoader.java`** 动态重映射外部 `jsapi.jar` 中的 `com.whl.quickjs.*` 引用至 `com.quick.tvbox.quickjs.*`。
  4. `app/proguard-rules.pro` 保留双 CatVod 契约、QuickJS、`util.js`、`@Function`/`@ContextSetter`/`@JSMethod`、`cache` 与 `data` 下 Room 数据库及实现。发版查两端 mapping。
  5. 设置清理仅用 `FileUtils.cleanTemporaryCache`（IO），跳过 `catvod_csp`、`catvod_jsapi`、`offline_downloads` 和链接，不碰 filesDir 主/子 JAR。活跃缓存走各自清理 API。

### 红线 2：`:quickjs` 必须锁定 `2021-03-27` (`BC_VERSION = 1`) 且满足 64 位与 16 KB 页对齐
- 内置 `app/src/main/assets/js/lib/*.js` 及在线 `//DRPY`、`//bb` 站点均使用 QuickJS `2021-03-27` 预编译字节码（头版本号 `BC_VERSION = 1`，未开启 `CONFIG_BIGNUM`）。**严禁升级 `:quickjs` C 引擎至高版本 `BC_VERSION` 或开启 `CONFIG_BIGNUM`**，否则所有预编译 JS 爬虫将解析失败或触发 `SIGSEGV`。
- `quickjs/src/main/native/quickjs_wrapper.cpp` 铁律：
  - 64 位 ARM64 下 `JS_MKVAL(tag, val)` 必须对 32 位负载做无符号零扩展，严禁将 `JS_VALUE_GET_PTR(JS_EXCEPTION)` 强转为指针返回；
  - `jsModuleLoaderFunc` 任何异常分支必须返回 `nullptr`；`jsModuleNormalizeFunc` 必须使用 `js_strdup(ctx, ...)` 拷贝后再 `ReleaseStringUTFChars`。
- `quickjs/CMakeLists.txt` 必须保留 `-Wl,-z,max-page-size=16384` 以满足 Android 15~17 的 16 KB 页对齐强制要求。

### 红线 3：纯 Jetpack Compose + 单 Activity + 纯 Media3 ExoPlayer 架构
- **UI 层**：全应用唯一 Activity 为 `MainActivity.kt`，全量 UI 使用 Jetpack Compose + Navigation Compose。**严禁新增任何 XML Layout、Fragment、`DataBinding`、`ViewBinding` 或传统 `Dialog`/`RecyclerView`**。
- **事件与异步**：全局事件统一走 `AppEventBus.kt` (`SharedFlow`)，持久化监听统一走 Room `Flow` DAO + `Hawk`。**严禁重新引入 `org.greenrobot:eventbus`、`kotlin-kapt` 或 `AndServer`**（局域网 HTTP 服务统一基于 `NanoHTTPD`）。
- **播放器层**：唯一内置播放内核为 **AndroidX Media3 ExoPlayer `1.8.0` + `nextlib-media3ext` (FFmpeg 软解音轨)**。**严禁引入 IJKPlayer、阿里云播放器或 DKPlayer**。
- **主线程网络禁忌**：弹幕（`Parser.java` / `ComposeDanmakuOverlay`）、字幕、M3U8 净化等涉及 `OkGo.execute()` 的同步请求**必须在 `Dispatchers.IO` 后台执行**，严禁在 Compose UI 主线程直接调用。

### 红线 4：Room 数据库升级必须递增版本号并提供无损 `Migration`
- 当前数据库 `AppDataBase.java` 版本为 **`version = 4`**（包含 `Cache`、`VodRecord`、`VodCollect`、`StorageDrive`、`SearchHistory`、`DownloadTaskEntity` 共 6 张表）。
- 任何表结构变更必须在 `AppDataBase.java` 递增 `version`，并在 `AppDataManager.java` 中编写对应的 `MIGRATION_X_Y` 注册到 `.addMigrations(...)`，防止老用户升级崩溃或丢失收藏/下载记录。

---

## 3. 代码目录与核心文件全景地图

```text
/Volumes/Vault/TvBox
├── AGENTS.md                         # [本文档] AI 模型必读工程手册与强同步契约
├── CLAUDE.md                         # Claude Code 自动引导入口（指向 AGENTS.md）
├── ARCHITECTURE.md                   # 架构拓扑图与子系统技术方案详述
├── app/build.gradle                  # mode(tv/mobile) × abi(arm64/armeabi) 构建变体与依赖定义
├── quickjs/                          # QuickJS 2021-03-27 C/C++ 原生源码模块 (com.quick.tvbox.quickjs.**)
├── xwalk/                            # XWalkView 扩展嗅探模块
└── app/src/main/java/
    ├── com/github/catvod/crawler/    # [红线保留] 仅含 Spider.java & SpiderDebug.java 两个外部 JAR ABI 桥接类
    └── com/quick/tvbox/
        ├── MainActivity.kt           # 唯一单 Activity：动态横竖屏旋转(setLandscapeFullscreen)、沉浸系统栏、PiP、通知栏/广播路由分发
        ├── base/App.java             # Application 初始化（Hawk、OkGo、Room、ControlManager:9978、WebController:12345、P2P）
        ├── api/
        │   ├── ApiConfig.java        # AES/Base64 解密、候选订阅解析与激活、爬虫/站点/解析接口及直播分组管理
        │   ├── ClanAddress.kt        # 本机及局域网 clan 地址、旧版目录引用、嵌套资源与路径编码
        │   └── SubscriptionLoader.kt # IO 读取 HTTP、clan、本地文档，主 JAR 校验加载及 TXT/M3U 频道列表
        ├── catvod/crawler/
        │   ├── JarLoader.java        # Java 爬虫 JAR 加载器（含主线程安全 Init.init 调用与 ExternalSpiderBridge）
        │   ├── JsLoader.java         # QuickJS 爬虫加载器
        │   └── DexPackageRemapper.java # 基于 smali-dexlib2 的 DEX 包名动态重映射器（仅用于 jsapi.jar）
        ├── cache/ & data/            # Room v4 数据库层 (KSP 编译)
        │   ├── AppDataBase.java      # RoomDatabase 定义 (当前 version = 4)
        │   ├── AppDataManager.java   # 数据库单例、MIGRATION_1_2..3_4、独立备份快照库
        │   ├── LocalBackup.kt        # 备份校验和事务恢复；保留本机缓存与下载，不关闭正在使用的 Room
        │   ├── DownloadTaskEntity.kt # 离线下载任务实体 (vod_download 表：直链/HLS 状态、字节数、分片进度、请求头、本地路径)
        │   ├── DownloadTaskDao.kt    # 离线下载响应式 Flow DAO
        │   └── RoomDataManger.java   # 观看历史 (VodRecord)、收藏 (VodCollect)、网盘 (StorageDrive) 业务封装
        ├── download/                 # 离线缓存下载引擎
        │   ├── DownloadTransfer.kt   # 探测限 1 KiB，索引限 4 MiB；校验 206/416、文件转正及离线分片完整性
        │   ├── DirectDownload.kt     # Range 并发、顺序写入连续断点，版本/范围异常回退单路
        │   ├── OfflineDownloadManager.kt    # 无头解析/鉴权刷新；最多2任务，每集1–8路（默认4）；HLS选流、去广告、KEY/MAP、分片续传
        │   └── DownloadForegroundService.kt # Android 前台通知服务 (dataSync)，实时显示网速与进度，空闲自动销毁
        ├── event/
        │   └── AppEventBus.kt        # 全局协程 SharedFlow 事件总线（替代 EventBus）
        ├── player/
        │   ├── engine/
        │   │   ├── ExoPlayerEngine.kt    # 全局共享单例 ExoPlayer（支持详情小窗 ↔ 全屏零黑屏无缝切换、多音轨/字幕轨道、6种缩放、SOCKS5 代理重试）
        │   │   ├── MediaCacheManager.kt  # 512MB SimpleCache + DefaultDataSource（同时支持在线 HTTP 与离线 file:// local_index.m3u8）
        │   │   ├── PlayUrlResolver.kt    # 统一播放地址解析管线（P2P / 迅雷磁力 / Spider playerContent / 4类 ParseBean / 无头 WebView 嗅探 / M3U8 去广告 / 代理端口自适应映射）
        │   │   └── PlaybackService.kt    # Media3 MediaSessionService 后台音频播放服务
        │   ├── compose/
        │   │   ├── ComposeVideoPlayer.kt # 视频渲染、手势、字幕与弹幕
        │   │   ├── VodPlayerControls.kt  # 小窗/全屏共用主控、进度、选集及倍速入口、TV 焦点
        │   │   ├── EpisodeSelector.kt    # 横滑/选集墙/面板共用分组，按浏览线路与原下标标记已缓存
        │   │   ├── VodTransport.kt / VodSeek.kt # 按媒体代次隔离；左退右进，短按跳转、长按变速，松开复原
        │   │   └── VodPlayerOsd.kt       # 全屏选集/解析/音轨/字幕/弹幕/片头尾/外部播放
        │   ├── danmu/Parser.java         # B 站 XML 弹幕解析器（由 IO 协程拉取后解析）
        │   └── exo/MyHlsExtractorFactory.java # 兼容伪装 PNG/BMP 头非标 TS 切片的自定义 HLS 提取器
        ├── server/
        │   ├── ControlManager.java & RemoteServer.java # 9978 端口 NanoHTTPD 扫码远控、/proxy 本地代理、/m3u8 去广告、/dash 代理
        │   └── WebController.kt          # 12345 端口 NanoHTTPD 局域网快捷投屏服务
        ├── viewmodel/
        │   ├── SubscriptionViewModel.kt # 导航宿主共享的点播换源、加载/取消/错误、历史与选站状态
        │   ├── SourceViewModel.java      # 站点分类/列表/详情调度、搜索数据解析
        │   ├── SearchViewModel.kt / SiteSearch.kt # 导航条目搜索状态、按请求并发和超时控制
        │   ├── SubtitleViewModel.java    # 在线字幕搜索 ViewModel
        │   └── drive/                    # 本地存储、WebDAV、Alist v2/v3 网盘目录浏览 ViewModel
        └── ui/compose/
            ├── theme/TvBoxTheme.kt       # 7 套动态主题配色、壁纸遮罩、LocalIsMobile 提供者、TV 等比密度 / Mobile 原生密度引擎
            ├── components/TvBoxComponents.kt # TvFocusableSurface、TvActionButton、TvChannelTab、TvFilterChip、MediaPosterCard、TvAdaptiveDialog（居中/选集侧栏或底栏）、QrCodeImage
            ├── dialogs/ComposeFileChooserDialog.kt # 纯 Compose 本地文件/目录选择器，IO 异步列目录
            ├── dialogs/SourceDialogs.kt # 双端地址输入、系统文档/本地目录选择、扫码、点播历史及加载反馈
            ├── image/TvBoxCoilLoader.kt  # 支持 DoH、@Referer/@Headers 防盗链、Base64 图片与 RGB_565 限流的 Coil 3 加载器
            ├── navigation/
            │   ├── AppRoutes.kt          # 路由及 NavSessionStore（VodInfo、直链参数、详情预热标题海报）
            │   └── AppNavHost.kt         # 全局导航宿主 + 手机版状态栏安全区 & 底部 5-Tab 导航栏（首页/搜索/直播/缓存/我的）
            └── screens/                  # 全量 Compose 业务页面
                ├── HomeScreen.kt         # 手机横滑精选/TV 焦点片单、续看、推荐/热播/历史及 3/5 列海报
                ├── DetailScreen.kt       # 小窗/全屏、14s 超时与换源、横滑/选集墙、批量缓存
                ├── VodPlayScreen.kt      # 独立全屏与小窗共用 VodPlaybackSession / EpisodeRequest
                ├── LivePlayScreen.kt     # 电视直播页（自动横屏沉浸、三栏分组/频道/EPG 抽屉、遥控器上下换台与数字键选台）
                ├── SearchScreen.kt       # 历史与热播词、聚搜（TV 6×6 键盘+4列结果；手机3列）
                ├── FastSearchScreen.kt   # 按站点分栏快速聚搜页
                ├── DownloadScreen.kt     # 缓存、下载队列、批量选集
                ├── DownloadThreadSettings.kt # 设置与缓存页共用；任务启动/恢复读 Hawk
                ├── OfflinePlaylist.kt    # 同站同片同线路按原序离线连播，前后集跳过缺损
                ├── MobileMineScreen.kt   # 我的：历史/收藏/缓存、续看、订阅/网盘/推送/设置
                ├── DriveScreen.kt        # 本地/WebDAV/Alist 媒体库浏览与同名外挂字幕自动挂载连播页
                ├── ToolsScreens.kt       # HistoryScreen(观看历史)、CollectScreen(我的收藏)、PushScreen(直链磁力播放与远控二维码)、AppsScreen(本机应用)
                └── SettingScreen.kt      # 全局设置中心（数据源/播放解码/界面个性化/网络DoH代理/本地备份恢复）
```

---

## 4. 核心业务数据流与设计约定

1. **首页启动与换源链路**：
   `AppNavHost` 共享 `SubscriptionViewModel`：启动、手输、历史、扫码和本地文件统一走 `SubscriptionLoader` ➔ IO 读取解密 ➔ `ApiConfig.loadConfig` 解析独立候选 ➔ 有主 JAR 时调用 `loadJar` ➔ `activate` 后保存地址与历史。取消或手动切换失败保留原配置。`HomeScreen` 观察配置实例及站点 key，每次 `getSort` / `getList` 用独立 LiveData，`observeForever` 与移除观察者配对；分类、推荐分阶段反馈，旧回调不得覆盖新站点。
   单文件用 `OpenDocument` 持久化只读授权。本机 `clan://localhost/路径` 与旧 `./`、`file://` 由用户授权后直接读主存储，配套资源用实际代理端口；局域网 `clan://主机:端口/路径` 走对端 `/file/`。配置内 `clan://目录/文件` 相对该服务根，`./` 相对配置目录；直播代理 ext 解码后也按原源解析。历史保留原始入口地址。
   分类翻页只在成功后推进，18 秒超时或失败保留列表并重试原页。`TxtSubscribe` 仅接受有效 TXT/M3U 频道，拒绝 HLS 媒体/变体清单。独立直播可绕过点播启动，直播空态直达设置。
2. **搜索、详情与会话隔离**：
   普通、快速和详情换源共用 `searchSites`，5 并发、单站 12 秒、含排队 30 秒。只取消本批请求，禁止全局 `stopAll`。按配置、关键词、勾选站点及请求序号隔离；显式全不选不等于未设置。`getDetail` 用独立 LiveData 兼作请求标记；爬虫单次 12 秒、快速失败重试一次；3 秒提示换源、14 秒 UI 超时，切换和退出时撤销旧请求，读 Room 后复核代次。
   点播先在 IO 按 `buildTaskId(站点,影片,线路,原下标)` 查 Room，核验完成态、文件及 HLS 分片/KEY/MAP。命中直接内播 `file://`，沿用在线进度，不动代理；缺失或异常回退原解析。切集/离页撤销旧查询并核对所有者与代次。
   进度只归已装入、READY 且已定位的媒体；每 3 秒及暂停、切换、离页时串行 IO。下载页按路径续播；片尾与播完只处理一次。下载解析不写播放代理或停 P2P；队列串行调度，删剧仅删确认快照内的已完成项，目标缺失不可误播首集。
   备份与恢复均在 IO 执行，先校验私有副本再事务导入，禁止外部数据库覆盖本机库。恢复成功重建任务栈而非杀进程；`MainActivity` 按实例标记保护新页面播放器及远控服务。
3. **手机竖屏与全屏视频动态旋转约定**：
   凡是进入全屏视频态（`VodPlayScreen`、`LivePlayScreen`、`DetailScreen` 的 `isFullscreen == true`），必须通过 `DisposableEffect` / `LaunchedEffect` 调用 `MainActivity.setLandscapeFullscreen(activity, true)`，并在退出/销毁时调用 `setLandscapeFullscreen(activity, false)` 恢复手机竖屏与系统状态栏。
4. **双模 UI 交互编写规范**：
   - 所有可点击元素优先使用 `TvFocusableSurface`、`TvActionButton`、`TvChannelTab`、`TvFilterChip` 或 `MediaPosterCard`，确保 TV 端遥控器方向键（D-Pad）焦点可见、GPU 缩放流畅不重排，同时手机触屏点击无焦点粘滞。
   - 新增弹窗一律使用 `TvAdaptiveDialog`，其内部已自动根据屏幕宽高做防溢出钳制（兼容手机 360dp 窄竖屏与 TV 宽屏）。
   - 分支布局统一读取 `LocalIsMobile.current`：TV 参考云视听极光（遥控焦点、8/4 列选集墙），手机参考腾讯视频（3 列海报、固定 16:9 小窗、横滑选集）。播放器选集竖屏在底部，横屏在右侧。

---

## 5. 任务结束前自检清单（Pre-Completion Checklist）

每次完成开发或修复任务前，请逐项核对：
- [ ] 是否同时在 **TV 端 (`!isMobile`)** 与 **手机竖屏端 (`isMobile`)** 视角下检查了布局宽度、字号与遥控器焦点可达性？
- [ ] 是否未触碰第 2 节的 4 条红线（外部 `csp.jar` 双类桥接、QuickJS `BC_VERSION = 1`、无主线程同步网络请求、Room 版本迁移）？
- [ ] 是否执行 `./gradlew assembleTvArm64Debug assembleMobileArm64Debug` 验证**双渠道均 `BUILD SUCCESSFUL`**？
- [ ] **【最关键】本次改动是否影响了目录结构、路由、数据库版本、构建配置或核心流程？若是，是否已同步更新本 `AGENTS.md`（及 `ARCHITECTURE.md`）？**
