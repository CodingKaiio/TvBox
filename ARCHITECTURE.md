# TVBox (`com.quick.tvbox` / `com.quick.tvbox.mobile`) 全 Compose + 双端同源（TV 横屏 & 手机竖屏）+ 离线缓存架构文档

> [!IMPORTANT]
> **AI 模型与开发者维护约定**：全局行动指南、4 条不可破坏的兼容红线、文件全景地图及**代码—文档强同步契约**位于根目录 **[AGENTS.md](./AGENTS.md)**。每次修改代码（新增/删除文件、调整路由、升级数据库、变更构建配置或核心流程）后，**必须同步更新 `AGENTS.md` 与本文档**，确保文档与代码 100% 一致。

本文档全面梳理了 **TVBox** 工程模块、双构建渠道（TV 电视横屏版 + Mobile 手机竖屏版）、单 Activity + Jetpack Compose 双模交互体系、纯 Media3 ExoPlayer 播放架构、**直链与 M3U8 全格式离线缓存下载引擎**、爬虫与 QuickJS 原生编译及二进制 ABI 桥接兼容机制、双局域网 HTTP 服务及 Android 17 (`targetSdk 37` + 16 KB 页对齐) 适配规范。

---

## 1. 工程与双渠道技术栈总览

| 维度 | 当前架构配置 | 说明 |
| :--- | :--- | :--- |
| **双模式渠道 (`mode` 维度)** | `tv`：`com.quick.tvbox`（横屏沉浸）<br>`mobile`：`com.quick.tvbox.mobile`（竖屏触控） | 独立包名与桌面名称（`TVBox` / `TVBox 移动版`），**支持在同一台手机/平板上双版本并存安装** |
| **ABI 分包 (`abi` 维度)** | `arm64` (`arm64-v8a`)、`armeabi` (`armeabi-v7a`) | 产物命名：`TVBox_<buildType>-<mode>-<abi>.apk`（如 `TVBox_debug-mobile-arm64.apk`、`TVBox_debug-tv-arm64.apk`） |
| **SDK 版本** | `minSdk 23` / `compileSdk 37` / `targetSdk 37` | 覆盖 Android 6.0 ~ Android 17 |
| **编译与注解体系** | Gradle `8.11.1` + AGP `8.10.1` + Kotlin `2.1.0` + **KSP** | 已彻底移除 `kotlin-kapt`、`DataBinding`、`AndServer` 与全部传统 XML 布局 |
| **UI 与导航架构** | **Single Activity (`MainActivity`) + Jetpack Compose + Navigation Compose** | `tv` 采用 960×540 自适应基准密度与遥控器 D-Pad 焦点缩放；`mobile` 采用原生像素密度、竖屏 3 列海报流、底部 5 Tab 导航栏与视频全屏自动横屏旋转 |
| **通信与持久化** | **`AppEventBus` (`SharedFlow`)** + **Room v4 (`Flow` DAO)** + **Hawk** | Room v4 新增 `vod_download` 离线下载任务表及无损 `MIGRATION_3_4` |
| **图片加载引擎** | **Coil 3 (`TvBoxCoilLoader`)** | 复用带 DoH / Conscrypt SSL 的 `OkHttp3`，支持 `@Referer=`/豆瓣防盗链、`data:` Base64 与 `RGB_565` 低显存直出 |
| **播放器内核** | **纯 AndroidX Media3 ExoPlayer `1.8.0` + NextLib FFmpeg + `MediaSessionService`** | 支持在线流媒体与本地 `file://` 离线重写 M3U8 零网络秒播 |
| **离线缓存下载引擎** | **`OfflineDownloadManager` + `DownloadForegroundService`** | 直链 `Range` 和 HLS 均支持并发、断点续传；每个视频 1–8 路，默认 4 路 |
| **原生库编译与对齐** | NDK `28.1.13356709` + CMake `3.22.1` | `:quickjs` C/C++ (`2021-03-27` `BC_VERSION = 1`) 源码编译，全 APK 所有 `.so` 100% 满足 `>= 16 KB` 页对齐 |

---

## 2. 整体架构拓扑图

