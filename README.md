<p align="center">
  <img src="assets/branding/app-icon.png" width="112" alt="静听应用图标">
</p>

<h1 align="center">静听 · EarHaven</h1>

<p align="center">用博主、标签和歌单整理自己的音频，在 Android 上随时开听。</p>

<p align="center">
  <a href="https://github.com/wenqa1/earhaven/releases">发行版本</a> ·
  <a href="https://github.com/wenqa1/earhaven/issues">问题反馈</a> ·
  <a href="docs/native-android-roadmap.md">开发进度</a>
</p>

## 简介

静听是一款本地音频播放器，适合收藏和整理音乐、助眠音频与长节目。Android 客户端源自 LastWave Native 5.3.0，沿用它的首页、资料库、迷你播放条和完整播放页。可以用游客模式进入，选择设备上的文件夹开始播放。

## 功能

| | |
| --- | --- |
| **本地资料库** | 授权文件夹并扫描音频，按歌曲、博主或标签浏览。博主可选自定义封面。 |
| **分类与筛选** | 单首或批量修改博主与标签，按任一或全部所选标签筛选，也可合并重复标签。 |
| **歌单** | 从曲目菜单或分类页添加到歌单，拖动调整顺序，按保存顺序播放。 |
| **播放器** | 从迷你播放条暂停和继续，打开完整播放页拖动进度或查看队列。 |
| **简体中文** | 首次启动、更新与支持、本地资料库和主要播放操作使用简体中文。 |

## 开始使用

标准 Android 版支持 Android 10 及以上。正式安装包发布后可在[发行版本](https://github.com/wenqa1/earhaven/releases)下载。当前可从源码构建调试版体验。

1. 打开静听，选择游客模式。
2. 进入「资料库 → 本地歌曲」，选择要扫描的音频文件夹。
3. 点按曲目开始播放，或长按进入多选并整理分类。

## 从源码构建

按 [Android 构建说明](native/android/EARHAVEN-CHANGES.md) 准备 JDK 21、Android SDK、NDK 和 CMake，在 `native/android` 下执行。

```sh
./gradlew :app:assembleDebug
```

Windows 使用 `gradlew.bat :app:assembleDebug`。调试 APK 位于 `app/build/outputs/apk/debug/`。第三方服务的可选配置与当前验证结果见 [Android 源码说明](native/android/EARHAVEN-CHANGES.md) 和 [Android 路线图](docs/native-android-roadmap.md)。

## 后续计划

飞牛 WebDAV、视频转 MP3 和选帧封面、睡前播放增强，以及英语与多语言切换。问题反馈可附上设备型号、应用版本和复现步骤。

## 开源与致谢

Android 工程按 [GPL-3.0-only](native/android/LICENSE) 分发。感谢 [LastWave Native](https://github.com/Clash-Projects/LastWave-Native) 的作者及贡献者，详见[上游署名](native/android/docs/releases/5.3.0/CREDITS.md)和[第三方声明](native/android/THIRD-PARTY-NOTICES.md)。仓库里的历史 Flutter 工程适用 [Apache-2.0](LICENSE)。
