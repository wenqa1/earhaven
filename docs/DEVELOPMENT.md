# 静听开发说明

静听分为两个原生客户端。Windows 本机开发使用 E 盘项目工作区中的工具链、依赖缓存、模拟器数据和构建目录。

| 平台 | 代码位置 | 实际运行的检查 |
| --- | --- | --- |
| Android | `native/android`，基于 LastWave Native 的 Kotlin 与 Jetpack Compose | 调试构建、全量 JVM 单测和 Android Lint |
| iOS 与 iPadOS | `native/ios`，SwiftUI 与 Xcode，最低系统 16.2 | 模拟器构建、启动界面测试和产物最低系统版本检查 |

Android 工程以 LastWave Native 5.3.0 为底座，配置和上游授权说明见 [Android 源码说明](../native/android/EARHAVEN-CHANGES.md)。仓库根目录的 Flutter 代码是历史基线，供查阅和迁移参考。

## Android

在 Windows 上按工作区的本机环境配置加载 `.local/env.ps1`。Android 需要 JDK 21、SDK 平台 `android-37.0`、Build Tools 36.0.0、NDK 28.2.13676358 和 CMake 3.22.1。进入 `native/android` 执行原生检查。

```powershell
.\gradlew.bat --no-daemon --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

macOS 和 Linux 使用 `./gradlew`。Debug APK 可在 `app/build/outputs/apk/debug/` 查看。单测失败会使 PR 检查失败。Lint 会给出诊断报告，其中错误级安全诊断也会阻止通过。

## iOS

通过 Xcode 打开 `native/ios/EarHaven.xcodeproj`，选中 `EarHaven` 方案和已安装的 iPhone 模拟器，执行测试。GitHub Actions 会运行原生启动测试，并从构建后的应用核验最低系统版本。较新模拟器上的通过结果与 iOS 16.2 设备上的实际验证分别记录。

## GitHub 检查

GitHub 对每个 PR 运行风险路径分析和凭据扫描，按涉及的原生项目运行构建与测试。普通文档改动跳过原生构建。Linux、Windows 和 macOS 可运行审核工具的本地测试。

```powershell
$env:PYTHONPATH = '.github/scripts/review'
$env:PYTHONDONTWRITEBYTECODE = '1'
python -m unittest discover -s .github/scripts/review/tests -v
```

应用功能验收记录需写清实际设备、系统版本与步骤。个人媒体、NAS 配置、访问令牌和签名文件留在本机。提交与审核见[贡献指南](../CONTRIBUTING.md)及[维护说明](github-maintenance.md)。
