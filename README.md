<div align="center">
  <img src="docs/assets/readme/earhaven-banner.webp" width="100%" alt="静听应用图标与暖色声波背景">
  <h1>静听 · EarHaven</h1>
  <p>把收藏的音乐、白噪声和助眠音频整理成自己的资料库。</p>
  <p>
    <a href="#界面预览">界面预览</a> ·
    <a href="https://github.com/wenqa1/earhaven/releases">版本发布</a> ·
    <a href="https://github.com/wenqa1/earhaven/issues/new/choose">问题反馈</a> ·
    <a href="LICENSE">GPLv3</a>
  </p>
</div>

## 简介

静听是一款以本地音频整理和播放为主的开源播放器。Android 直接以 [LastWave Native](https://github.com/Clash-Projects/LastWave-Native) 源码为基础，保留其播放体验与界面，在此基础上加入博主、标签、本地歌单、WebDAV 和视频转音频等功能。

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
| 本地资料库 | 选择设备文件夹导入音频，按歌曲、专辑或文件夹浏览。 |
| 博主与标签 | 为音频分配博主和多个标签，支持批量整理、标签合并与博主封面。 |
| 本地歌单 | 从曲目或分类加入歌单，拖动调整顺序，按保存顺序播放。 |
| 直链下载 | 粘贴 HTTPS 音频或视频文件链接，查看进度、取消和重试；音频加入资料库播放，视频接入选帧转 MP3，文件可另存。 |
| 播放与定时 | 底部播放条、完整播放页、进度控制与队列；预设及 1–180 分钟自定义定时，或播完队列后停止。 |
| 视频转 MP3 | 从本地视频提取音轨，使用推荐帧、指定视频帧或自选图片作为封面，成品可播放与导出。 |
| WebDAV | 保存连接、逐级浏览目录并播放远程音频。正式版使用 HTTPS。 |
| 语言与备份 | 默认跟随手机语言，支持简体中文和英语切换；备份收藏、歌单及分类，缺少音频指纹时在保存前提示。 |

后台转码与提速、WebDAV 目录歌单与远程视频等后续工作见 [Android 路线图](docs/native-android-roadmap.md)。实际设备和功能验收结果以路线图中的记录为准。

## 开始使用

| 平台 | 当前进度 | 系统要求 |
| --- | --- | --- |
| Android | 原生预览版，见 [Android 工程](native/android) | Android 10 起 |
| iOS 与 iPadOS | SwiftUI 启动工程，播放功能待开发，见 [iOS 工程](native/ios) | iOS 与 iPadOS 16.2 起 |

安装包以 [GitHub Releases](https://github.com/wenqa1/earhaven/releases) 中实际发布的版本为准。体验 Android 预览版时，可用游客模式进入，在 **资料库 → 本地歌曲** 选择文件夹，再点选曲目播放。首页无需先连接油管音乐，在线账号可从设置中主动连接。

## 从源码构建

- **Android**：按[开发说明](docs/DEVELOPMENT.md#android)准备 SDK 和 JDK 21，在 `native/android` 运行 `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`。Windows 使用 `.\gradlew.bat`。
- **iOS 与 iPadOS**：在 macOS 用 Xcode 打开 [EarHaven.xcodeproj](native/ios/EarHaven.xcodeproj)，选择 `EarHaven` 方案和已安装的模拟器，运行构建与启动测试。

参与开发请看[贡献指南](CONTRIBUTING.md)，更多资料见[文档目录](docs/README.md)。发现问题可通过 [Issues](https://github.com/wenqa1/earhaven/issues/new/choose) 反馈。

## 开源与致谢

当前项目按 [GPL-3.0-only](LICENSE) 分发。Android 派生自 LastWave Native 5.3.0，保留上游和第三方的版权及许可声明，详见 [源码来源与修改说明](native/android/EARHAVEN-CHANGES.md)、[第三方声明](native/android/THIRD-PARTY-NOTICES.md)与[上游贡献者](native/android/docs/releases/5.3.0/CREDITS.md)。

早期版本曾使用 Apache 2.0；已按该协议发布的版本保留原有授权，原文本见[历史 Apache 2.0 许可证](docs/licenses/apache-2.0-legacy.txt)。第三方代码、字体及其他单独标注的组件继续适用各自协议。