```mermaid
flowchart TD
    subgraph Entry["单入口与动态窗口控制层"]
        MA["MainActivity (singleTask + PiP + DeepLink + 动态横竖屏旋转 setLandscapeFullscreen)"]
        RCV["SearchReceiver / DetailReceiver"] --> MA
        HTTP1["RemoteServer :9978 (NanoHTTPD 扫码远控 / proxy:// / m3u8去广告 / dash)"] --> BUS["AppEventBus (SharedFlow)"]
        HTTP2["WebController :12345 (NanoHTTPD 快捷投屏)"] --> BUS
        BUS --> MA
    end

    subgraph UI["Jetpack Compose 双端自适应 UI 层 (TV 横屏 D-Pad + Mobile 竖屏 5-Tab 触控)"]
        NAV["AppNavHost (零转场延迟路由宿主 + Mobile 底部导航栏 & 状态栏安全区)"]
        MA --> NAV
        NAV --> SUB["SubscriptionViewModel：点播换源 / 历史 / 加载反馈"]
        BUS --> NAV
        SUB --> LOADER["SubscriptionLoader：网络、系统文档、clan 目录"]
        LOADER --> CONFIG["ApiConfig：解析候选配置、加载主 JAR、激活"]
        CONFIG --> S1
        NAV --> TVHOME["TV HOME · TvHomeScreen：直播 / 点播 / 常用功能"]
        TVHOME -->|TV_VOD| S1["HomeScreen：TV 左分类 + 4 列点播 / Mobile 3 列首页"]
        TVHOME -->|LIVE| S3
        NAV -->|Mobile HOME| S1
        NAV --> SEARCH["SearchScreen / FastSearchScreen"]
        NAV --> S2["DetailScreen (手机固定小窗+横滑选集 / TV 左右分栏+选集墙) / VodPlayScreen"]
        S2 --> PICKER["EpisodeSelector：小窗与全屏共享选集面板"]
        NAV --> S3["LivePlayScreen (自动横屏沉浸 + 单列频道表 + 右上角台号 + 节目单)"]
        NAV --> S4["DownloadScreen (按剧集归档离线连播 + 实时下载队列) / MobileMineScreen (手机端个人中心)"]
        NAV --> S5["DriveScreen / HistoryScreen / CollectScreen / PushScreen / AppsScreen / SettingScreen"]
    end

    subgraph Core["核心播放、离线下载与爬虫引擎底座"]
        EXO["ExoPlayerEngine (全局共享 ExoPlayer + 多音轨/字幕轨道 + 6种画面缩放)"]
        DLM["OfflineDownloadManager + DownloadForegroundService (直链 Range + M3U8 分片/密钥本地化)"]
        CACHE["MediaCacheManager (全局 512MB SimpleCache + DefaultDataSource 支持 file:// 离线 HLS)"]
        SVC["PlaybackService (Media3 MediaSessionService 后台音频与系统播控通知栏)"]
        RESOLVER["PlayUrlResolver (Spider 解析 + WebView/XWalk 嗅探 + 迅雷磁力 + P2P + M3U8 去广告)"]
        SPIDER["JarLoader (双类 ABI 桥接加密 DexNative JAR) / JsLoader (DexPackageRemapper) + QuickJS 引擎"]
        DB["Room v4 (vod_download / vodRecord / vodCollect / storageDrive / t_search / cache) & Hawk"]
        SEARCH["SearchViewModel / SiteSearch：按导航条目隔离；SearchResults 聚合后手动选源"]
        BACKUP["LocalBackup：独立快照、校验、事务恢复"]
    end

    S1 --> SEARCH
    S2 --> SEARCH
    S5 --> BACKUP --> DB
    S2 --> SESSION["VodPlaybackSession：播放所有权、选集和解析生命周期"]
    DB -->|按站点和影片观察任务| PICKER
    SESSION --> CHECK["EpisodeRequest：IO 查任务并验证本地文件"]
    CHECK --> DB
    CHECK -->|命中 file://，沿用在线进度| EXO
    CHECK -->|无效或缺失| RESOLVER
    RESOLVER --> EXO
    S3 --> EXO
    EXO -->|播放、缓冲及倍速| PRIORITY["PlaybackPriority：暂停、限速、正常"] --> DLM
    DLM --> FILES["OfflineFiles：校验目录、清理磁盘、复核结果"]
    SESSION -->|片尾且缓冲充足| PRELOAD["NextEpisodePreload：优先本地，按条件预热直链"] --> CACHE
    UI --> DLM
    UI --> RESOLVER
    UI --> DB
    DLM --> RESOLVER
    DLM --> DB
    EXO --> CACHE
    EXO --> SVC
    RESOLVER --> SPIDER
```

---

## 3. 包目录结构说明

