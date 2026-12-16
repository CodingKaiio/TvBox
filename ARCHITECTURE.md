# TVBox (`com.quick.tvbox` / `com.quick.tvbox.mobile`) 全 Compose + 双端同源（TV 横屏 & 手机竖屏）+ 离线缓存架构文档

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
| **离线缓存下载引擎** | **`OfflineDownloadManager` + `DownloadForegroundService`** | 原生支持 MP4/MKV/FLV/TS 直链 `Range` 断点续传 + HLS M3U8 多码率选流、去广告、`#EXT-X-KEY` AES-128 密钥本地化与 4 并发分片断点下载 |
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
        NAV --> S1["HomeScreen (TV 5列 / Mobile 紧凑顶栏+3列) / SearchScreen / FastSearchScreen"]
        NAV --> S2["DetailScreen (Mobile 顶部16:9粘性小窗+选集流+批量缓存弹窗 / TV 左右分栏) / VodPlayScreen"]
        NAV --> S3["LivePlayScreen (自动横屏沉浸 + 三栏分组/频道/EPG + 数字键选台)"]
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
        DB["Room Database v4 (vod_download / vod_record / vod_collect / storage_drive) & Hawk"]
    end

    UI --> EXO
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
├── api/                          # 全局订阅拉取、多格式解密与站点/直播源管理 (ApiConfig, LiveConfig)
├── base/                         # Application 初始化入口 (App)
├── bean/                         # 核心业务数据模型 (VodInfo, Movie, MovieSort, SourceBean, ParseBean, LiveChannel* 等)
├── cache/                        # Room v4 实体与响应式 Flow DAO (DownloadTaskEntity, DownloadTaskDao, VodRecordDao, VodCollectDao 等)
├── catvod/                       # CatVod 爬虫运行时与加密 JAR 桥接器 (JarLoader, JsLoader, DexPackageRemapper, OkHttp)
├── data/                         # Room v4 数据库管理、MIGRATION_3_4 与备份恢复 (AppDataBase, AppDataManager)
├── download/                     # 离线缓存下载引擎与前台通知服务 (OfflineDownloadManager, DownloadForegroundService)
├── event/                        # 协程事件总线 (AppEventBus, RefreshEvent, ServerEvent)
├── player/
│   ├── compose/                  # 纯 Compose 双模视频渲染器、外挂/内嵌字幕层、弹幕层与全屏播控器 (ComposeVideoPlayer, VodPlayerOsd)
│   ├── danmu/                    # B 站 XML 弹幕解析器 (Parser)
│   ├── engine/                   # 纯 Media3 核心引擎 (ExoPlayerEngine, MediaCacheManager, PlayUrlResolver, PlaybackService)
│   ├── exo/                      # 自定义非标伪装 TS 容错 HLS 提取器与音轨命名 (MyHlsExtractorFactory, ExoTrackNameProvider)
│   └── thirdparty/               # 外部第三方播放器调起封装 (MXPlayer, ReexPlayer, Kodi)
├── receiver/                     # 外部搜索/详情广播接收器 (SearchReceiver, DetailReceiver, CustomWebReceiver)
├── server/                       # 双局域网 NanoHTTPD 服务 (ControlManager, RemoteServer:9978, WebController:12345)
├── subtitle/                     # 外挂字幕多格式解析与时间轴二分检索 (SubtitleLoader, SubtitleFinder, SRT/ASS/SSA/VTT)
├── ui/compose/
│   ├── components/               # 双模 GPU 焦点缩放卡片、自适应防溢出弹窗 TvAdaptiveDialog、二维码等原子组件
│   ├── dialogs/                  # 双模纯 Compose 本地文件/目录选择器 (ComposeFileChooserDialog)
│   ├── image/                    # 集成 DoH 与 @Headers/@Referer 防盗链的 Coil 3 加载器 (TvBoxCoilLoader)
│   ├── navigation/               # 路由表、会话载荷与双端自适应导航宿主 (AppRoutes, NavSessionStore, AppNavHost)
│   ├── screens/                  # 14 个全 Compose 页面 (含新增 DownloadScreen 离线缓存中心与 MobileMineScreen 手机个人中心)
│   └── theme/                    # 7 套动态主题配色、LocalIsMobile 渠道感知与 TV/Mobile 双密度引擎 (TvBoxTheme)
├── util/                         # 工具集（AES 加解密、M3U8 去广告、嗅探规则、DoH、迅雷磁力 Thunder、Jianpian P2P、QuickJS JsSpider）
└── viewmodel/                    # 站点源隔离线程池调度 (detailExecutor 快速超时重试)、在线字幕搜索及网盘 ViewModel
```

---

## 4. 关键技术机制详解

### 4.1 手机竖屏版 (`mobile`) 与电视横屏版 (`tv`) 同源双构建机制
1. **双 Flavor 零回归隔离**：`build.gradle` 定义 `mode` (`tv` / `mobile`) × `abi` (`arm64` / `armeabi`) 双维度：
   - **TV 电视版 (`tv`)**：包名 `com.quick.tvbox`，默认 `sensorLandscape` 全屏隐藏状态栏，采用 `min(widthPx/960f, heightPx/540f)` 电视大屏等比缩放密度。
   - **Mobile 手机版 (`mobile`)**：包名 `com.quick.tvbox.mobile`（`FileProvider` 动态绑定 `${applicationId}.fileprovider`，与 TV 版同机共存零冲突），默认 `portrait` 竖屏并保留原生系统状态栏与标准触控密度。
2. **动态横竖屏无缝切换（`MainActivity.setLandscapeFullscreen`）**：
   - 在手机竖屏版中，浏览首页、搜索、缓存、我的及详情页小窗时保持**竖屏 + 顶部状态栏安全区**；
   - 当用户在 `DetailScreen` 点击小窗展开全屏、进入 `VodPlayScreen` 或点击底部「直播」Tab 进入 `LivePlayScreen` 时，自动切换为 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` 并隐藏系统状态栏/导航栏进入沉浸式横屏全屏；按返回键退出全屏时自动恢复竖屏！

