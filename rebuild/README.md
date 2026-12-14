# 静听 EarHaven · 原生重构

把本地音乐、白噪声和助眠音频收在一个资料库里。第一版先做好一件事：选一首自己设备上的音频，能听、能暂停、能拖动进度。

这是从零搭建的 **v0 源码**，不是原版的覆盖升级包。按 `6.3achonggou` 分支的目录约定，新工程放在 `rebuild/` 下，与历史工程分开维护。以下路径均相对于本文件。

## 播放页与外观

播放页以歌曲封面为主，底部渐暗以保持歌名和进度可读。优先使用歌曲内嵌的封面，没有可读封面时使用本地生成的插画，不联网取图。

可在「外观」选择 **轻雾、唱片室、极简** 三种风格，搭配 **松雾、深海、琥珀、暮紫、石墨、珊瑚** 六套配色。液态玻璃的磨砂与边缘高光可独立调节。关掉玻璃不会丢失滑块值；在 iOS 开启「降低透明度」时，使用不透明控件。

两个原生应用均提供「跟随系统 / 简体中文 / English」。手动切换后重启检查选择是否保留，切回「跟随系统」后再修改系统语言。系统文件选择器和桌面应用名可能由系统单独决定。

## 后台与锁屏

先在 App 内主动播放本地音频，再锁屏或切到其他 App。已经开始的队列可继续，并可用系统媒体控制切歌、暂停和恢复。应用刚启动或中断结束时不会自行播放。Android 若未能启动媒体前台服务，切出 App 会安全暂停。锁屏与中断行为仍须按[发布前验收](docs/release-gates.md)在真机核对。

## 顺序播放

从「全部」「收藏」或搜索结果中选歌，会按当时显示的顺序建立播放列表。播放页会提示下一首；播完自动接到下一首，最后一首停下。暂停或拖动进度到末尾不会触发自动续播。取消收藏不会打断已经开始的播放。打开「待播队列」可以调整还没播到的曲目，或只从当前队列移出；不会动正在播放的曲目、收藏或原文件。

## 本地收藏

原生重构的曲目身份、旧收藏迁移与数据保护见 [A03 验收说明](docs/library-identity.md)。

在播放页点心形按钮标记曲目，再到「音乐库 → 收藏」查看。收藏保存在本机；Android 仅本次可用的文件不会保留到下次启动。取消收藏只改变列表，不删除原音频，也不删除 iOS 资料库里的文件副本。已移出资料库的曲目不再出现在收藏筛选里；文件访问权失效时，需要重新选择该文件。当前只有一个固定的收藏列表，还不能创建多个自定义歌单。

## 原生工程

- [Android](android/)：Kotlin 与 Jetpack Compose，最低 Android 10。点「打开音频」，选择一首本机音频。本版资料库上限为 96 条；只保存获准长期访问的文件引用，不复制音频。标为「仅本次可用」的文件需要下次重选。能否长期保留访问权取决于文件提供方；原文件移动、被删除或授权失效后需要重新选择。
- [iPhone 与 iPad](ios/)：SwiftUI，最低 iOS / iPadOS 16.2。点「导入音频」，从「文件」选择音频；应用会复制一份到自己的存储空间。同名文件不会覆盖已有副本，请先改名。移除副本不会删除原文件。
- [后续开发与迁移边界](docs/roadmap.md)：先验证本地播放，再做队列、歌单和两种网络来源。旧应用的资料、账号和设置不会自动迁移。

v0 以本地文件、收藏与顺序播放为目标，不包含自定义歌单或网络串流。两端均为独立工程，使用新的应用标识 `com.earhaven.rebuild`。新旧版在桌面上可能都叫「静听」，请通过开发工具启动新工程，保留旧版。首次体验用两首非私密测试音频。先试听、暂停和拖动进度，重开检查原音频是否仍能访问；再分别确认浅色、深色、大字号和语言切换时按钮仍可操作。

## Android · Windows

工程配置：编译与目标 API 37，最低 API 29；Gradle Wrapper 9.6.0、Android Gradle Plugin 9.5.3、Kotlin 2.5.0。

1. 在 Android Studio 打开本目录中的 `android/`，而不是历史工程。安装 Android SDK Platform 37、Build Tools 36.0.0 和 Platform Tools。建议用 JDK 21 运行 Gradle，首次同步需要下载依赖。确认 Android Studio 已识别本机 SDK，或在命令行环境中正确设置 `ANDROID_HOME`。
2. 在本文件所在目录打开 PowerShell：

```powershell
cd android
.\gradlew.bat --version
.\gradlew.bat --no-parallel --max-workers=2 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

macOS / Linux 用 `bash ./gradlew` 替换 `.\gradlew.bat`。成功后在 `app/build/outputs/apk/debug/` 查找调试包，或直接在 Android Studio 选择设备并运行 `app`。编译成功不代表真机音频和界面已经验收。

## iOS · macOS

用 Xcode 打开 `ios/EarHaven.xcodeproj`，选择 `EarHaven` 和已安装的模拟器，按 ⌘R。要只做模拟器编译，可从本文件所在目录执行：

```sh
cd ios
xcodebuild -project EarHaven.xcodeproj -scheme EarHaven \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO build
```

此命令不签发真机包。用真机时需要维护者选择自己的开发团队并配置有效签名。

## 如何验收

在本文件所在目录运行 `python3 -B qa/check.py`（Windows 可用 `py -3 -B qa/check.py`，要求 Python 3.9+），核对工程结构、权限与中英文资源。它不会编译原生 App。下一步按[验收说明](qa/README.md)用合成音频测试导入、播放和异常文件。

## 交付边界

发布前按[发布验收清单](docs/release-gates.md)核对候选包、真机结果、升级与回退方案。

当前工程版本为 `0.1.0`，只说明源码配置，并不代表已有签名 APK、IPA、商店审核或正式发布。未经实际验证的功能不能写进发行说明。
