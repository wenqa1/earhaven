# 耳畔原生模块边界

```text
Android  :app ──→ :features ──→ :domain
           ├───→ :data ──────→ :domain
           └────────────────→ :domain

iOS      EarHavenApp ──→ Features ────→ EarHavenDomain
               ├──────→ EarHavenData → EarHavenDomain
               └────────────────────→ EarHavenDomain
```

| 层 | 可依赖 | 职责 |
|---|---|---|
| Domain | Android Kotlin/JVM 与协程；Swift 标准库和 Foundation 值类型 | 领域值、仓库协议、`PlaybackSession` 快照。快照包含队列、当前项、进度、播放状态和定时状态。 |
| Data | Domain 与持久化框架 | 生产端使用 Android Room 和 iOS Core Data，内存实现用于测试领域契约。 |
| Features | Domain 与平台 UI | Compose 页面通过 `PlayerPresentation` 操作现有播放器。SwiftUI 通过环境接收 `RepositoryDependencies` 中的协议实例。 |
| App | Domain、Data 与 Features | Android 用 Hilt 提供仓库和 ViewModel 依赖。iOS 由 `EarHavenApp` 创建仓库实例并注入。 |

两端定义 Audio、Creator、Tag、Playlist、PlaybackProgress、Cover、ImportJob、MediaSource、Settings、Theme 仓库。Android 的导入与播放服务共用 Hilt 提供的 Room 实例。iOS 由 SwiftUI 应用入口打开应用私有的 Core Data SQLite 库。`PlaybackSession` 在 Android 上公开一个 `StateFlow`，在 iOS 上公开一个 `AsyncStream`，播放引擎在 A3 接入。

## 校验

从 `native/android` 运行。`checkArchitecture` 查看 Gradle 声明与实际解析的项目依赖，并检查 JVM 领域模块可见的库。

```powershell
.\gradlew.bat --no-daemon --console=plain checkArchitecture :data:testDebugUnitTest :data:lintDebug :features:lintDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

在已连接的 API 26 测试模拟器上，从 `native/android` 运行 `:data:connectedDebugAndroidTest` 验证实际 Room SQLite 建表、迁移和事务。

从仓库根目录运行。共享 Swift Package 为领域和数据各提供一个编译目标，边界脚本检查源码的模块引入。

```bash
python3 native/ios/scripts/check_module_boundaries.py
swift test --package-path native/ios/EarHavenCore
```

Xcode 构建和 iOS 模拟器验收见[开发指南](DEVELOPMENT.md)。两端的 Native 工作流执行对应的边界检查和测试。
