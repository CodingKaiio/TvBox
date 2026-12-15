# TVBox (`com.quick.tvbox`) 全 Compose + 单 Activity + 纯 Media3 架构文档

本文档全面梳理了重构完成后的 **TVBox (`com.quick.tvbox`)** 工程模块、包结构、单 Activity + Jetpack Compose 双模交互体系、纯 Media3 ExoPlayer 播放架构、爬虫与 QuickJS 原生编译及 DEX 动态重映射兼容机制、双局域网 HTTP 服务及 Android 17 (`targetSdk 37` + 16 KB 页对齐) 适配规范。

---

## 1. 工程与技术栈总览

| 维度 | 当前架构配置 | 说明 |
| :--- | :--- | :--- |
| **应用包名 (`applicationId`)** | `com.quick.tvbox` | `namespace` 与 `applicationId` 统一为 `com.quick.tvbox` |
| **SDK 版本** | `minSdk 23` / `compileSdk 37` / `targetSdk 37` | 覆盖 Android 6.0 ~ Android 17 |
| **编译与注解体系** | Gradle `8.11.1` + AGP `8.10.1` + Kotlin `2.1.0` + **KSP** | 已彻底移除 `kotlin-kapt`、`DataBinding`、`AndServer` 与全部 76 个 XML 布局 |
| **UI 与导航架构** | **Single Activity (`MainActivity`) + Jetpack Compose + Navigation Compose** | 同时兼顾**电视遥控器（D-Pad 焦点缩放记忆）与手机触屏（手势/软键盘）** |
| **通信与持久化** | **`AppEventBus` (`SharedFlow`)** + **Room (`Flow` DAO)** + **Hawk** | 已彻底移除 `org.greenrobot:eventbus` |
| **图片加载引擎** | **Coil 3 (`TvBoxCoilLoader`)** | 复用项目带 DoH / Conscrypt SSL 的 `OkHttp3`，支持 `@Referer=`/豆瓣防盗链、`data:` Base64 与 `RGB_565` 低显存直出 |
| **播放器内核** | **纯 AndroidX Media3 ExoPlayer `1.8.0` + NextLib FFmpeg + `MediaSessionService`** | 已彻底移除 IJKPlayer (`.so`)、阿里云播放器与 DKPlayer（包体积缩减超 14 MB） |
| **原生库编译与对齐** | NDK `28.1.13356709` + CMake `3.22.1` | `:quickjs` C/C++ 源码集成编译，全 APK 所有 `.so` 100% 满足 `>= 16 KB` 页对齐 |
| **ABI 分包 (`flavorDimensions`)** | `abi`: `arm64` (`arm64-v8a`)、`armeabi` (`armeabi-v7a`) | 产物命名：`TVBox_<buildType>-<abi>.apk` |

---

## 2. 整体架构拓扑图