```text
com.quick.tvbox
├── MainActivity.kt               # 唯一 Activity 宿主（动态横竖屏旋转、沉浸式系统栏控制、PiP、通知栏深链与广播分发）
├── api/                          # 订阅读取、多格式解密、候选配置激活与站点/直播源管理 (SubscriptionLoader, ApiConfig)
├── base/                         # Application 初始化入口 (App)
├── bean/                         # 核心业务数据模型 (VodInfo, Movie, MovieSort, SourceBean, ParseBean, LiveChannel* 等)
├── cache/                        # Room v4 实体与响应式 Flow DAO (DownloadTaskEntity, DownloadTaskDao, VodRecordDao, VodCollectDao 等)
├── catvod/                       # CatVod 爬虫运行时与加密 JAR 桥接器 (JarLoader, JsLoader, DexPackageRemapper, OkHttp)
├── data/                         # Room v4 数据库管理、迁移及快照恢复 (AppDataBase, AppDataManager, LocalBackup)
├── download/                     # 离线调度、分片传输与前台服务 (OfflineDownloadManager, DirectDownload, DownloadTransfer, DownloadForegroundService)
├── event/                        # 协程事件总线 (AppEventBus, RefreshEvent, ServerEvent)
├── player/
│   ├── compose/                  # ComposeVideoPlayer 渲染、字幕与弹幕；VodPlayerControls 播控，EpisodeSelector 选集，VodPlayerOsd 全屏功能
│   ├── danmu/                    # B 站 XML 弹幕解析器 (Parser)
│   ├── engine/                   # 纯 Media3 核心引擎 (ExoPlayerEngine, LiveQuality, MediaCacheManager, PlayUrlResolver, PlaybackService)
│   ├── exo/                      # 自定义非标伪装 TS 容错 HLS 提取器与音轨命名 (MyHlsExtractorFactory, ExoTrackNameProvider)
│   └── thirdparty/               # 外部第三方播放器调起封装 (MXPlayer, ReexPlayer, Kodi)
├── receiver/                     # 外部搜索/详情广播接收器 (SearchReceiver, DetailReceiver, CustomWebReceiver)
├── server/                       # 双局域网 NanoHTTPD 服务 (ControlManager, RemoteServer:9978, WebController:12345)
├── subtitle/                     # 外挂字幕多格式解析与时间轴二分检索 (SubtitleLoader, SubtitleFinder, SRT/ASS/SSA/VTT)
├── ui/compose/
│   ├── components/               # 双模 GPU 焦点缩放卡片、自适应防溢出弹窗 TvAdaptiveDialog、二维码等原子组件
│   ├── dialogs/                  # 双模文件/目录选择器、订阅编辑及加载/历史弹窗 (ComposeFileChooserDialog, SourceDialogs)
│   ├── image/                    # 集成 DoH 与 @Headers/@Referer 防盗链的 Coil 3 加载器 (TvBoxCoilLoader)
│   ├── navigation/               # AppRoutes.kt 内含 NavSessionStore；AppNavHost 负责双端导航
│   ├── screens/                  # 14 个全 Compose 页面 (含新增 DownloadScreen 离线缓存中心与 MobileMineScreen 手机个人中心)
│   └── theme/                    # 7 套动态主题配色、LocalIsMobile 渠道感知与 TV/Mobile 双密度引擎 (TvBoxTheme)
├── util/                         # 工具集（AES 加解密、M3U8 去广告、嗅探规则、DoH、迅雷磁力 Thunder、Jianpian P2P、QuickJS JsSpider）
└── viewmodel/                    # SubscriptionViewModel、SourceViewModel、SearchViewModel、SiteSearch、字幕及网盘 ViewModel
```

---

## 4. 关键技术机制详解

### 4.1 手机竖屏版 (`mobile`) 与电视横屏版 (`tv`) 同源双构建机制
1. **双 Flavor 零回归隔离**：`build.gradle` 定义 `mode` (`tv` / `mobile`) × `abi` (`arm64` / `armeabi`) 双维度：
   - **TV 电视版 (`tv`)**：包名 `com.quick.tvbox`，默认 `sensorLandscape` 全屏隐藏状态栏，采用 `min(widthPx/960f, heightPx/540f)` 电视大屏等比缩放密度。
   - **Mobile 手机版 (`mobile`)**：包名 `com.quick.tvbox.mobile`（`FileProvider` 动态绑定 `${applicationId}.fileprovider`，与 TV 版同机共存零冲突），默认 `portrait` 竖屏并保留原生系统状态栏与标准触控密度。
