# AGENTS.md — TVBox AI 模型全局工程手册与同步契约

> 本文件是 TVBox 双端同源工程的主手册。所有开发者和 AI Agent 在编码、排查或重构前必须通读。

---

## 0. 铁律：代码与本文档强同步

**任何代码修改均须在任务结束或提交前检查并同步更新 `AGENTS.md`；涉及深层架构时同步更新 `ARCHITECTURE.md`。**

必须同步的变动：文件或模块增删、改名与移动；路由、底栏及旋转；Room 实体、DAO 与版本；构建变体、包名、SDK、依赖、原生参数及产物；爬虫、播放、下载、局域网服务。JNI、DEX、权限等通用兼容性崩溃修复须补充至第 2 节。

> **体积约束**：`AGENTS.md` 必须 **< 22 KB**，避免规则加载器截断。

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
TvBox/
├── AGENTS.md / CLAUDE.md             # 工程手册及引导入口
├── ARCHITECTURE.md                   # 架构拓扑与子系统方案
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
        │   └── SubscriptionLoader.kt # IO 读取 HTTP、clan、本地文档，主 JAR 校验加载及 TXT/M3U/JSON 频道列表
        ├── catvod/crawler/
        │   ├── JarLoader.java        # Java 爬虫 JAR 加载器（含主线程安全 Init.init 调用与 ExternalSpiderBridge）
        │   ├── JsLoader.java         # QuickJS 爬虫加载器
        │   └── DexPackageRemapper.java # 基于 smali-dexlib2 的 DEX 包名动态重映射器（仅用于 jsapi.jar）
        ├── cache/ & data/            # Room v4 数据库层 (KSP 编译)
        │   ├── AppDataBase.java      # RoomDatabase 定义 (当前 version = 4)
        │   ├── AppDataManager.java   # 数据库单例、MIGRATION_1_2..3_4、独立备份快照库
        │   ├── LocalBackup.kt        # 备份校验和事务恢复；保留本机缓存与下载，不关闭正在使用的 Room
        │   ├── DownloadTaskEntity.kt # 离线下载任务实体 (vod_download 表：直链/HLS 状态、字节数、分片进度、请求头、本地路径)
        │   ├── DownloadTaskDao.kt / CacheDao.java # 下载 Flow、删除行数、批查已看
        │   └── RoomDataManger.java   # 观看历史 (VodRecord)、收藏 (VodCollect)、网盘 (StorageDrive) 业务封装
        ├── download/                 # 离线缓存下载引擎
        │   ├── DownloadTransfer.kt   # 探测限 1 KiB，索引限 4 MiB；校验 206/416、文件转正及离线分片完整性
        │   ├── DirectDownload.kt     # Range 并发、顺序写入连续断点，版本/范围异常回退单路
        │   ├── DownloadPolicy.kt     # 播放优先、限速和动态并发；短读及临时网络故障最多重试2次
        │   ├── OfflineFiles.kt       # 限定任务目录、拒绝链接、确认删除
        │   ├── EpisodeHistory.kt     # 续播键和独立完播标记，兼容在线/本地
        │   ├── OfflineDownloadManager.kt    # 无头解析/鉴权刷新；最多2任务，每集1–8路（默认4）；HLS选流、去广告、KEY/MAP、分片续传
        │   └── DownloadForegroundService.kt # Android 前台通知服务 (dataSync)，实时显示网速与进度，空闲自动销毁
        ├── event/
        │   └── AppEventBus.kt        # 全局协程 SharedFlow 事件总线（替代 EventBus）
        ├── player/
        │   ├── engine/
        │   │   ├── ExoPlayerEngine.kt    # 共享播放器：小窗/全屏无缝切换、多音轨/字幕、6种缩放、SOCKS5 重试
        │   │   ├── LiveQuality.kt        # 直播默认最高档，可自动或手选；换台清除视频覆盖，隔离点播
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
        │   ├── SearchViewModel.kt / SiteSearch.kt / SearchResults.kt # 搜索会话、限流、跨站聚合
        │   ├── SubtitleViewModel.java    # 在线字幕搜索 ViewModel
        │   └── drive/                    # 本地存储、WebDAV、Alist v2/v3 网盘目录浏览 ViewModel
        └── ui/compose/
            ├── theme/TvBoxTheme.kt       # 7 套主题、壁纸、双端密度；TV 低配置模式关闭壁纸和缩放，保留焦点，Coil 小图限并发
            ├── components/TvBoxComponents.kt # TvFocusableSurface、TvActionButton、TvChannelTab、TvFilterChip、MediaPosterCard、TvAdaptiveDialog（居中/选集侧栏或底栏）、QrCodeImage
            ├── dialogs/ComposeFileChooserDialog.kt # 纯 Compose 本地文件/目录选择器，IO 异步列目录
            ├── dialogs/SourceDialogs.kt # 双端地址输入、系统文档/本地目录选择、扫码、点播历史及加载反馈
            ├── image/TvBoxCoilLoader.kt  # 支持 DoH、@Referer/@Headers 防盗链、Base64 图片与 RGB_565 限流的 Coil 3 加载器
            ├── navigation/
            │   ├── AppRoutes.kt          # 路由及 NavSessionStore（VodInfo、直链参数、详情预热标题海报）
            │   └── AppNavHost.kt         # 手机5 Tab，详情进缓存为二级页。非首页用page，内部返回优先，手势提交才退栈
            └── screens/                  # 全量 Compose 业务页面
                ├── TvHomeScreen.kt       # TV HOME：默认直播，与TV_VOD并列；记忆焦点，直进直播不等点播；src/tv/assets插画
                ├── HomeScreen.kt / HomeBrowseViewModel.kt # 手机首页/TV点播左栏；单站分页、筛选、目录、位置及焦点记忆
                ├── DetailScreen.kt       # 小窗/全屏、14s 超时与换源、横滑/选集墙、批量缓存
                ├── VodPlayScreen.kt      # 独立全屏与小窗共用 VodPlaybackSession / EpisodeRequest
                ├── NextEpisodePreload.kt # 片尾缓冲足时预读本地；空闲非计费网络仅同域直链预热，不解析或切源
                ├── LivePlayScreen.kt     # TV确定先显4秒信息栏再开台表，INFO刷新，返回收起；右上角台号，仅手机有键盘
                ├── SearchScreen.kt       # 历史与热播词、聚搜（TV 6×6 键盘+4列结果；手机3列）
                ├── FastSearchScreen.kt   # 按站点分栏快速聚搜页
                ├── SearchResultsContent.kt # 普通与快速搜索共用，聚合同片后手动选源，失败不自动换站
                ├── DownloadScreen.kt / CompletedDownloads.kt # 下载队列、已看和跨剧批量删除
                ├── DownloadFilesDialog.kt / DownloadPresentation.kt # 目录浏览、路径复制和剩余时间估算
                ├── DownloadThreadSettings.kt # 设置与缓存页共用；任务启动/恢复读 Hawk
                ├── OfflinePlaylist.kt    # 同站同片同线路按原序离线连播，前后集跳过缺损
                ├── MobileMineScreen.kt   # 我的：历史/收藏/缓存、续看、订阅/网盘/推送/设置
                ├── DriveScreen.kt        # 本地/WebDAV/Alist、同名字幕和连播
                ├── ToolsScreens.kt       # 历史、收藏、推送与应用
                └── SettingScreen.kt      # 源、播放、界面、网络和备份恢复
