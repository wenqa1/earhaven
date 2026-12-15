# 发行候选证据 · 开发包只读预检

**不会把当前包标为可发行。** 此工具不构建、不安装、不签名、不访问网络、不上传、不解压包内容。当前只收本地已构建的 Android 调试 APK，或将已构建 iOS 模拟器 `EarHaven.app` 单独包在根目录下所得的 ZIP；拒绝非调试 APK、AAB、真机包和设备归档。归档仅是度量载体，不替代 Release Archive。

## 记录提交与精确制品

1. 构建时，在干净的重构检出中用 `git rev-parse --verify HEAD^{commit}` 记录完整提交号、工具链、任务和产物摘要；保留与制品相连的构建任务记录。不知道原构建来自哪个提交，就不要用当前 HEAD 倒填。
2. 复核时，使用与构建时记录的相同提交。工具只读取 Git 的固定公共说明和资源，不采集环境变量值、绝对路径、作者身份、私钥、设备日志或应用数据。工作区脏、输入包摘要在检查期间变化、包内版本与该提交声明不符时不会输出证据。以下的 `BUILT_FROM`、`APK`、`SIM_PRODUCTS` 和 `WORK` 由使用者预先填写；`WORK` 位于检出之外，且仅用于测试。

```sh
# 在仓库根目录；两种输入任选一种，分开放入自己的 WORK。
python3 -B rebuild/ci/release_candidate_evidence.py --built-from "$BUILT_FROM" android-debug "$APK" \
  > "$WORK/release-evidence.json"

# 若有现成模拟器 .app、但尚无要度量的 ZIP，在临时目录建立一次包装件：
(cd "$SIM_PRODUCTS" && /usr/bin/zip -X -q -r "$WORK/EarHaven-simulator.zip" EarHaven.app)
python3 -B rebuild/ci/release_candidate_evidence.py --built-from "$BUILT_FROM" ios-simulator \
  "$WORK/EarHaven-simulator.zip" > "$WORK/release-evidence.json"
```

3. APK 使用本机 Android SDK 的 [apkanalyzer](https://developer.android.com/tools/apkanalyzer) 读取打包后清单与 Debug 标记，再执行现有离线权限守卫；iOS ZIP 仅读两个固定 plist，核对模拟器平台和已打包的隐私配置。JSON 中的制品 SHA-256 覆盖实际输入的整份 APK/ZIP 原始字节，不是排除个别条目的归一化摘要。重新压缩模拟器产物即可能有不同 SHA-256。清洁源码、相同版本与哈希**不证明**二进制来自声明的提交，也**不证明**重建可逐字节相同。Android 解码后 XML 摘要还依赖 apkanalyzer 版本；不是包 SHA 的替代品。

**最终证据文件白名单：** 此收集器只允许 `release-evidence.json` 进入这一批证据；先确认命令退出码为 0，再保留该文件。APK/ZIP、源码目录、完整 Gradle/编译日志、工程用户设置、测试素材、不受控截图、缓存、签名材料均不随该 JSON 转交。脚本的 ZIP 结构安全检查不是运行时合规，也不是最终发行包的文件白名单。正式渠道需独立审批允许输出的确切文件名与摘要，核对 staging 目录无多余文件；本次不建立发布目录或上传。

## 推送前：Git 源级变更台账

在常规干净的 `6.3achonggou` 本地分支运行。将台账保存在仓库之外，不随本轮单件 `release-evidence.json` 证据混发：

```sh
python3 -B rebuild/ci/review_candidate_delta.py --head "$(git rev-parse --verify HEAD^{commit})" \
  > "$WORK/candidate-delta.json"
```

- 比较锚点是暂存审查基线 `4ed36df33825d7254ff4b9988dd594a9c9fd072e`，要求已存在于本机且是候选祖先，不自动拉取或调整基线。工具拒绝脏工作树、分支不对、提交缩写和基线缺失，不写 Git。
- `0` 表示只过源级检查，`3` 表示有待审项（仍输出带 HOLD 的台账），`1` 表示读不到有效输入。三种情况都不是发布/合并许可。对照 Android 的默认应用标识、版本、构建号和 iOS Debug、Release 各自的目标设置；最终 APK/AAB 或 Archive 仍须单独核验。
- 工作流、本地 Actions/审核脚本、重构 CI 辅助文件、Android 各源集清单/配置 XML、iOS 隐私清单/能力/签名设置、主要平台构建配置改变即 HOLD，不靠猜测脚本里有没有 `publish`。依赖锁和签名交维护者单独决定，工具不读取密钥内容。无变化只是与此基线一致，不代表 GitHub 实际设置、远程 Action、所有执行路径或最终合并权限经过认证。
- **在推送前运行**：离线台账不会接触 GitHub，也不会替你停止新工作流触发或更改 Actions/分支保护。看到 HOLD 则先核对变更，不更新锚点来躲检查。当前仍未发布，签名/上传须另获许可。

回归：`python3 -B -m unittest discover -s rebuild/qa -p test_review_candidate_delta.py`。

## 依赖、许可与放行尚需另做

- **解析结果不是源码清单。** 在已授权的干净候选构建中，保留 Gradle、AGP、JDK/SDK 版本和仓库/锁定记录。可用 `./gradlew --offline :app:dependencies --configuration releaseRuntimeClasspath` 回看该候选实际选中版本和来源链；检查是否有 `FAILED`、未解析、替换模块，记录变体，必要时补真实解析出的组件/工件哈希报告。离线缓存缺失即未验证，不得由 Debug、直接声明或空列表顶替。[Gradle 依赖报告说明](https://docs.gradle.org/current/userguide/viewing_debugging_dependencies.html)。
- **解析结果也不是打包清单。** Release 优化、DEX/资源合并或剔除、原生库与 ABI、R8 规则、复制进包的素材等都会改变实际分发内容。按正式构建产物对照许可、通知和对应源码；AAB 和实际获分发的 split APK 不是一份文件，不共用哈希或只看 base APK。[Android App Bundle 格式](https://developer.android.com/guide/app-bundle/app-bundle-format)。iOS 分开核对 Release Archive、真实嵌入框架/资源/隐私清单和渠道导出的安装包。
- JSON 的公共来源摘要只是为了追到对应提交的 LICENSE、项目范围、图标与构建配置，不等于证明授权、供应链完整或 SBOM。依赖和资源逐项记录来源、版本、摘要、适用许可及复测证据；维护者另审各渠道 GPL、署名、对应源码、签名与发布要求。短期调试输出不能作为相同应用 ID 的升级、分发签名或真机测试证据。见[发布门槛](../docs/release-gates.md)和 [G04 基线](../docs/g04-audit-7e6f671.md)。

## 本地回归

```sh
python3 -B -m unittest discover -s rebuild/qa -p test_release_candidate_evidence.py
```

覆盖精确提交和干净检出规则、公共来源文件名单、整件摘要、危险 ZIP 路径/重名、归档中 PLIST 选择、APK 权限门、本体版本不符和报告失败边界。样本为合成 ZIP、解码后清单与替身 Git 输出，**不是** SDK 实际打包、商店验证或 releaseRuntimeClasspath 证据。
