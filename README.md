<div align="center">
  <img src="docs/assets/readme/earhaven-banner.webp" width="100%" alt="静听应用图标与暖色声波背景">
  <h1>静听</h1>
  <p>把收藏的音乐、白噪声和助眠音频整理成自己的资料库。</p>
  <p>
    <a href="#界面预览">界面预览</a> ·
    <a href="https://github.com/wenqa1/earhaven/releases">版本发布</a> ·
    <a href="https://github.com/wenqa1/earhaven/issues/new/choose">问题反馈</a> ·
    <a href="LICENSE">GPLv3</a>
  </p>
</div>

## 简介

静听是一款专注于本地音频整理和播放的开源播放器。Android 客户端支持按博主和标签整理音频、建立本地歌单、播放 WebDAV 音频，以及把原视频加入本地歌曲收听。

Android 使用 Kotlin 与 Jetpack Compose，iOS 与 iPadOS 使用 SwiftUI。仓库中的 Flutter 工程是历史基线，后续功能开发在原生工程中进行。

## 界面预览

<p align="center">
  <img src="docs/assets/readme/android-library.webp" width="30%" alt="静听本地歌曲列表，显示四首带封面的演示音频">
  <img src="docs/assets/readme/android-playlist.webp" width="30%" alt="静听本地歌单，按保存的顺序播放">
  <img src="docs/assets/readme/android-player.webp" width="30%" alt="静听播放页，显示封面、进度和播放控制">
</p>

Android 模拟器中的资料库、歌单和播放页。曲目及封面为演示素材。另见[直链下载界面](docs/assets/readme/android-direct-download.webp)，使用公开的合成音频验收。

## Android 预览版功能

| 功能 | 说明 |
| --- | --- |
| 本地资料库 | 选择设备文件夹导入音频，按歌曲、专辑或文件夹浏览，也可在静听里修改曲目的显示名称。 |
| 博主与标签 | 为音频分配博主和多个标签，支持批量整理、标签合并与博主封面。 |
| 本地歌单 | 从曲目或分类加入歌单，拖动调整顺序，按保存顺序播放。 |
| 直链下载 | 粘贴 HTTPS 音频或视频文件链接，查看进度、取消和重试。下载的音频、视频可加入资料库，原文件可另存。 |
| 播放与定时 | 播放进度、队列和 0%–100% 应用内音量微调。支持 1–180 分钟自定义定时和播完队列后停止。 |
| 本地视频 | 原视频可直接入库。默认显示封面并播放音频，播放页可切换到视频画面。封面可自动选帧、手动选帧或从相册选择。 |
| WebDAV | 保存连接、逐级浏览目录、生成歌单并播放远程音频。远程视频可下载到本地歌曲中播放。正式版使用 HTTPS。 |
| 平台连接 | 从资料库或设置打开连接页。网易云音乐和 QQ 音乐的扫码预览使用自行管理的兼容 HTTPS 服务，登录后可查看歌单列表。 |
| 液态玻璃 | 首页顶栏、推荐卡片、播放器、队列及常用设置支持玻璃效果，可在「外观」关闭。 |
| 语言与备份 | 默认跟随手机语言，支持简体中文和英语切换；备份收藏、歌单及分类，缺少音频指纹时在保存前提示。 |

各项功能的自动化、模拟器和真机验收进度见 [Android 路线图](docs/native-android-roadmap.md)。

## 开始使用

| 平台 | 当前进度 | 系统要求 |
| --- | --- | --- |
| Android | 原生预览版，见 [Android 工程](native/android) | Android 10 起 |
| iOS 与 iPadOS | SwiftUI 启动工程，播放功能待开发，见 [iOS 工程](native/ios) | iOS 与 iPadOS 16.2 起 |

安装包以 [GitHub Releases](https://github.com/wenqa1/earhaven/releases) 中实际发布的版本为准。体验 Android 预览版时，可用游客模式进入，在 **资料库 → 本地歌曲** 选择文件夹，再点选曲目播放。在「资料库 → 连接其他平台」可以查看在线账号与网络资料库入口。

## 从源码构建

- **Android**：按[开发说明](docs/DEVELOPMENT.md#android)准备 SDK 和 JDK 21，在 `native/android` 运行 `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`。Windows 使用 `.\gradlew.bat`。
- **iOS 与 iPadOS**：在 macOS 用 Xcode 打开 [EarHaven.xcodeproj](native/ios/EarHaven.xcodeproj)，选择 `EarHaven` 方案和已安装的模拟器，运行构建与启动测试。

参与开发请看[贡献指南](CONTRIBUTING.md)，更多资料见[文档目录](docs/README.md)。发现问题可通过 [Issues](https://github.com/wenqa1/earhaven/issues/new/choose) 反馈。

## 开源与致谢

静听按 GNU GPL 第三版（GPL-3.0-only）分发。源文件中的版权与许可证声明继续有效，第三方组件按各自许可分发。[项目许可证](LICENSE) · [Android 第三方许可](native/android/THIRD-PARTY-NOTICES.md) · [历史 Apache 2.0 许可证](docs/licenses/apache-2.0-legacy.txt)

感谢 [LastWave Native 项目及其贡献者](https://github.com/Clash-Projects/LastWave-Native) 提供 Android 开源代码基础。原始版本及贡献署名见 [原贡献署名](https://github.com/Clash-Projects/LastWave-Native/blob/b34ff3a46d7546df1ceb03b4002e5e05d942bb51/docs/releases/5.3.0/CREDITS.md)。
