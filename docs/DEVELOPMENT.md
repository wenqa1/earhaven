# 静听开发说明

新客户端在 `rebuild/`，独立于历史的 `native/`。不需要指定本机磁盘或私有环境脚本。应用安装标识为 `com.earhaven.rebuild`，源码构建不会发布到商店。验证时用合成或有权使用的样本。

## Android

重构版使用 [Gradle Wrapper](../rebuild/android/gradle/wrapper/gradle-wrapper.properties)、JDK 21、Android SDK 37，应用最低 Android 10。安装 Build Tools 36.0.0 与 Platform Tools，在 Android Studio 打开 `rebuild/android`，或从根目录在 PowerShell 执行：

```powershell
cd rebuild/android
.\gradlew.bat --no-parallel --max-workers=2 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

macOS 与 Linux 从同目录使用 `bash ./gradlew`。调试 APK 在 `app/build/outputs/apk/debug/`，不作为签名发行包。旧 Android 工程仍需要其独立的 NDK、CMake 和 Gradle 配置，参见[旧工程说明](../native/android/README.md#构建与检查)，不要用旧工程要求替代新版。

## iOS

在 macOS 使用 Xcode 打开 [重构工程](../rebuild/ios/EarHaven.xcodeproj)，选择 `EarHaven` 方案和已安装的模拟器。无需签名的编译：

```sh
cd rebuild/ios
xcodebuild -project EarHaven.xcodeproj -scheme EarHaven \
  -configuration Debug -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

应用最低 iOS／iPadOS 16.2。新系统里的模拟器构建不能替代 16.2 真机、iPad 和锁屏音频验收。旧 iOS 源码在 [native/ios](../native/ios/)，不是这条命令的构建入口。

## 自动验证

在仓库根目录运行 `python3 -B rebuild/qa/check.py` 和 `python3 -B -m unittest discover -s rebuild/qa`。这两条只跑静态检查与离线夹具。重构分支的实际 Android、macOS 检查见[原生重构工作流](../.github/workflows/rebuild-ci.yml)；默认分支的旧版检查不等于新版合格。[发布前核对](../rebuild/docs/release-gates.md)
