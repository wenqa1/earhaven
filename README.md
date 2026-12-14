<div align="center">
  <img src="rebuild/docs/earhaven-icon.svg" width="104" alt="静听耳机图标">
  <h1>静听 · EarHaven</h1>
  <p>把本地音乐、白噪声和助眠音频，收进自己的音乐库。</p>
</div>

## 原生重构进行中

这是重构分支，**不是正式发行版**。新版 Android 与 iPhone／iPad 工程在 [rebuild/](rebuild/)。[native/](native/) 是旧原生工程，用来核对现有功能、数据兼容和界面；旧版截图、联网能力和验收结果不能当成新版已经交付。

- **音乐库**：本地音频多选导入、收藏、命名歌单，按内嵌歌名、艺人、专辑或原文件名搜索。Android 保留系统授予的文件访问；iOS 保存自己的副本，不覆盖同名文件。
- **播放**：满屏封面、进度与曲目控制、待播队列。后台播放和锁屏控制需由 App 内主动播放启动，真机验收独立记录。
- **外观**：六套配色、三种风格、可关闭或调节的液态玻璃；简体中文、English 和跟随系统。

新版使用独立的应用标识，不覆盖旧版。不要用尚在验证的重构包替换日常播放器或唯一的媒体副本。飞牛音乐、WebDAV、旧版资料迁移及发行准备以[重构计划](rebuild/docs/rebuild-plan.md)和[发布门槛](rebuild/docs/professional-release-plan.md)为准。

## 构建与验证

| 平台 | 重构工程 | 验证环境 |
| --- | --- | --- |
| Android 10 及以上 | [Kotlin / Jetpack Compose](rebuild/android/) | JDK 21、Android SDK 37；调试构建、JVM 测试、Lint |
| iOS 与 iPadOS 16.2 及以上 | [Swift / SwiftUI](rebuild/ios/) | macOS + Xcode；模拟器构建与原生回归，真机另验 |

从[开发说明](docs/DEVELOPMENT.md)开始。重构分支使用[专用原生检查](.github/workflows/rebuild-ci.yml)；构建通过或看到模拟器截图，都不代表已签名、通过真机验收或发布。

[项目文档](docs/README.md) · [贡献指南](CONTRIBUTING.md) · [开发变更](CHANGELOG.md) · [问题反馈](https://github.com/wenqa1/earhaven/issues/new/choose) · [安全报告](SECURITY.md)

## 开源与致谢

静听按 GNU GPL 第三版（GPL-3.0-only）分发。源文件中的版权和许可证声明继续有效，第三方组件按各自许可分发。[项目许可证](LICENSE) · [旧版 Android 第三方许可](native/android/THIRD-PARTY-NOTICES.md) · [历史 Apache 2.0 许可证](docs/licenses/apache-2.0-legacy.txt)

感谢 [LastWave Native 项目及其贡献者](https://github.com/Clash-Projects/LastWave-Native) 为旧版 Android 源码提供基础。[原贡献署名](https://github.com/Clash-Projects/LastWave-Native/blob/b34ff3a46d7546df1ceb03b4002e5e05d942bb51/docs/releases/5.3.0/CREDITS.md)
