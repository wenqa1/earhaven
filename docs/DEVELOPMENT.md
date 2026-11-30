# 开发指南

## Android 原生客户端

从仓库根目录进入 `native/android`，使用 JDK 21 和 Android SDK 36 调用项目 Gradle Wrapper。工作区脚本在存在时配置本机工具链和缓存，新克隆可通过标准环境变量配置 JDK 与 SDK。

```powershell
if (Test-Path .\.local\env.ps1) { . .\.local\env.ps1 }
Set-Location native/android
.\gradlew.bat --no-daemon --console=plain :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
.\gradlew.bat :app:installDebug
```

Android Studio 可直接打开 `native/android`。原生依赖、界面依据与迁移范围见[原生客户端说明](native-clients.md)。

## iOS 原生客户端

SwiftUI 工程位于 `native/ios/EarHaven.xcodeproj`，部署目标为 iOS 和 iPadOS 16.2，应用和本地 Swift Package 使用相同的最低版本。在 Apple Silicon Mac 安装 Xcode 26.6 与 iOS 26.5 模拟器后，从仓库根目录运行。

```bash
xcodebuild test -project native/ios/EarHaven.xcodeproj -scheme EarHaven \
  -destination 'platform=iOS Simulator,name=iPhone 17,OS=26.5,arch=arm64' \
  ONLY_ACTIVE_ARCH=YES \
  -parallel-testing-enabled NO
```

最低版本 CI 在 Intel runner 上用 Xcode 26.3 构建，检查应用包的 `MinimumOSVersion` 为 `16.2`，并在 16.2 的 iPhone 和 iPad 模拟器安装、启动、检查资料库初始化。首页截图在 `earhaven-ios16-launch`。Apple Silicon runner 使用 Xcode 26.6 在 iOS 26.5 模拟器执行 XCTest。将 `earhaven-ios-ui-test` 解压到 `EarHaven.xcresult` 目录即可用 Xcode 打开。

## 旧 Flutter 版本的回归

本指南对应仓库根目录的唯一 Flutter 工程。Windows 本机工具链、Pub/Gradle 缓存、Android SDK、临时文件和构建输出均按项目约定放在 仓库根目录 内。

## 环境

项目 CI 使用 Flutter 3.50.1 stable（Dart 3.14）。本机 Android 构建使用 JDK 21 与 Android SDK 36。

首次克隆可使用以上版本的 Flutter、Android SDK 和 JDK，从仓库根目录执行下节命令。本机维护环境已配置 `.local/env.ps1` 时，在 PowerShell 中先执行以下命令。

```powershell
. .\.local\env.ps1
flutter --version
flutter doctor -v
```

`.local/env.ps1` 设置工作区内的 Flutter、JDK、Android SDK、Pub/Gradle 缓存、临时文件和模拟器状态路径。工具链应安装在 `.local/toolchains/`。新增工具前确认安装程序和缓存不会写到工作区之外。

## 常用命令

```powershell
flutter pub get
flutter analyze
flutter test
dart format --output=none --set-exit-if-changed lib test tool integration_test
flutter build apk --debug
```

资料库表定义变更后，重新生成 Drift 代码并验证版本快照。

```powershell
dart run build_runner build
dart run drift_dev schema dump lib/data/database/app_database.dart drift_schemas/app_database
flutter test test/data/database test/features/library
```

连接 Android 设备后，运行以下命令检验真实插件及首页点播流程。测试使用合成音频、隔离的 SQLite 库和专用的安全存储命名空间。

```powershell
flutter test integration_test/android_smoke_test.dart -d emulator-5554
```

本机导入与界面交互的回归测试位于 `test/features/importing/`，使用临时文件与选择器替身。Android 系统选择器及云盘文档提供者仍需连接设备实测。

`app_database.g.dart` 与版本快照随源代码提交，普通检出可直接构建。已发布的快照保持固定，后续变更需递增 `schemaVersion` 并补充显式迁移和数据保留测试。数据库关系与删除语义见 [资料库持久化](adr/0003-library-database.md)。

日常开发可使用：

```powershell
dart run tool/dev.dart check
dart run tool/dev.dart run
dart run tool/dev.dart preview
```

`check` 执行格式、分析和测试。`run` 启动 Android 应用。`preview` 尝试在 Chrome 预览，平台媒体能力仍需 Android 真机验证。发布构建应在签名配置完成并通过发布检查后进行，密钥不得进入仓库。

## 工程目录

```text
lib/
  main.dart
  app/                 启动、路由、主题和应用 Shell
  core/                跨功能错误、平台接口与纯工具
  design/              共享视觉组件
  data/database/       Drift 表、数据库连接与版本策略
  features/            首页、资料库、播放器、设置与来源功能
android/               Android 原生配置
assets/                应用素材
test/                  Flutter 单元与界面测试
drift_schemas/         已提交的数据库版本快照
tool/                  开发者命令
.local/                本机工具链、缓存、状态和临时目录，不入库
docs/work-tasks/       从工程基线到发布的任务和验收条件
```

## 代码边界

- 页面放在对应功能的 `presentation`，业务规则和数据接口保持清晰边界。
- 功能之间通过领域接口协作，不直接导入其他功能的 `presentation`。
- 颜色和文字样式复用 `lib/app/theme` 与 `lib/design` 中的令牌和组件。
- 数据结构变化提供迁移与迁移测试。
- 错误状态要可理解并允许恢复，避免吞掉异常。
- 新增依赖前检查是否已有合适实现，并说明用途和许可证。

## 验证要求

普通代码改动在 PR 前通过格式、`flutter analyze` 和 `flutter test`。CI 还会构建 Android Debug APK，并扫描凭据。涉及锁屏、音频焦点、文件授权或 NAS 的改动，应补充 Android 真机或真实飞牛测试记录。测试未覆盖的内容应在 PR 中标为待验证。

## 查找入口

| 任务 | 位置 |
|---|---|
| 首页、资料库、播放器、设置 | `lib/features/` |
| 全局路由与主题 | `lib/app/` |
| 共享组件 | `lib/design/` |
| Android 平台行为 | `android/` 与 `lib/core/platform/` |
| 任务顺序与验收条件 | `docs/work-tasks/MASTER-TASKLIST.md` |
| PR 自动检查和合并门禁 | `docs/github-pr-policy.md` |
| 设计方案 | `docs/rebuild-plan.md` 与相关 ADR |
