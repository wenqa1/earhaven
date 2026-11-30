<p align="center">
  <img src="assets/branding/app-icon.png" width="88" alt="耳畔应用图标">
</p>

<h1 align="center">耳畔 · EarHaven</h1>

<p align="center">为睡前听 ASMR 的人设计的 Android 播放器。</p>

## 原生客户端

Android 使用 Kotlin 和 Jetpack Compose，支持从系统选择器导入本机音频、浏览资料库、播放队列和断点续播。SwiftUI 客户端要求 iPhone 搭载 iOS 16.2 或更新版本，iPad 搭载 iPadOS 16.2 或更新版本。原生功能与验收记录见[开发指南](docs/DEVELOPMENT.md)和[路线图](docs/native-android-roadmap.md)。

## Flutter 基线预览

![耳畔首页的三种布局设计：列表、沉浸与卡片](docs/assets/preview.svg)

从首页导入本机音频，点一条开始播放。下次打开时，「继续收听」会显示上次听到的位置。可以在 **设置 → 外观** 选择列表、沉浸或卡片布局，切换配色和深浅主题。

在 **资料库 → 列表** 中可新建播放列表、添加或移除音频，再按列表顺序点播。播放页提供睡眠定时。使用飞牛或其他 WebDAV 服务时，可以在 **设置 → 媒体源** 保存连接并浏览目录，远程播放仍在开发中。

## 在 Android 上运行 Flutter 基线

按[开发指南](docs/DEVELOPMENT.md)配置 Flutter 和 Android 环境，连接手机或启动模拟器，在仓库根目录运行：

```sh
flutter pub get
flutter run
```

[项目文档](docs/README.md) · [参与贡献](CONTRIBUTING.md) · [Apache 2.0 许可证](LICENSE)
