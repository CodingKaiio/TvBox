# TVBox (`com.quick.tvbox` / `com.quick.tvbox.mobile`)

基于 **Single Activity + 全量 Jetpack Compose + 纯 Media3 ExoPlayer (NextLib FFmpeg 16KB 对齐)** 重构的跨端影视聚合播放器，同源支持 **TV 电视横屏版（云视听极光风格）** 与 **手机竖屏移动版（腾讯视频风格 + 全格式离线缓存下载）**，支持同机双版本并存安装。

## 核心文档导航（AI 模型与开发者必读）

- **[AGENTS.md](./AGENTS.md)**：**全局工程手册与 AI 模型行动规范（最高优先级）**。包含构建/安装命令、4 条二进制与架构兼容红线、全量代码文件地图、核心业务数据流，以及**每次修改代码后必须同步更新文档的强同步契约**。
- **[ARCHITECTURE.md](./ARCHITECTURE.md)**：系统架构拓扑图、双渠道同源机制、全格式离线缓存下载引擎（MP4 `Range` + HLS `M3U8` 去广告与 AES-128 密钥本地化）及 QuickJS / CatVod 爬虫兼容设计详述。

## 发现和续看

手机在首页横滑切换主推荐，TV 用方向键聚焦右侧片单预览，按确定进入详情。播放过的影片会出现在「继续观看」。手机「我的」顶部可直达历史、收藏和缓存。搜索页支持从历史词和已缓存的热播榜单直接搜索。

## 点播控制器

有剧集的影片在小窗和全屏底栏都显示「选集」。手机竖屏可在播放器下方横滑切集，点「全部」展开列表；横屏和 TV 从右侧打开。列表定位到当前集，支持分组、正倒序和多线路。只浏览其他线路不会中断播放。

选集右下角的下载完成图标表示该线路的这一集已缓存。点播优先播放完整的本地文件，沿用在线进度；文件缺失或不完整时自动尝试在线播放。完全断网时可从「离线缓存」进入。设置中的「清理图片与播放器临时缓存」不会删除已下载的剧集。

在「离线缓存」右上角点「4 线程」，或进入「设置 → 网络与嗅探 → 每个视频的下载线程数」，可选择 1–8 线程，默认 4。新开始的下载使用新设置；正在下载的任务请暂停再继续。HLS 和支持分片的 MP4 等直链可并发下载，不支持的直链自动用单线程。最多同时下载两集，实际速度取决于网络和视频源。

从「已缓存」打开一集，播放器底栏可直接点「上一集」「下一集」，也可用遥控器的上一首、下一首键。播放结束自动进入同一站点、同一影片、同一线路的下一集已下载内容，跳过未下载和缓存缺损的集数，最后一集播完即停。

小窗和全屏都能暂停、拖动进度、快退和快进。点「倍速」（调速后显示当前倍数）可分别设置正常播放速度、长按倍速（2×、3×、4×、8×）和点按步长（5、10、15、30、60 秒）。

- 手机：单击画面显隐控制器，双击中间播放/暂停。点按左右按钮或双击画面两侧，左退右进。长按左侧快退、右侧快进，按住上下滑动临时调速，松开恢复。点小窗右下角进入全屏。
- TV：画面获焦时，按「下 → 确定」或菜单键打开选集，返回键收起。下键进入操作栏后可左右选倍速、全屏等操作，上键回到画面。画面上按确定播放/暂停，左右键短按跳转、长按连续快退/快进，按住时可用上下键调速。

## 使用 clan 订阅

在「设置 → 点播订阅」或「直播订阅」输入地址，也可通过扫码页面推送：

- 本机：`clan://localhost/TVBox/config.json` 对应主存储的 `TVBox/config.json`。首次使用点「授权并加载」，允许访问文件后返回应用。直播示例：`clan://localhost/TVBox/live.txt`。
- 局域网：`clan://192.168.1.10:9978/TVBox/config.json`。换成提供文件的设备上显示的 IP 和实际端口，不要额外加 `/file/`。请在可信局域网内使用，确保提供方有文件权限且服务在线；Android 可能暂停长时间处于后台的应用。
- 配置内：`./js/main.js` 相对配置所在目录；旧写法 `clan://TVBox/js/main.js` 相对同一设备主存储根目录。含配套文件时也可以用「本地目录」选择；只需单个文件时可用「本地文件」，无需授予整个存储的访问权限。

## 快速构建

```bash
# 同时构建 TV 横屏版与手机竖屏版 Debug APK（需 JDK 17）
./gradlew assembleTvArm64Debug assembleMobileArm64Debug
```

产物输出目录：
- TV 横屏版（`com.quick.tvbox`）：`app/build/outputs/apk/tvArm64/debug/TVBox_debug-tv-arm64.apk`
- 手机竖屏版（`com.quick.tvbox.mobile`）：`app/build/outputs/apk/mobileArm64/debug/TVBox_debug-mobile-arm64.apk`

### 构建和安装 Release

首次发版前在仓库外配置长期密钥；已有发布版必须沿用原密钥。默认配置文件是 `~/.android/tvbox-signing/release.properties`，也可用环境变量 `TVBOX_SIGNING_PROPERTIES` 指定文件路径。配置格式如下，`storeFile` 相对配置文件所在目录或使用绝对路径：

```properties
storeFile=release.p12
keyAlias=tvbox
storePassword=<密钥库口令>
# 私钥口令不同时另填 keyPassword
```

请加密备份密钥库和配置，限制为仅本人可读，切勿提交。缺少配置时 Release 构建会失败，Debug 不依赖发布密钥。手动触发 GitHub Actions 构建前需设置两个仓库 Secrets：`TVBOX_KEYSTORE_BASE64`（密钥库 Base64）和 `TVBOX_RELEASE_PROPERTIES`（上面的实际配置，使用相对路径 `release.p12`）。

```bash
./gradlew :app:assembleRelease
# 使用 Android SDK Build Tools 中的 apksigner 验证签名，四包证书 SHA-256 应相同
apksigner verify --verbose --print-certs app/build/outputs/apk/tvArmeabi/release/TVBox_release-tv-armeabi.apk
```

安装包在 `app/build/outputs/apk/<变体>/release/`。Android 6.0 起，电视选 `tv`，手机选 `mobile`；按系统支持的 ABI 选择 `arm64`（arm64-v8a）或 `armeabi`（armeabi-v7a），不要仅按处理器型号判断。可用 `adb shell getprop ro.product.cpu.abilist` 查看。

同一渠道的 Debug 版和 Release 版签名不同，不能直接覆盖。由 Debug 切换到 Release 前，先备份配置、历史与收藏，并单独保留需要的离线文件；卸载会删除应用数据。原版若未成功安装，无需卸载。