```mermaid
flowchart TD
    subgraph Entry["单入口与系统交互层"]
        MA["MainActivity (singleTask + PiP + DeepLink + Edge-to-Edge)"]
        RCV["SearchReceiver / DetailReceiver"] --> MA
        HTTP1["RemoteServer :9978 (NanoHTTPD 扫码远控 / proxy:// / m3u8去广告 / dash)"] --> BUS["AppEventBus (SharedFlow)"]
        HTTP2["WebController :12345 (NanoHTTPD 快捷投屏)"] --> BUS
        BUS --> MA
    end

    subgraph UI["Jetpack Compose 双模 UI 层 (遥控器 D-Pad + 手机触屏)"]
        NAV["AppNavHost (零转场延迟路由宿主)"]
        MA --> NAV
        NAV --> S1["HomeScreen / SearchScreen / FastSearchScreen"]
        NAV --> S2["DetailScreen (内嵌小窗零黑屏无缝展开全屏) / VodPlayScreen"]
        NAV --> S3["LivePlayScreen (三栏分组/频道/EPG + 数字键选台 + 超时自动换源)"]
        NAV --> S4["DriveScreen / HistoryScreen / CollectScreen / PushScreen / AppsScreen / SettingScreen"]
    end

    subgraph Core["核心播放与爬虫引擎底座 (可直接复用于独立手机版与离线下载)"]
        EXO["ExoPlayerEngine (全局共享 ExoPlayer + 多音轨/字幕轨道 + 6种画面缩放)"]
        CACHE["MediaCacheManager (全局 512MB SimpleCache + StandaloneDatabaseProvider — 预留离线下载共享)"]
        SVC["PlaybackService (Media3 MediaSessionService 后台音频与系统播控通知栏)"]
        RESOLVER["PlayUrlResolver (Spider 解析 + WebView/XWalk 嗅探 + 迅雷磁力 + P2P + M3U8 去广告)"]
        SPIDER["JarLoader / JsLoader + DexPackageRemapper (smali-dexlib2) + QuickJS 原生引擎"]
        DB["Room Database (KSP + Flow DAO) & Hawk 配置中心"]
    end

    UI --> EXO
    UI --> RESOLVER
    UI --> DB
    EXO --> CACHE
    EXO --> SVC
    RESOLVER --> SPIDER
```

---

## 3. 包目录结构说明

```text
com.quick.tvbox
├── MainActivity.kt               # 全应用唯一 Activity 宿主（沉浸式全屏、PiP、广播与外部视频 Intent 路由分发）
├── api/                          # 全局订阅拉取、多格式解密与站点/直播源管理 (ApiConfig, LiveConfig)
├── base/                         # Application 初始化入口 (App)
├── bean/                         # 核心业务数据模型 (VodInfo, Movie, MovieSort, SourceBean, ParseBean, LiveChannel* 等)
├── cache/                        # Room 实体与响应式 Flow DAO + 缓存管理 (VodRecordDao, VodCollectDao, StorageDriveDao, SearchDao)
├── catvod/                       # CatVod 爬虫标准契约与动态 DEX 重映射器 (Spider, JarLoader, JsLoader, DexPackageRemapper, OkHttp)
├── data/                         # Room 数据库管理与备份恢复 (AppDataBase, AppDataManager)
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
│   ├── components/               # 双模 GPU 焦点缩放卡片、按钮、二维码等原子组件 (TvBoxComponents)
│   ├── dialogs/                  # 双模纯 Compose 本地文件/目录选择器 (ComposeFileChooserDialog)
│   ├── image/                    # 集成 DoH 与 @Headers/@Referer 防盗链的 Coil 3 加载器 (TvBoxCoilLoader)
│   ├── navigation/               # 路由表、内存会话载荷与导航图 (AppRoutes, NavSessionStore, AppNavHost)
│   ├── screens/                  # 12 个全 Compose 业务页面 (Home, Detail, VodPlay, LivePlay, Search, FastSearch, Drive, Tools, Setting)
│   └── theme/                    # 7 套动态主题配色、自定义 /sdcard/tvbox.ttf 字体与自适应基准密度缩放 (TvBoxTheme)
├── util/                         # 工具集（AES 加解密、M3U8 去广告、嗅探规则、DoH、迅雷磁力 Thunder、Jianpian P2P、QuickJS JsSpider）
└── viewmodel/                    # 站点源调度、在线字幕搜索及本地/WebDAV/Alist 网盘 ViewModel
```

---

## 4. 关键技术机制详解

