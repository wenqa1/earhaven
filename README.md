<p align="center">
  <img src="assets/branding/app-icon.png" width="88" alt="耳畔应用图标">
</p>

<h1 align="center">耳畔 · EarHaven</h1>

<p align="center">把自己的声音，留给自己的片刻。</p>

耳畔是一款面向个人音频收藏的播放器。当前优先开发 Android 原生客户端，采用 Kotlin 与 Jetpack Compose。iOS 客户端计划使用 Swift 与 SwiftUI。

## Android 原生客户端

当前原生版已接入本机音频选择、内容去重、资料库、播放队列、进度续播和完整播放页面。远程 WebDAV、视频转 MP3、播放列表跨版本迁移、锁屏媒体会话及商店发布材料还需逐项完成和验收。详细范围见[原生客户端路线](docs/native-clients.md)。

构建需要 JDK 21 和 Android SDK 36。工作区本地脚本可在有该文件时配置工具链与缓存，新克隆也可以直接通过标准环境变量配置 SDK 和 JDK。

```powershell
if (Test-Path .\.local\env.ps1) { . .\.local\env.ps1 }
Set-Location native/android
.\gradlew.bat --no-daemon --console=plain :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

安装到已连接的 Android 设备或模拟器：

```powershell
.\gradlew.bat :app:installDebug
```

Android Studio 可直接打开 `native/android`。

## 项目文档

[开发指南](docs/DEVELOPMENT.md) · [原生客户端设计和验收](docs/native-clients.md) · [任务清单](docs/work-tasks/MASTER-TASKLIST.md) · [参与贡献](CONTRIBUTING.md) · [Apache 2.0 许可证](LICENSE)
