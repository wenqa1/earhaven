# G04｜发布隐私、许可与签名检查底稿

**结论：NO-GO。** 仅对应 [7e6f6711bff9a52fc5814fec1c7b20dcfd778af9](https://github.com/wenqa1/earhaven/tree/7e6f6711bff9a52fc5814fec1c7b20dcfd778af9/rebuild)，树 `e699d57fbe968316ad264565e0b64013fa5b65ce`。查看重构工程 36 个 Kotlin、22 个 Swift 生产源文件及清单、资源、构建和 CI 定义；未以旧工程或别的提交代验。两端 `com.earhaven.rebuild`，0.1.0 (1)。这是源码与合成回归基线，不是候选包验收、商店声明或法律结论。后续修复请另记 SHA，不将本快照当作实时状态。

## 数据流及包检查

| 范围 | 本快照可证实 | 放行前仍须核验 |
|---|---|---|
| Android 本地 | `AndroidManifest.xml` 仅声明 `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK`；媒体服务私有，启动 Activity 导出，`allowBackup=false`。系统文件/目录选择器 → 只读授权 → 本地引用。私有偏好存 URI、目录授权与文档标识、曲名、收藏、歌单、用户标签、续播及外观；歌词副本在 `noBackupFilesDir`。见 `MainActivity.kt:73–87,180–225,515–524,689–691,1220`、`LocalLibrary.kt:139–167`。 | 核对发行包全部合并权限、导出组件、备份及可调试状态。真机测撤权与重授、删除后授权释放、冷启动与换机；[Android 备份说明](https://developer.android.com/identity/data/autobackup)明确部分厂商仍可设备间迁移。文件提供方也可能自行联网。 |
| iOS 本地 | Files 授权 → 临时复制与验证 → Application Support 下的 Audio、目录、收藏及独立歌单；外观等用默认偏好。续播目录、歌词设置备份排除提示；没看到对音频、目录及歌单同样设置。见 `AudioLibrary.swift:46–104,152–215,230–233,284–308`、`LocalLyricsStore.swift:43–58`。 | 逐类决定保存/删除与恢复策略，区分不可替代的用户副本和可重建缓存；检验备份、恢复、替换、清理和失败回退。[Apple 备份说明](https://developer.apple.com/documentation/foundation/optimizing-your-app-s-data-for-icloud-backup)提示排除标记不等于绝不备份。 |
| 系统媒体 | Android `BackgroundPlaybackService.kt:152–154,211–236` 标题通用。**本快照 iOS 默认存在曲名外显风险**：`NowPlayingBridge.swift:37–48,81–88,135–145` 先发布文件名，再可能发布嵌入标题；过滤路径及排除系统推荐都不是隐藏标题。 | 默认只送中性标签、进度与控制。给合成文件名、内嵌标签、封面不同识别标记，复测首帧、异步回调、切歌、停止、锁屏、控制中心、蓝牙与车载；敏感标记不得出现，遥控仍可用。不能用模拟截图代替。 |
| 来源与网络 | Android `WebDavDirectoryReader.kt` 仅有注入接口，未见真实加载器；iOS `WebDAVDirectoryReader.swift:92–145` 有匿名 HTTPS 临时会话，不用持久缓存、Cookie 或凭据存储，拒绝重定向，未见产品入口调用。iOS 源 Info.plist 只有后台 audio，未声明局域网用途。 | 不承诺绝无外联。生产连通前分别审查 WebDAV、个人飞牛的用户主动授权、LAN 拒绝和恢复、TLS、按账号隔离、退出清理与本地可用性。只用授权测试环境核验最终流量、日志和错误报告，不能凭离线解析器放行。 |
| iOS 隐私 | `PrivacyInfo.xcprivacy` 列入 PBX 资源；声明跟踪为否、跟踪域和收集类型为空，所列原因仅 UserDefaults / CA92.1。源检查仅解析 XML；`ci/check_background.py` 仅查打包 Info.plist 标识和 audio。 | 复核 Archive 内真实隐私清单、各 SDK、实际 API 与理由、权限、entitlements 及数据流。按 [Apple 必需理由指引](https://developer.apple.com/documentation/bundleresources/describing-use-of-required-reason-api) 确认，不因文件存在就推断完整合规。 |
| Android 离线守卫 | 用该提交的 `qa/test_packaged_network_policy.py` 和 `ci/check_background.py` 在内存运行：两个测试通过；普通、sdk-23、sdk-m 三种标签 × INTERNET、ACCESS_NETWORK_STATE、ACCESS_LOCAL_NETWORK 共 9 种声明均被拒。 | 额外负例：合成清单中 sdk-m 的 FOREGROUND_SERVICE_LOCATION 以及三种标签的 RECORD_AUDIO 均会被**包检查器**接受。这是检查范围缺口，不是应用请求了这些权限。补齐标签一致性及经审核的权限差异清单，复核每个发行渠道的真实合并包。 |

## 依赖与素材溯源

- Android：min 29，compile/target 37。Gradle 9.6.0（发行 ZIP 固定 SHA-256）、AGP 9.5.3、Kotlin/Compose 插件 2.5.0。直接声明：Compose BOM 2026.09.00、foundation、material3、material-icons-extended，activity-compose 1.13.0，lifecycle-runtime-compose / lifecycle-viewmodel-compose 2.11.1，kotlinx-coroutines-android 1.11.0。JUnit 4.13.2、org.json 20251224 仅为测试声明。
- iOS：16.2 起，项目配置 Swift 5.0；PBX 显式 Frameworks 阶段为空，未见外部包引用，使用 SwiftUI、AVFoundation、MediaPlayer 等平台框架。**直接声明不等于最终清单**：从 releaseRuntimeClasspath、最终 APK/AAB、Archive 和嵌入资源逐项生成含版本、来源、哈希、许可及署名要求的 SBOM，另查构建工具与分发的 Wrapper；不得照抄旧工程通知。
- 图标首次引入提交 / Git blob（短标识）：Android `drawable/earhaven.xml` 为 `2e164a3 / f2779e8`；iOS `AppIcon.png` 为 `eea3319 / 745aaca`（PNG 头 1024×1024，8 位 RGB）；文档 `earhaven-icon.svg` 为 `eea3319 / c1c0fac`。同期提交不能证明 PNG 由 SVG 渲染，也不证明权属。播放背景为文件内嵌图或代码绘制兜底（`ListeningPlayer.kt:73–114`、`ListeningRoom.swift:754–865`）。逐项确认图标源稿、作者授权、系统符号/Material 图标与展示素材适用范围；商店截图只用授权或自制样本。

## 放行条件（全部待核）

- [ ] 根 README 指定 GPL-3.0-only；依[该版 LICENSE](https://github.com/wenqa1/earhaven/blob/7e6f6711bff9a52fc5814fec1c7b20dcfd778af9/LICENSE) §§1、4–6、10、12 核对版权、许可与无担保声明、修改日期、涵盖范围和适用的交互界面告知。按实际分发方式提供与二进制匹配的完整对应源码和必要构建/安装/运行脚本；若走 §6(d)，在下载处明确等价、无额外收费的源码获取方式。另审适用的安装信息条件与渠道附加限制；冲突未解不放行。第三方与素材逐项复核，不推定已获授权。
- [ ] `.github/workflows/rebuild-ci.yml:47,81,221–228` 为 Android Debug 检查与未签名 iOS 模拟器构建定义。Android 未见发行签名配置；iOS Automatic 不代表已有团队、证书或归档。候选冻结后须经授权独立核验递增构建号、制品 SHA-256、公开证书指纹、渠道安装包与归档验证、原位升级及停发恢复。签名私钥和凭据不得入库。
- [ ] 每渠道分别记录提交、候选标识、设备/系统、结果、脱敏证据、复测人。核对中英隐私政策、数据安全与后台媒体用途、真实截图、支持入口和已知限制。缺证据仍 NO-GO；本表不触发签名、上传、合并或发布。