2. **动态横竖屏无缝切换（`MainActivity.setLandscapeFullscreen`）**：
   - 在手机竖屏版中，浏览首页、搜索、缓存、我的及详情页小窗时保持**竖屏 + 顶部状态栏安全区**；
   - 当用户在 `DetailScreen` 选择小窗全屏按钮、进入 `VodPlayScreen` 或点击底部「直播」Tab 进入 `LivePlayScreen` 时，请求 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` 并隐藏系统栏；退出全屏时恢复竖屏。小窗单击画面仅切换控制器显隐。
   - 手机底栏仅出现在一级 Tab。从详情打开缓存属于二级页，显示返回按钮，避免底栏把「搜索 → 详情 → 缓存」保存成搜索 Tab 的根。设置按分组记忆滚动位置。TV 的 `LocalLowMemoryMode` 由 Hawk 持久化，禁用壁纸和焦点缩放但保留焦点描边，缩小主推荐；Coil 小图限制 160×224、并发 3，避免预先解码整张 Base64 图。手机不启用。
   - **返回手势**：所有页面共用主题壁纸，`NavHost` 的零转场不能阻止预测返回同时绘制两页。非首页路由统一用 `AppNavHost` 内的 `page`，手机在页面内容之前注册 `BackHandler`，仅在返回提交时切页，取消不预加载上一页。页面按钮与手势共用栈顶条目校验，过期回调不能再退一层。弹窗、播放器、直播抽屉和网盘子目录优先处理内部返回；首页和 TV 保持原返回策略。回归时在「我的 → 设置」左右侧滑并停住，检查没有文字叠绘，取消保留设置，提交只回到「我的」。
3. **APK 签名**：四个 Release 变体共用 `signingConfigs.release`，同时启用 v1（Android 6.0）、v2、v3。配置来自仓库外的 `~/.android/tvbox-signing/release.properties`，可用 `TVBOX_SIGNING_PROPERTIES` 指定路径。未配置时阻止 Release 打包，不自动生成密钥，也不回退 Debug 证书。Debug 和 Release 同渠道包名相同、证书不同，不能直接覆盖。发版应核对四个包的证书指纹，并与上一发布版对比。

### 4.2 全格式离线缓存下载引擎（`OfflineDownloadManager`）
1. **无头复用解析嗅探管线**：下载任务启动时后台调用 `PlayUrlResolver` 完成 Spider `playerContent`、VIP `ParseBean` 或无头 WebView 嗅探，获取真实流地址与防盗链请求头（`User-Agent`、`Referer`、`Cookie`）；若断点续传时遇到防盗链 Token 过期（HTTP `401`/`403`/`410`），引擎自动重新解析刷新直链并无缝续传。
2. **双流协议原生离线化**：
   - **并发上限**：`DownloadThreadSettings` 供缓存页和设置页共用，Hawk `download_threads` 保存每视频 1–8 路上限，默认 4。队列串行调度，最多同时传输 2 集。任务启动或恢复时读取设置，取消后等旧任务退出再复用断点。
   - **播放优先**：`ExoPlayerEngine` 在主线程按状态变化和播放时每秒更新 `PlaybackPriority`。解析、缓冲或余量不足时撤销下载自己的请求并重新排队，不改用户暂停状态。在线按倍速折算达到 25 秒或已全缓冲后只保留 1 集 1 路、上限 192 KiB/s，低于 10 秒再让路。本地播放上限 1 MiB/s，暂停或结束后恢复普通调度。只为内置播放器做此判断。
   - **网络重试**：`DownloadConcurrency` 持续低速或失败时缩小窗口，稳定后逐路恢复。短读、IO 异常、408、429 和临时服务端错误最多退避重试 2 次。`readOnWorker` 在取消时中止对应 Call，等读写协程退出；不取消共享客户端的其他请求。
   - **渐进式直链流**：仅在 1 KiB 探测返回匹配的 206 且剩余大于 256 KiB 时启用并发。`DirectDownload` 每路最多占用 1 MiB 分片缓冲，滑动窗口乱序收取、顺序追加到 `.part`，不预分配整个文件。每块校验位置、总长、编码及实际字节数；有强 ETag 或 Last-Modified 时保存 `.part.validator` 并携带 If-Range。版本变化、范围异常回退单路整文件，兼容原有连续断点。200 覆盖重写，416 必须证明非空断点已到末尾。同目录临时文件验长并成功改名后才标完成。
   - **HLS**：下载模式绕开播放器的全局 M3U8/DASH 代理，不停止正在播放的 P2P。206 探测后重取完整清单（上限 4 MiB），选择最高带宽子流，按广告规则处理分片，本地化 KEY/MAP。`downloadConcurrently` 按当前窗口领取缺失分片，串行汇总进度，最后生成引用同目录文件的 `local_index.m3u8`。
3. **前台通知服务与断网零缓冲连播**：
   - 活跃下载期间自动拉起 `DownloadForegroundService`（`dataSync` 类型），通知栏实时展示下载任务数、总进度与实时网速，点击通知直达「离线缓存」页。
   - `DownloadScreen` 将同站、同片、同线路的已完成项按原始下标构成 `OfflinePlaylist`，按任务 ID、下标和路径定位。只在点选或切集时在 IO 完整检查目标，显式点选缺损集不回退首集；底栏上一集/下一集、遥控媒体键和片尾连播按当前顺序跳过缺损项，到边界不循环。只在内置播放器按文件路径续播，不请求线上解析。删剧须确认，只删弹窗快照内仍未变化的已完成任务，不清空下载队列。
   - `DownloadFilesDialog` 在应用内按实际磁盘内容只读浏览并复制路径。`CompletedDownloads` 支持跨剧批量选择；`DownloadPresentation` 按字节或分片进度估时。新完播事件在既有 `cache` 表另记 `watched:<进度键摘要>`，`EpisodeHistory` 分批查询在线和离线键，不拿断点推断已看。Room 仍为 v4。
4. **删除顺序**：`removeEpisode` 在队列中锁定任务 ID，复核已完成快照或未完成状态，暂停并 `cancelAndJoin`，禁止同 ID 重启。`OfflineFiles` 只接受应用 `offline_downloads` 下由站点、影片、线路和原始下标重算的目录，核对已存路径、卷状态和当前播放路径，预检子项并拒绝链接。自底向上删除含临时文件的整集目录，从根目录再次确认不存在后才 `deleteById`。无法确认则保留记录；磁盘与 Room 不是原子事务，残留记录可以再次清理。
5. **临时缓存与持久数据分开清理**：设置页在 IO 调用 `FileUtils.cleanTemporaryCache`，只遍历 `cacheDir` 和可用的 `externalCacheDir` 的子项，保留根目录、`catvod_csp`、`catvod_jsapi`、`offline_downloads`，不跟随符号链接。不遍历 `filesDir` 或 `externalFilesDir`，因此不会移除主/子 JAR 或下载文件。活跃 Coil 内存/磁盘缓存、OkHttp DoH 缓存和 Media3 `SimpleCache` 分别通过 `clear`、`evictAll`、`removeResource` 清理，不递归删除在用的索引。恢复出厂设置是独立操作。

### 4.3 QuickJS `2021-03-27` 字节码对齐与加密 `csp.jar` 二进制 ABI 桥接
1. **QuickJS 原生引擎（`BC_VERSION = 1` + 16 KB 对齐）**：`:quickjs` 模块内置官方 QuickJS `2021-03-27` C 源码，100% 兼容存量预编译字节码库与在线 `//DRPY`、`//bb` 爬虫，开启 `-Wl,-z,max-page-size=16384` 编译输出 `libquickjs-android-wrapper.so`。
2. **原生加密 `csp.jar`（`DexNative` JNI）兼容**：保留宿主二进制 ABI 桥接层 `com.github.catvod.crawler.Spider` 与 `SpiderDebug`。`JarLoader` 只读加载原始 JAR，经 `ExternalSpiderBridge` 桥接，避免破坏原生 `FindClass("com/github/catvod/spider/DexNative")` 及 `InMemoryDexClassLoader` 的类名约定。只有 `jsapi.jar` 使用重映射器。
3. **Release 验证**：`app/proguard-rules.pro` 保留上述桥接层、内部 `catvod`、`quickjs`、`util.js` 和运行时注解。`JSObject` 反射查找的是 `@Function`、`@ContextSetter`，另兼容 `@JSMethod`。`cache` 下的 Room 实体、DAO、生成实现及 `data` 下的 `RoomDatabase` 子类保留原名和成员。两端 `assemble…Release` 后检查 `app/build/outputs/mapping/<变体>/` 的 `configuration.txt`、`mapping.txt` 和 `seeds.txt`；构建成功不能代替脚本运行验证或正式签名。

