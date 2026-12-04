# 静听文档

当前开发使用两个原生工程：Android 的 Kotlin 与 Jetpack Compose，以及 iOS 的 SwiftUI。Android 以 LastWave Native 为源码基础；根目录 Flutter 工程和早期方案保留作历史参考。

## 当前开发

| 想了解什么 | 从这里开始 |
| --- | --- |
| Android 已完成什么，下一步做什么？ | [Android 路线图与验收记录](native-android-roadmap.md) |
| 如何启动、测试和构建原生工程？ | [开发说明](DEVELOPMENT.md) |
| Android 源码来自哪里，改了什么？ | [源码来源与修改说明](../native/android/EARHAVEN-CHANGES.md) |
| 当前协议、第三方署名及 iOS 范围是什么？ | [原生客户端与开源说明](ios-and-opensource.md) · [第三方声明](../native/android/THIRD-PARTY-NOTICES.md) |
| 如何贡献和合并改动？ | [贡献指南](../CONTRIBUTING.md) · [PR 检查与合并规则](github-pr-policy.md) |
| GitHub 自动检查和 AI 初审如何维护？ | [GitHub 维护手册](github-maintenance.md) |
| 如何准备 WebDAV 服务？ | [WebDAV 连接参考](fnos-connection-guide.md) |

## 历史方案

以下文档记录早期 Flutter 方案、当时的任务拆分与设计决策，不代表当前原生工程已经实现或验收。现行进度、构建命令和功能范围以本页上方的原生文档为准。

- [早期重建方案](rebuild-plan.md)
- [早期任务与验收清单](work-tasks/MASTER-TASKLIST.md)
- [早期 Android 首发范围](android-v1-scope.md)
- [早期视觉方向](work-tasks/06-visual-direction.md)
- [Flutter 工程结构](adr/0001-single-package-feature-first.md)与[平台接口](adr/0002-platform-abstractions.md)
- [Flutter 资料库持久化](adr/0003-library-database.md)与[播放会话和 WebDAV 凭据](adr/0004-playback-and-webdav.md)
