# 静听 Android · EarHaven

静听的原生 Android 客户端，使用 Kotlin、Jetpack Compose 与 Media3。工程直接派生自 LastWave Native 5.3.0，沿用上游界面与播放能力，并加入静听的本地资料整理功能。

应用截图、版本入口与完整介绍见[仓库首页](../../README.md)。安装包以[静听版本发布页](https://github.com/wenqa1/earhaven/releases)为准，标准版最低 Android 10。

## 当前功能

- 文件夹导入、本地播放、博主与标签分类、本地歌单和顺序管理。
- 迷你播放条、全屏播放器、队列与睡眠定时，支持播完队列后停止。
- 本地视频转 MP3，推荐封面、指定视频帧或自选封面，成品播放与导出。
- HTTPS 音视频直链下载、系统后台下载、任务进度与取消重试；音频入库、视频转 MP3 和另存文件。
- WebDAV 连接、目录浏览与远程音频播放。
- 默认跟随系统语言，支持简体中文和英语；资料库备份与恢复。

首页无需先连接油管音乐，在线账号可从设置连接。「一起听」页面入口已移除，相关源码保留。上游在线服务的配置和验收条件见[源码说明](EARHAVEN-CHANGES.md#可选在线服务配置)。

以上功能的自动化、模拟器与实际设备验收分别记录在 [Android 路线图](../../docs/native-android-roadmap.md)，不能将模拟器结果视为所有设备或服务都已验收。

## 构建与检查

使用 Gradle Wrapper 9.3.1，JDK 21 启动 Gradle；CI 为 JVM 测试另行配置 JDK 17。所需 Android SDK、NDK 与 CMake 版本见[开发说明](../../docs/DEVELOPMENT.md#android)。

在本目录运行：

```sh
./gradlew --no-daemon --console=plain --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Windows 使用 `.\gradlew.bat`。Debug APK 位于 `app/build/outputs/apk/debug/`。Windows 本机工具链、缓存、临时文件及构建产物使用项目工作区中的配置。

## 协议与来源

当前项目按 [GPL-3.0-only](LICENSE) 分发。上游来源、提交、品牌修改与发行要求见[源码说明](EARHAVEN-CHANGES.md)；第三方组件和上游致谢见[第三方声明](THIRD-PARTY-NOTICES.md)。保留[上游 5.3.0 贡献者署名](docs/releases/5.3.0/CREDITS.md)及源文件版权声明。