### 4.4 订阅切换与本地文件
1. 首页、设置、手机「我的」共享导航宿主的 `SubscriptionViewModel`。手输、历史、推送和本地文件直接发起请求；后一次取消前一次。`SubscriptionLoader` 在 IO 线程读取、解密并创建独立的 `ApiConfig` 候选，按需校验、加载主 JAR。手动加载失败或取消不提交候选，保留已生效地址和历史。启动时网络不可用可回退到该地址的配置缓存；混合订阅启动时主 JAR 失败会提示降级。
2. 激活后设置页直接显示站点及解析接口。手机首页或电视点播页按配置实例和站点 key 请求分类；`SourceViewModel` 为每次请求单独返回 LiveData，分类与推荐可先后到达。切换请求时移除旧观察者，分类和推荐各有 18 秒超时提示。
3. 「本地文件」使用系统 `OpenDocument` 持久化单文件授权；带同目录脚本、JAR 时使用「本地目录」或直接输入 `clan://localhost/TVBox/config.json`。本机未授权时由用户点「授权并加载」，返回后继续原请求。扫码推送本身不会触发系统授权。失败不替换生效配置。
   - `ClanAddress` 每次按原始订阅和实际代理端口建立解析上下文。入口 `clan://localhost/路径`、旧版 `./路径`、`file://路径` 映射到主存储，配置和直播列表在 IO 线程校验规范路径后直接读；关联资源走 `ControlManager` 当前端口的 `/file/`，不硬编码 9978。`clan://主机:端口/路径` 使用对端 HTTP 文件服务，不要求客户端拥有本机文件权限。
   - 解密后处理 JSON 字符串值与嵌套 `ext`。`clan://目录/文件` 以对应文件服务根目录为基准；`./` 和 `../` 相对当前配置目录；显式 IP 或带端口的主机单独解析。旧式直播 `proxy://...&ext=...` 在 URL/Base64 解码后复用原订阅的根，TXT / M3U 频道地址在验证前展开。网页文件管理器按路径段编码，避免 `+` 被解成空格。历史保留输入地址，不持久化点播源的临时代理端口。
