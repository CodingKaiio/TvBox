# TVBox (`com.quick.tvbox` / `com.quick.tvbox.mobile`)

基于 **Single Activity + 全量 Jetpack Compose + 纯 Media3 ExoPlayer (NextLib FFmpeg 16KB 对齐)** 重构的跨端影视聚合播放器，同源支持 **TV 电视横屏版（云视听极光风格）** 与 **手机竖屏移动版（腾讯视频风格 + 全格式离线缓存下载）**，支持同机双版本并存安装。

## 核心文档导航（AI 模型与开发者必读）

- **[AGENTS.md](./AGENTS.md)**：**全局工程手册与 AI 模型行动规范（最高优先级）**。包含构建/安装命令、4 条二进制与架构兼容红线、全量代码文件地图、核心业务数据流，以及**每次修改代码后必须同步更新文档的强同步契约**。
- **[ARCHITECTURE.md](./ARCHITECTURE.md)**：系统架构拓扑图、双渠道同源机制、全格式离线缓存下载引擎（MP4 `Range` + HLS `M3U8` 去广告与 AES-128 密钥本地化）及 QuickJS / CatVod 爬虫兼容设计详述。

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
