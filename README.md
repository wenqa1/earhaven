<div align="center">
  <img src="docs/assets/readme/earhaven-banner.webp" width="100%" alt="静听应用图标与暖色声波背景">
  <h1>静听 · EarHaven</h1>
  <p>把收藏的音乐、白噪声和助眠音频整理成自己的资料库。</p>
  <p>
    <a href="#界面预览">界面预览</a> ·
    <a href="https://github.com/wenqa1/earhaven/releases">版本发布</a> ·
    <a href="https://github.com/wenqa1/earhaven/issues/new/choose">问题反馈</a>
  </p>
</div>

## 简介

静听是一款本地音频播放器。导入设备上的文件夹后，可以按博主、标签和歌单整理收藏，把常听的节目放在手边。Android 版基于 LastWave Native，保留它的原生播放器和底部播放条，加入了博主分类、多标签筛选和本地歌单排序。

## 界面预览

<p align="center">
  <img src="docs/assets/readme/android-library.webp" width="30%" alt="静听本地歌曲列表，显示四首带封面的演示音频">
  <img src="docs/assets/readme/android-playlist.webp" width="30%" alt="静听本地歌单，按保存的顺序播放">
  <img src="docs/assets/readme/android-player.webp" width="30%" alt="静听播放页，显示封面、进度和播放控制">
</p>

Android 模拟器中的资料库、歌单和播放页。曲目及封面为演示素材。

## Android 预览版功能

| 本地资料库 | 博主与标签 |
| --- | --- |
| 选择设备文件夹导入音频，按歌曲、专辑或文件夹浏览。 | 给音频分配博主与多个标签。支持批量整理、合并标签和自定义博主封面。 |
| **歌单** | **播放** |
| 从曲目或分类加入本地歌单，拖动调整顺序。 | 用底部播放条暂停与继续，在完整播放页拖动进度、切换曲目和查看队列。 |

## 开始使用

| 平台 | 当前进度 | 系统要求 |
| --- | --- | --- |
| Android | Kotlin 与 Jetpack Compose。[原生版预览和源码](https://github.com/wenqa1/earhaven/pull/13) | Android 10 起 |
| iOS 与 iPadOS | SwiftUI 工程已通过启动测试，播放功能待开发。[工程目录](native/ios) | iOS 与 iPadOS 16.2 起 |

正式安装包将在 [GitHub Releases](https://github.com/wenqa1/earhaven/releases) 发布。体验 Android 预览版时，可以用游客模式进入，在 **资料库 → 本地歌曲** 选择一个文件夹，再点选曲目播放。

## 从源码构建

- **Android** 检出 [原生 Android 分支](https://github.com/wenqa1/earhaven/pull/13)，按[开发说明](docs/DEVELOPMENT.md#android)准备 SDK 和 JDK 21。在 `native/android` 运行 `./gradlew :app:assembleDebug`。Windows 使用 `.\gradlew.bat :app:assembleDebug`。
- **iOS 与 iPadOS** 在 macOS 用 Xcode 打开 [EarHaven.xcodeproj](native/ios/EarHaven.xcodeproj)，选择 `EarHaven` 方案和已安装的模拟器，运行构建和启动测试。

后续计划包括飞牛 WebDAV、视频转 MP3 和选帧封面、多语言。欢迎通过 [Issues](https://github.com/wenqa1/earhaven/issues/new/choose) 提交反馈，参与开发请看[贡献指南](CONTRIBUTING.md)。

## 开源与致谢

Android 客户端基于 [LastWave Native](https://github.com/Clash-Projects/LastWave-Native)，按 [GPL-3.0-only](https://github.com/wenqa1/earhaven/blob/b79af1e4be1c4cd8451f65643759fc8952804866/native/android/LICENSE) 分发。感谢上游作者和贡献者，完整名单与第三方声明见 [Android 源码说明](https://github.com/wenqa1/earhaven/blob/b79af1e4be1c4cd8451f65643759fc8952804866/native/android/EARHAVEN-CHANGES.md)。历史工程的许可见[根目录许可证](LICENSE)。