4. `TxtSubscribe` 区分 IPTV 列表与 HLS 媒体/多码率索引。独立直播 JSON 只取 `lives[].channels[].urls` 和分组、频道名，不激活点播源或加载 JAR。设置验证后才保存，留空只移除独立订阅。`ApiConfig` 逐项读取点播的内联组和外部直播表，`SubscriptionLoader` 在 IO 读取内置 `assets/live.json`、独立订阅和配置中的直播地址。外部地址去重且最多三份并发，按配置顺序合并；加载失败保留其他来源和原地址。后到的频道表按名称和当前线路衔接播放，不重启在播台。
   - `web+https://` 标识频道页面，普通直链调用方式不变。`LivePlayScreen` 选台用独立 `PlayUrlResolver` 通过系统 WebView 加载页面，只接收实际 GET 的 HTTPS `.m3u8` 路径，携当次 UA、Referer、Origin 交给 Media3；不拼接订阅头、不保存临时直链、不走点播净化。网页禁用本地访问和混合内容，不忽略证书错误。20 秒超时，切台、交接播放器和离页均取消旧请求并销毁视图，回调核对令牌与播放所有者。TV 搜索与设置位置分别生效，手机推荐支持网格或横排。
   - `LiveChannelGuide` 复制各表频道，内置台排在前，按首次出现统一编号；同名公开台及常规 CCTV 别名合并去重线路，直链在前，体育赛事和中文国际不同地区版分开。密码边界按原组对象隔离，未解锁台仅显示加密占位，连续换台跳过，数字直达先验密。单列选台，默认上/CH+ 加台、下/CH− 减台，首尾循环；回看键切上一个台。
   - 遥控器 0–9 直接输入，右上角暂时代替时钟和网速逐位显示台号，不弹窗、不抢焦点。「数字 / 123」只显示 `---`，空置 3 秒收起。每次输入或退格都更新 `LiveNumberEntry`，按确定或停按 1.8 秒确认；返回或手动换台撤销旧计时。只有手机主动点按才提供触控键盘。
   - 电视全屏由 `liveInfoAction` 处理确定与 INFO，输入台号优先。一般播放时确定先显示底栏、显示中再按打开台表；错误、限播时确定直达台表。换台、INFO、重选本台刷新独立的 4 秒计时，返回先收起。显示信息不切换播放器、不重新取流。手机保留单击选台、双击设置和原横幅计时。
   - 央视官网即使限播也可能请求主清单。`PlayUrlResolver` 在等候首片时检查可见限播文案，只有页面明确提示才进入限播状态，超时和普通播放错误单独处理。`CctvSchedule` 在 IO 按央视页面标识取官方节目表，用北京时间与起止时间戳匹配当前和下一档。保留原台号，限播时在节目边界核对播放所有者和请求代次后重试原台，不把节目单当作恢复承诺；缺数据时显示未知，可手动重试。
   - 直播页的网页取流与直链均显式传 `live = true`。`ExoPlayerEngine` 从 Media3 的 `Tracks` 筛出设备支持的非快进视频轨，`LiveQuality` 按像素、码率降序列出。默认最高优先，自动则清除视频覆盖交给 Media3；Hawk 仅记这两种偏好。手选档位校验播放所有者、媒体代次及候选轨，仅本次播放有效；切台、停播清除覆盖，不改音频、字幕或点播选轨。固定档报错时本次重试退回自动。信息栏只展示 `onVideoSizeChanged` 的实际画面尺寸，不拿候选轨、屏幕尺寸或缩放比例代替。