### 4.1 源码编译 `:quickjs` 与外部在线爬虫 JAR 动态兼容（`DexPackageRemapper`）
1. **QuickJS C/C++ 源码编译（`com.quick.tvbox.quickjs.**`）**：`:quickjs` 模块直接内置 QuickJS C 引擎与 JNI C++ 包装源码（`quickjs/src/main/native/`），通过 CMake 编译 `libquickjs-android-wrapper.so` 并开启 `-Wl,-z,max-page-size=16384`，全部 29 个 JNI 符号原生绑定至 `com.quick.tvbox.quickjs.**`。
2. **动态字节码重映射（`DexPackageRemapper`）**：针对全网第三方在线订阅下发的 `csp.jar` 与 `jsapi.jar`（编译期引用 `com.github.catvod.*` 与 `com.whl.quickjs.*`），在 `JarLoader` 与 `JsLoader` 加载前通过 `smali-dexlib2` 自动重写 DEX 类型描述符与字符串常量至 `com.quick.tvbox.*`，输出 `setReadOnly()` 只读重映射缓存 JAR（原始下载 JAR 保持不变以确保 `;md5;` 校验 100% 兼容）。

### 4.2 纯 Media3 ExoPlayer 引擎与小窗 ↔ 全屏零黑屏切换
- **共享实例架构**：`ExoPlayerEngine.getShared()` 维护单一活跃 `ExoPlayer` 实例。在 `DetailScreen` 开启“小窗预览”时，小窗 `ComposeVideoPlayer` 直接绑定该实例；点击小窗或“全屏播放”时，页面原地切换为 `FullscreenVodPlayerContainer`，同一个解码器平滑移交 `SurfaceView`/`TextureView`，**零重新请求、零重新缓冲、零黑屏闪烁**。
- **全格式音轨与非标 HLS 容错**：默认集成 `nextlib-media3ext`（16 KB 对齐 FFmpeg 软解渲染器，支持 AC3/EAC3/DTS/FLAC/TrueHD 等电视大屏常见音轨）、`LibRtmp` 以及自定义 `MyHlsExtractorFactory`（兼容伪装 PNG/BMP 文件头的非标 TS 切片）。
- **离线下载预留底座**：`MediaCacheManager` 全局托管单例 `SimpleCache`（512 MB）与 `StandaloneDatabaseProvider`，后续开发独立手机版离线下载时可直接挂载 Media3 `DownloadManager` / `HlsDownloader` 共享同一缓存池。

### 4.3 统一解析嗅探管线（`PlayUrlResolver`）
彻底消除了旧版 `PlayActivity` 与 `PlayFragment` 两千余行重复解析逻辑，统一在协程与主线程安全调度下串联：
`tvbox-xg:` P2P 转换 ➔ 迅雷 SDK 磁力/种子边下边播 ➔ Spider `playerContent` 获取 ➔ 四类 `ParseBean`（无头 `WebView`/`XWalkView` 资源拦截嗅探 + `clickSelector` 自动点击 + 备用嗅探队列自动回退、JSON 解析、`jsonExt`、`jsonExtMix`）➔ `M3U8.purify` 切片去插播广告 ➔ Base64 DASH MPD 本地代理 ➔ 外挂字幕与弹幕流绑定。

### 4.4 电视遥控器（D-Pad）与手机触屏双模无卡顿设计
- **GPU 硬件加速焦点态**：`TvFocusableSurface` 采用 `graphicsLayer` 执行焦点微缩放（`scaleX`/`scaleY`），不触发父级 Compose Layout 重排，配合唯一 `key`/`contentType` 与 Coil `RGB_565` 解码，在低配电视盒子上保持丝滑帧率。
- **完整双模手势与按键**：
  - **点播全屏**：遥控器左右键步进快进快退、确定键播放/暂停、菜单键选集、返回键逐级收起菜单/OSD/退回小窗；手机触屏单击显隐 OSD、双击暂停、**长按 2.0x 倍速快进**、**左半屏上下滑调亮度**、**右半屏上下滑调音量**、**水平滑动预览跳转进度**。
  - **电视直播**：遥控器上下键秒换台（支持方向反转与跨组）、左右键切换同频道备用源、**数字键 `0-9` 直接输入台号选台**、确定键呼出三栏分组/频道/EPG 抽屉、菜单键呼出直播设置抽屉；触屏单击呼出频道抽屉、双击呼出直播设置。
