# 原生客户端与开源说明

## 当前架构

| 平台 | 工程 | 当前范围 |
| --- | --- | --- |
| Android | `native/android`；Kotlin、Jetpack Compose 与 Media3，派生自 LastWave Native 5.3.0 | 本地资料库、分类、歌单、播放、定时、视频转 MP3 和 WebDAV 等功能，验收记录见 [Android 路线图](native-android-roadmap.md)。标准版最低 Android 10。 |
| iOS 与 iPadOS | `native/ios`；Swift 与 SwiftUI | 最低系统 16.2。当前默认分支是可构建和运行启动测试的基础工程，尚未完成本地播放功能。 |
| 历史实现 | 根目录 Flutter 工程 | 保留用于查阅和迁移参考，不作为当前功能开发与原生 CI 的入口。 |

iOS 后续使用系统文件导入、AVFoundation 播放与平台媒体控制，逐步完成导入、队列、续播和锁屏控制。相关能力需要在 macOS 与 Xcode 中构建和测试，iOS 16.2 真机、iPad 及分发渠道另行验收。具体开发命令见[开发说明](DEVELOPMENT.md)。

## 当前开源协议

当前 EarHaven 主项目按 [GNU GPL 第三版（GPL-3.0-only）](../LICENSE)分发。Android 直接使用 LastWave Native 源码，不能将这部分派生作品改标为 Apache 或 MIT。上游版本、提交与修改范围见 [Android 源码说明](../native/android/EARHAVEN-CHANGES.md)。

- 保留源文件中的原作者版权、许可说明和[上游贡献者署名](../native/android/docs/releases/5.3.0/CREDITS.md)。
- 第三方代码、字体和原生库继续适用各自许可，见 [Android 第三方声明](../native/android/THIRD-PARTY-NOTICES.md)。
- 分发应用时，按适用的 GPL 条款提供对应源码、必要的构建和安装材料及许可证；第三方组件所需的材料一并保留。
- 早期已按 Apache 2.0 发布的版本保留原有授权，[原许可证文本](licenses/apache-2.0-legacy.txt)仅作历史记录，不是当前主项目的许可证。

本说明以当前原生工程及已确定的 GPLv3 方案为准。后续 iOS 分发需结合实际使用的代码、依赖许可证和渠道条款核对，不能仅凭框架或最低系统版本判断是否具备发行条件。

## 发布前核对

源码、APK 或后续 iOS 产物发布前，核对第三方许可、版权署名、对应源码、隐私说明、签名与升级流程。公开文档和测试只使用合成媒体及示例配置；令牌、NAS 凭据、私人音频、签名文件和本机路径配置保留在本地。发布与审核流程见 [GitHub 维护手册](github-maintenance.md)。