5. 分类翻页和筛选按请求保留参数快照，成功才推进页码。失败或 18 秒超时保留已加载内容，手动重试原页；JSON 缺 `list` 视为失败，`list: []` 表示空页。推荐来源 `HOME_REC`（0 豆瓣、1 站点、2 最近观看）与历史条数 `HOME_NUM` 分开。广告规则在配置激活时一次替换，不修改下载中的遍历对象。
6. `HomeBrowseViewModel` 只为当前手机首页或电视点播条目的一份配置实例与站点保存分类、筛选、当前与直接父目录列表、分页请求及网格位置，深层路径仅存 ID。返回恢复滚动和 TV 海报焦点；换站、换配置或显式刷新重建站点状态，不把整页结果写入 Bundle。

仅电视注册 `TV_VOD`。`TvHomeScreen` 的直播与点播并列，默认聚焦直播，首页条目用 `rememberSaveable` 记住入口和已消费的直进直播设置。站点可在后台加载，但首页不创建点播列表，不等配置结果、不因其返回而跳转。插画仅打入 `src/tv/assets`，低配置模式改用图标。搜索、设置分别遵循顶栏位置偏好。手机仍在首页消费 `SubscriptionViewModel.autoEnterLive`，保留五个 Tab。

电视点播左栏用确定切换分类，右侧显示主推荐、续看和 4 列海报或横排推荐，不放直播入口。手机仍为上方横向分类和 3 列海报或横排推荐。主推荐复用已加载的站点或热播列表，手机手动横滑，TV 右侧片单获焦时更新左侧推荐，确认才进详情。续看与最近观看复用 Room 历史，删除模式只作用于历史条目。搜索页仅从现有 `home_hot` 缓存提取热播片名。TV 方向键经过搜索框不会打开输入法，确认后才用 `TvAdaptiveDialog` 输入片名。

### 4.5 搜索、详情与播放会话
1. 普通和快速搜索按导航条目缓存最近一次结果，配置实例、关键词、重试序号、搜源选择都必须匹配；返回只补搜未完成站点。`SearchHelper` 按订阅地址区分未配置与显式全不选。两页和详情换源共用 `searchSites`，最多并发 5 站，单站 12 秒、含排队 30 秒；取消仅作用于自己的 Call/Future，不用全局事件投递搜索结果。不响应中断的外部爬虫仍可能占用工作线程。
   - `SearchResults` 依据规范化片名、年份、类型、季、地区、导演和首位演员分组，目录和同站多 ID 歧义项保留单列；分站视图保留原始结果。`SearchResultsContent` 的多源卡片打开选择弹窗，用户确认后才进对应详情。失败不自动改站点或线路。
