# 静听 Android

静听的原生 Android 客户端使用 Kotlin、Jetpack Compose 与 Media3，支持本地音频整理和播放。

应用截图、版本入口与完整介绍见[仓库首页](../../README.md)。安装包以[静听版本发布页](https://github.com/wenqa1/earhaven/releases)为准，标准版最低 Android 10。

## 当前功能

- 文件夹导入、本地播放、博主与标签分类、本地歌单和顺序管理。
- 迷你播放条、全屏播放器、队列与睡眠定时，支持播完队列后停止。
- 视频后台转 MP3，支持推荐封面、指定视频帧或自选封面，成品可播放和导出。
- HTTPS 音视频直链下载、系统后台下载、任务进度与取消重试；音频入库、视频转 MP3 和另存文件。
- WebDAV 连接、目录浏览、自动歌单、远程音频播放和视频转 MP3。
- 默认跟随系统语言，支持简体中文和英语；资料库备份与恢复。

可用游客模式进入首页，也可在设置中连接在线账号。「一起听」页面入口已移除，相关源码保留。[可选在线服务配置](EARHAVEN-CHANGES.md#可选在线服务配置)

以上功能的自动化、模拟器与实际设备验收分别记录在 [Android 路线图](../../docs/native-android-roadmap.md)，不能将模拟器结果视为所有设备或服务都已验收。

## 构建与检查

使用 Gradle Wrapper 9.3.1，JDK 21 启动 Gradle；CI 为 JVM 测试另行配置 JDK 17。所需 Android SDK、NDK 与 CMake 版本见[开发说明](../../docs/DEVELOPMENT.md#android)。

在本目录运行：

```sh
./gradlew --no-daemon --console=plain --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Windows 使用 `.\gradlew.bat`。Debug APK 位于 `app/build/outputs/apk/debug/`。Windows 本机工具链、缓存、临时文件及构建产物使用项目工作区中的配置。

## 协议与来源

当前项目按 GPL-3.0-only 分发，并保留原作者署名及源文件中的版权和许可声明。[Android 许可证](LICENSE) · [源码说明](EARHAVEN-CHANGES.md) · [第三方声明](THIRD-PARTY-NOTICES.md) · [开源与致谢](../../README.md#开源与致谢)