```

---

## 4. 核心业务数据流与设计约定

1. **首页启动与换源链路**：
   `AppNavHost` 共享 `SubscriptionViewModel`：启动、手输、历史、扫码和本地文件统一走 `SubscriptionLoader` ➔ IO 读取解密 ➔ `ApiConfig.loadConfig` 解析独立候选 ➔ 有主 JAR 时调用 `loadJar` ➔ `activate` 后保存地址与历史。取消或手动切换失败保留原配置。`HomeScreen` 观察配置实例及站点 key，每次 `getSort` / `getList` 用独立 LiveData，`observeForever` 与移除观察者配对；分类、推荐分阶段反馈，旧回调不得覆盖新站点。
   单文件用 `OpenDocument` 持久化只读授权。本机 `clan://localhost/路径` 与旧 `./`、`file://` 由用户授权后直接读主存储，配套资源用实际代理端口；局域网 `clan://主机:端口/路径` 走对端 `/file/`。配置内 `clan://目录/文件` 相对该服务根，`./` 相对配置目录；直播代理 ext 解码后也按原源解析。历史保留原始入口地址。
   分类翻页成功才推进，18 秒超时重试原页。`TxtSubscribe` 读 TXT/M3U/JSON 内联 lives，拒绝 HLS 清单。`util/live/LiveChannelGuide.kt` 合并 `app/src/main/assets/live.json`、点播自带和独立直播，统一编号、同台合线，循环跳过未解锁组，数字直达先验密。
   `web+https://` 选台由 `PlayUrlResolver` 用系统 WebView 取当次 HTTPS HLS 交 Media3，不存直链。切台、交接、离页撤销解析并核验代次与所有者。`util/live/CctvSchedule.kt` 查北京时间节目单；官网明确限播才提示，保留台号，节目交接重试。
2. **搜索、详情与会话隔离**：
   普通、快速和详情换源共用 `searchSites`，5 并发、单站 12 秒、含排队 30 秒。只取消本批请求，禁止全局 `stopAll`。按配置、关键词、勾选站点及请求序号隔离；显式全不选不等于未设置。`getDetail` 用独立 LiveData 兼作请求标记；爬虫单次 12 秒、快速失败重试一次；3 秒提示换源、14 秒 UI 超时，切换和退出时撤销旧请求，读 Room 后复核代次。
   点播先在 IO 按 `buildTaskId(站点,影片,线路,原下标)` 查 Room，核验完成态、文件及 HLS 分片/KEY/MAP。命中直接内播 `file://`，沿用在线进度，不动代理；缺失或异常回退原解析。切集/离页撤销旧查询并核对所有者与代次。
   进度只归已装入、READY 且已定位的媒体；每 3 秒及暂停、切换、离页时串行 IO。下载页按路径续播；片尾与播完只处理一次。目标缺失不可误播首集。
   下载解析不写播放代理或停 P2P。缓冲不足撤销下载自己的请求并排队，播放稳定时单路限速。删除须锁定 ID、复核状态与确认快照、等写入退出，清理并核实目录消失后才删记录；在播、存储异常或失败保留记录。
   备份与恢复均在 IO 执行，先校验私有副本再事务导入，禁止外部数据库覆盖本机库。恢复成功重建任务栈而非杀进程；`MainActivity` 按实例标记保护新页面播放器及远控服务。
3. **手机竖屏与全屏视频动态旋转约定**：
   点播、直播或详情全屏通过 `DisposableEffect` / `LaunchedEffect` 调用 `MainActivity.setLandscapeFullscreen(activity, true)`，退出或销毁传 `false` 恢复竖屏与系统栏。手势避开系统边缘，锁屏时返回先解锁。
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