2. `getDetail` 每次返回独立 LiveData 并将其用作网络请求标记，HTTP 解析和推送重定向在工作线程执行。3 秒提供重试/换源，14 秒超时；取消或超时移除观察者并取消对应任务。异步读完 Room 后再次核对请求代次，保留站点返回的重定向和原影片 ID。
3. 小窗与独立播放共用 `VodPlayScreen.kt` 内的 `VodPlaybackSession`，共享引擎仅响应当前页面的回调。`PlayUrlResolver` 按请求清理嗅探和异步响应。仅为已装入、READY 并完成首次定位的媒体写进度，每 3 秒及暂停、切换、离页时采样，Room 串行 IO。在线键兼容旧版本，离线列表按编码后的路径区分。跳片尾与正常结束共用一次完成逻辑，清进度后再连播。
   - `playEpisode` 固定站点、影片、线路、原始下标及原 URL。有效站点和影片才以 `OfflineDownloadManager.buildTaskId` 在 IO 调用 `downloadTaskDao.getById`。复核四个字段、完成态与可读文件；直链核对已知长度，HLS 检查首尾标记、KEY、MAP、分片数量与分片总字节数。标记仅表示 Room 已完成，不在组合时扫描磁盘。
   - 命中由内置引擎直接播放 `file://`，不进入在线解析、不操作 P2P/代理，保持该集的在线进度与字幕键。未命中、文件异常或查询失败走原解析；校验后才发生的本地播放错误在内核重试失败后可回退在线一次。切集、切直链、停止、退出与换所有者取消旧查询，返回前复核所有者和媒体代次。
4. `VodPlayerControls` 统一小窗和全屏的进度、按钮和遥控器交互。`VodTransport` 按 `mediaGeneration` 隔离延迟回调，媒体装载、停止或内核重试使旧操作失效。播放中长按快进临时改变 Media3 速度；快退或暂停时用 `VodSeek.kt` 的单调时钟累计位移，限频定位预览，缓冲中仅更新游标，松开定位并恢复原播放状态。不支持定位的媒体禁用跳转。`PLAY_HOLD_SPEED` 和 `PLAY_TIME_STEP` 分别记录长按速度和点按秒数，不覆盖正常播放速度。
   - 手机触摸层避开系统手势边缘，拖动亮度、音量和进度在松手时生效。全屏点播和直播锁屏时仅保留解锁入口，返回优先解锁。遥控返回不主动唤起播控。
5. `EpisodeSelector` 同时渲染详情横滑条、TV 选集墙和 `TvAdaptiveDialog` 的播放面板（竖屏底部、横屏右侧）。按影片和浏览线路记忆分组与位置，首次定位当前集。浏览线路与实际 `playFlag` 分离，只有选定剧集才切流；20 集一组，倒序仅改变展示与连播方向，不重排 `seriesMap`，仍用原始全局下标写历史与解析。
6. `NextEpisodePreload` 在片尾或跳尾前 4–30 秒、已缓冲到目标且播放器空闲时尝试一次。优先预读本地入口 64 KiB，正式切集仍重新校验。仅简单同域 HTTPS 直链、无活动下载、非计费且已验证的 Wi-Fi/有线网络（≥8 Mbps）、无代理或 DoH 时允许 DNS 预热。仅已启用播放缓存的 MP4 可用隔离请求将首 256 KiB 写入现有 SimpleCache，拒绝重定向、不合规范围和私有响应。切集、离页、拖动、缓冲等会中止，不启动解析或切源。

### 4.6 本地备份及验证
`LocalBackup` 用独立 Room 快照保存历史、收藏、网盘和搜索记录，以及 Hawk 配置、可选壁纸。新存档含 SHA-256 清单，兼容旧版 v1–4 数据库。只恢复可信存档；摘要不提供来源认证，换机或重装后密钥不同可能无法解密。先校验私有副本，再在原 Room 实例内事务导入，配置或壁纸失败时尝试回滚；不覆盖本机 `cache`、`vod_download` 或媒体文件。恢复前须暂停下载。成功后重建任务栈并重新加载配置，不强杀应用进程。文件和 SQLite 不构成跨介质原子事务。

纯 JVM 回归：`./gradlew testTvArm64DebugUnitTest testMobileArm64DebugUnitTest`。覆盖 clan 地址与编码、嵌套资源、频道列表、搜索取消与同片聚合、首页状态、选集分组与倒序、变速定位及预热条件。`DirectDownloadTest` 和 `DownloadPolicyTest` 验证并发、断点、版本与范围回退、缓冲水位、重试和取消。`OfflineFilesTest` 和 `FileUtilsTest` 分别验证离线文件与临时缓存清理边界。`OfflinePlaylistTest` 和 `EpisodeRequestTest` 验证线路隔离、跨组切集、缺损跳过、本地优先、进度键和过期结果。手势、焦点、授权、备份恢复及真实磁盘删除需另做设备验证。