### 4.2 全格式离线缓存下载引擎（`OfflineDownloadManager`）
1. **无头复用解析嗅探管线**：下载任务启动时后台调用 `PlayUrlResolver` 完成 Spider `playerContent`、VIP `ParseBean` 或无头 WebView 嗅探，获取真实流地址与防盗链请求头（`User-Agent`、`Referer`、`Cookie`）；若断点续传时遇到防盗链 Token 过期（HTTP `401`/`403`/`410`），引擎自动重新解析刷新直链并无缝续传。
2. **双流协议原生离线化**：
   - **渐进式直链流（MP4 / MKV / FLV / TS 等）**：支持 HTTP `Range: bytes=<downloaded>-`（`206 Partial Content` 与 `416` 校验）单文件断点续传。
   - **HLS `M3U8` 分片流**：自动解析 Master Playlist 优选最高带宽子流 ➔ 执行 `AdBlocker` 剔除插播广告切片 ➔ 下载 `#EXT-X-KEY`（AES-128 加密密钥）与 `#EXT-X-MAP`（fMP4 初始化段）至本地目录 ➔ 4 协程并发下载全部分片（单分片 3 次退避重试，支持分片级暂停/断点续下）➔ 生成将所有分片与密钥重写为本地文件绝对路径的 `local_index.m3u8`（附 `#EXT-X-ENDLIST`）。
3. **前台通知服务与断网零缓冲连播**：
   - 活跃下载期间自动拉起 `DownloadForegroundService`（`dataSync` 类型），通知栏实时展示下载任务数、总进度与实时网速，点击通知直达「离线缓存」页。
   - 在 `DownloadScreen` 点击已缓存剧集时，自动将该剧所有已缓存集数组装为离线 `VodInfo` 列表，`MediaCacheManager` 通过 `DefaultDataSource.Factory` 直接读取本地 `file:///.../local_index.m3u8` 或本地视频文件，**飞行模式零网络秒开并支持上下集自动离线连播**。

### 4.3 QuickJS `2021-03-27` 字节码对齐与加密 `csp.jar` 二进制 ABI 桥接
1. **QuickJS 原生引擎（`BC_VERSION = 1` + 16 KB 对齐）**：`:quickjs` 模块内置官方 QuickJS `2021-03-27` C 源码，100% 兼容存量预编译字节码库与在线 `//DRPY`、`//bb` 爬虫，开启 `-Wl,-z,max-page-size=16384` 编译输出 `libquickjs-android-wrapper.so`。
2. **原生加密 `csp.jar`（`DexNative` JNI）兼容**：保留仅含 2 个类的宿主二进制 ABI 桥接层 `com.github.catvod.crawler.Spider` 与 `SpiderDebug`，`JarLoader` 直接以原始字节码加载 `csp.jar` 并通过 `ExternalSpiderBridge` 桥接，确保含 C++ `FindClass("com/github/catvod/spider/DexNative")` + `InMemoryDexClassLoader` 壳保护的第三方爬虫 100% 稳定运行。
