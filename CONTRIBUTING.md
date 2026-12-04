# 参与静听

发现问题、想提建议或需要帮助，可以先查看已有 Issue，再选择对应表单。较大的功能建议先讨论使用场景和改动范围。小修复与文档改进可以直接提交 PR。 [打开 Issue 表单](https://github.com/wenqa1/earhaven/issues/new/choose)

## 开发工程

| 工程 | 入口 | 本地检查 |
| --- | --- | --- |
| Android | `native/android`，LastWave Native 派生的 Kotlin 和 Jetpack Compose 工程 | 使用工程的 Gradle Wrapper 构建 Debug、运行单测与 Lint。 |
| iOS | `native/ios`，SwiftUI 工程 | 在 macOS 使用 Xcode 构建与运行模拟器测试。产品最低支持 iOS 和 iPadOS 16.2。 |
| Flutter | 根目录的旧版实现 | 查阅历史功能时使用。 |

Windows 使用工作区配置的 SDK、JDK、缓存、临时文件和模拟器。本地环境有 `.local/env.ps1` 时，从工作区根目录加载它。两端命令和 GitHub 审核步骤见 [维护手册](docs/github-maintenance.md)。

## 提交 PR

1. 从目标分支切出独立分支，每个 PR 聚焦一件事。
2. 填写模板，说明目的、真实改动、测试与兼容影响。新依赖附用途、许可与维护情况。数据库改动附迁移及回退说明。
3. 界面变化附截图。锁屏播放、音频焦点、文件授权和 NAS 改动说明设备、系统版本及验证结果。还未实测时在 PR 中标明。
4. 更新后等 GitHub 检查当前提交，由维护者审阅并作合并决定。使用 AI 辅助的提交同样由提交者负责。

提交前移除令牌、NAS 地址及凭据、签名材料、个人路径和媒体文件。安全漏洞请按[安全报告说明](SECURITY.md)私下提交。

## 许可证与署名

当前项目使用 [GPL-3.0-only](LICENSE)。提交原创改动时，按此协议提供；引入第三方代码或资源时，保留其原有版权与许可，说明来源和适用范围，并更新相关第三方声明。Android 派生自 LastWave Native，上游署名和已有许可声明需要继续保留。早期已按 Apache 2.0 发布的版本保留原有授权，见[历史许可证](docs/licenses/apache-2.0-legacy.txt)。
