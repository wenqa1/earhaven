# iOS 16.0 最低版本验收

**用户要求：最低 iOS 16.0。** 此页是验证方法和证据边界，不是已经支持 16.0 的发布声明。发布候选必须记录 Debug 与 Release 的实际打包结果，随后在真实 16.0 环境复验。

| 证据 | 能说明什么 |
| --- | --- |
| [8e8364d4 · 两种配置](https://github.com/wenqa1/earhaven/actions/runs/49602204057/job/152748299627) | Xcode 26.6、模拟器 SDK 26.5：Debug 和 Release 均以 16.0 编译，两个未签名模拟器包均通过 `MinimumOSVersion=16.0` 检查。该提交早于首页和外观改版。 |
| [479d174d · 新版首页与外观](https://github.com/wenqa1/earhaven/actions/runs/49682971487/job/153036870888) | Xcode 26.6、模拟器 SDK 26.5：两种配置解析出的部署目标均为 16.0。Debug 的 arm64、x86_64 两种架构均编译成功，模拟器包最低版本为 16.0。**本次未构建 Release 包**，也未在 16.0 系统上启动应用。 |
| [780fb5fa · Xcode 26.6（17F113）](https://github.com/wenqa1/earhaven/actions/runs/49500557243/job/152389621920) | 普通未签名模拟器构建成功，但编译日志明确是 arm64 / x86_64 的 `apple-ios16.2-simulator`；该构建不能作为 16.0 门槛的证据。 |
| [5a138b55 · iOS 18.5 语言](https://github.com/wenqa1/earhaven/actions/runs/49491139689/job/152357833567)、[2aa02c1 · iOS 18.5 MP4](https://github.com/wenqa1/earhaven/actions/runs/49498870459/job/152383898487) | 保留原提交上的模拟器结果；不是 16.0 启动、系统文件选择、实声、锁屏或设备运行验证。 |
| [Apple 的 Xcode 版本矩阵](https://developer.apple.com/xcode/system-requirements/) | Xcode 26.6 的 iOS/iPadOS 部署目标区间包含 16.0，正常构建可以继续用它；是否通过本工程的 API 可用性检查和打包，以新提交的原生构建为准。工具链支持部署目标不等于当前 CI 有已启动的 16.0 模拟器。 |

## 首页与外观的 API 兼容性

- [首页](../ios/EarHaven/ListeningRoom.swift)的 [AnyLayout](https://developer.apple.com/documentation/swiftui/anylayout)、[字距](https://developer.apple.com/documentation/swiftui/view/tracking%28_%3A%29)和[外观页](../ios/EarHaven/Appearance.swift)使用的[带字重系统字体](https://developer.apple.com/documentation/swiftui/font/system%28_%3Adesign%3Aweight%3A%29)均从 iOS 16.0 可用。外观页的 [LazyVGrid](https://developer.apple.com/documentation/swiftui/lazyvgrid) 从 14.0 可用。
- [主页按钮](../ios/EarHaven/HomeGlassControls.swift)仅在编译器 ≥ 6.2、系统 ≥ 26.0 且样式允许时使用原生 [glassEffect](https://developer.apple.com/documentation/swiftui/view/glasseffect%28_%3Ain%3A%29)。iOS 16.0 使用 [Material](https://developer.apple.com/documentation/swiftui/material) 或实色背景。真机还需检查降低透明度、增强对比度及使用大字号时按钮是否清晰。

**不启动模拟器的复验：**向 `6.3achonggou` 推送涉及 `rebuild/**` 或 `.github/workflows/rebuild-ci.yml` 的改动，在最后一条提交消息中加 `[ios-minimum-16]`，不要叠加截图标记。[工作流](../../.github/workflows/rebuild-ci.yml)的 Release 步骤按推送消息判断，手动运行不等价。核对同一提交的两项证据：

1. 在 Debug 和 Release 的 EarHaven Swift 编译命令中确认各架构的目标为 `*-apple-ios16.0-simulator`，没有 `-disable-availability-checking`，编译及链接成功。[Swift 的可用性检查](https://docs.swift.org/latest/documentation/the-swift-programming-language/controlflow/)只覆盖编译路径，不证明旧系统上的运行效果。
2. 确认两种配置各自生成的 `.app` 都通过下方检查。Release 步骤跳过或取消时，只记录实际完成的步骤，不能把部署设置当作包的结果。

## 工程与打包门槛

按 [Apple 的 MinimumOSVersion 说明](https://developer.apple.com/documentation/bundleresources/information-property-list/minimumosversion)，修改 Xcode 部署设置，**不**手工给源码 `Info.plist` 填此键。用 Xcode 解析的两种构建设置和各自生成的 `.app/Info.plist` 检查，防止仅修改 Debug、错误覆盖设置、读到源码 plist 或拿历史包代替。

在 macOS 干净检出执行。这里用模拟器 SDK、明确关闭签名，只核对工程和打包，不生成或部署发布包：

```sh
set -eu
project="$PWD/rebuild/ios/EarHaven.xcodeproj"
scratch="$(mktemp -d)"
for config in Debug Release; do
  xcodebuild -project "$project" -scheme EarHaven -configuration "$config" \
    -destination 'generic/platform=iOS Simulator' -derivedDataPath "$scratch" \
    CODE_SIGNING_ALLOWED=NO -showBuildSettings -json > "$scratch/$config-settings.json"
  python3 -B rebuild/ci/check_ios_minimum.py settings "$scratch/$config-settings.json" \
    --configuration "$config" --platform iphonesimulator
  xcodebuild -project "$project" -scheme EarHaven -configuration "$config" \
    -destination 'generic/platform=iOS Simulator' -derivedDataPath "$scratch" \
    CODE_SIGNING_ALLOWED=NO build
  python3 -B rebuild/ci/check_ios_minimum.py package \
    "$scratch/Build/Products/$config-iphonesimulator/EarHaven.app" --platform iphonesimulator
done
```

逐个记录提交、Xcode/SDK 版本、构建配置、打包物身份和日志中的 `[MinimumOSVersion=16.0]`。正式 Archive 另用同一脚本的 `package ARCHIVE.xcarchive/Products/Applications/EarHaven.app --platform iphoneos` 检查原始归档，不能拿未签名模拟器包代替。编译后元数据也不能代替实际启动。

合成单测：`python3 -B -m unittest discover -s rebuild/qa -p test_ios_minimum.py -v`。包含旧配置 16.2、缺失键、错误 App/SDK、拿 Debug 冒充 Release 等拒绝用例。这些模拟 plist/构建设置不记作真实打包通过。

## 最低系统运行验收

1. **有官方 16.0 模拟器时：**按 [Apple 的运行时安装说明](https://developer.apple.com/documentation/safari-developer-tools/adding-additional-simulators)安装，先用 `xcrun simctl list runtimes` 核对已启用版本确为 16.0。在其上安装与交付同提交的模拟器产物，按默认、冷开、异常文件和界面路径复测。只看到 iOS 18.5 或其他 16.x 就写“iOS 16.0 模拟器未测”，不人工改版本标记。
2. **候选真机：**通过 [Apple 的模拟器／真机测试流程](https://developer.apple.com/documentation/xcode/running-your-app-on-simulated-or-physical-devices)，在获准的、实际运行 iOS 16.0 的 iPhone 安装同一候选。记录机型、系统完整版本、签名构建号；走首次启动、六语/深色设置、系统文件选择、音频/视频、布局、真实耳机/后台、VoiceOver 与同签名升级。iPad 实机按 Apple 已公开该机型的 16.x 系统单独记；不要把 16.0 的共享部署元数据当成存在 iPadOS 16.0 公开测试设备。[Apple 的 iPadOS 16 发布记录](https://www.apple.com/newsroom/2022/10/ipados-16-is-available-today/)及[版本说明](https://support.apple.com/en-us/108050)以 16.1 为首个列出的版本。
3. **无可用环境：**保留“实际 iOS 16.0 未验证”阻断，不宣称经测兼容，不为此擅自降级设备、签发或发布。18.5 与 26.x 结果继续只作各自系统/工具链证据。

将同提交证据填回[首发验收记录](../docs/first-release-evidence.md)。最低版本的设置、打包、原生运行与发布是四种不同结果。
