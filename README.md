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

静听是一款专注于本地音频整理和播放的开源播放器。Android 客户端支持按博主和标签整理音频、建立本地歌单、播放 WebDAV 音频，以及将视频转为 MP3。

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
| 播放与定时 | 播放进度、队列和 0%–100% 应用内音量微调。支持 1–180 分钟自定义定时和播完队列后停止。 |
| 视频转 MP3 | 从本地视频提取音轨，使用推荐帧、指定视频帧或自选图片作为封面。转换可在后台进行，成品可播放和导出。 |
| WebDAV | 保存连接、逐级浏览目录、生成歌单、播放远程音频并将远程视频转为 MP3。正式版使用 HTTPS。 |
| 语言与备份 | 默认跟随手机语言，支持简体中文和英语切换；备份收藏、歌单及分类，缺少音频指纹时在保存前提示。 |

各项功能的自动化、模拟器和真机验收进度见 [Android 路线图](docs/native-android-roadmap.md)。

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

静听按 GNU GPL 第三版（GPL-3.0-only）分发。原作者及第三方权利人保有各自的权利，源文件中的版权和许可声明继续有效。[项目许可证](LICENSE) · [Android 第三方声明](native/android/THIRD-PARTY-NOTICES.md)

早期按 Apache 2.0 发布的版本保留原有授权。第三方代码、字体及其他单独标注的组件继续适用各自协议。[历史 Apache 2.0 许可证](docs/licenses/apache-2.0-legacy.txt)

静听的 Android 客户端派生自 LastWave Native。2026 年 11 月 30 日导入 5.3.0（提交 `b34ff3a46d7546df1ceb03b4002e5e05d942bb51`），并开始修改应用名、图标和项目链接。2026 年 12 月 7 日进一步统一静听的品牌展示。[原项目仓库](https://github.com/Clash-Projects/LastWave-Native) · [导入版本](https://github.com/Clash-Projects/LastWave-Native/releases/tag/5.3.0) · [导入提交](https://github.com/Clash-Projects/LastWave-Native/commit/b34ff3a46d7546df1ceb03b4002e5e05d942bb51) · [静听 Android 修改与发行说明](native/android/EARHAVEN-CHANGES.md)

感谢原项目的所有作者和贡献者。以下保留导入版本及早期记录中的署名。[原项目贡献者](https://github.com/Clash-Projects/LastWave-Native/graphs/contributors) · [导入版本署名](https://github.com/Clash-Projects/LastWave-Native/blob/b34ff3a46d7546df1ceb03b4002e5e05d942bb51/docs/releases/5.3.0/CREDITS.md) · [原项目历史变更记录](https://github.com/Clash-Projects/LastWave-Native/blob/b34ff3a46d7546df1ceb03b4002e5e05d942bb51/CHANGELOG.md)

| 贡献者 | 贡献 |
| --- | --- |
| [Ayush / @Pyrexus](https://github.com/Pyrexus) | AutoMix Pro、播放器歌词与对齐、歌词卡片和文字动效、ListenBrainz 与 Libre.fm、AutoEQ 导入导出，以及首页、统计、菜单、播放、投屏和备份改进。 |
| [Dux Tami / @duxtami](https://github.com/duxtami) | Lyra 节奏引擎、经典配色与收听统计、本地歌曲和下载快捷入口、菜单、资料库与播放器改进。 |
| [Sahan / @Sahank29](https://github.com/Sahank29) | Lyra 同步、启动和播放渲染性能、平板封面与歌词控件、歌词和推荐内容稳定性、免 YouTube 登录的扩展播放。 |
| [Shoyo / @Nox-Wizard-py](https://github.com/Nox-Wizard-py) | 波形进度条、Flow 与 Halo 歌词样式、音量归零暂停与恢复、通知循环切换、耳机内录识曲及播放器和页头调整。 |
| [@Pan-TheMechanic](https://github.com/Pan-TheMechanic) | USB DAC 解码音频路由与驱动清理。 |
| [@JacksonJones2003](https://github.com/JacksonJones2003) | OriginOS 灵动岛与桌面组件的歌词刷新和同步。 |
| [@NONDEADER](https://github.com/NONDEADER) | 展开播放器时收起键盘并清除焦点。 |
| [@PedroFlores199](https://github.com/PedroFlores199) | 补齐西班牙语翻译。 |
| [@Simone20031](https://github.com/Simone20031) | 按时长和合作艺人匹配 Spotify 推荐。 |
| [@xppenTC](https://github.com/xppenTC) | 备份令牌的早期处理，该策略后续已被替换。 |
| [Ajisth / @ajisth69](https://github.com/ajisth69) | 早期麦克风识曲。 |
| [Musaib Bhat / @musaibbhat120605](https://github.com/musaibbhat120605) | 早期 Android 开发，包括播放器状态恢复和首页曲目显示修复。 |
| Dependabot | 依赖及构建工作流更新。 |
