# iOS 适配与开源：这套方案扛不扛得住

> 回答三个问题：后期好不好更新？能不能上 iOS？开源要注意什么？
> 结论：**能，但有 5 个抽象必须现在补，1 个许可证不能选错。**

---

## 0. 三句话结论

1. **维护**：这套架构就是按"长期加功能"选的，单包 feature-first + 端口适配器，加功能=加文件夹。真正的维护压力来自"三套布局 + 标签系统"的表面积，靠共用插槽和 golden 测试压住。
2. **iOS**：Flutter 这一栈能上，播放/锁屏/后台音频都没问题；但**本地库、转码、后台任务**三处 iOS 和 Android 逻辑不同，必须现在抽成接口，否则以后拆要动半个项目。
3. **开源**：可以，但**许可证不要选 GPL/AGPL**——和 App Store 条款冲突（VLC 当年就因此下架）。推荐 **Apache-2.0**。另外签名文件、NAS 账号绝对不能进仓库。

---

## 1. 为什么这套架构适合长期更新

| 设计 | 对"以后更新"的意义 |
|---|---|
| 单包 + 按功能分包 | 新功能只加文件夹，不改老文件；出问题能定位到某个 feature |
| domain / data / presentation 三层 | 换播放器、换数据库、换协议，只动一层 |
| 端口-适配器（MediaSourceAdapter） | 加 WebDAV2 / S3 / DLNA 只是加一个文件 |
| 播放器单一真相源（AudioHandler） | 定时、锁屏、队列只有一处逻辑，不会三处打架 |
| 设计令牌唯一来源 | 换气质/皮肤不改页面 |
| 数据库迁移 + 迁移测试 | 用户升级不炸库 |
| 布局注册表 + 插槽 | 加第四套首页不用重写首页 |

**真正的风险不是"结构"，是"表面积"**：三套布局 × 三种气质 × 五套皮肤，组合很多。控制手段已经写进方案：布局只摆插槽、共用只读视图模型、3 种宽度做 golden 测试、皮肤不许碰播放逻辑。

---

## 2. 现在就要补的 5 个抽象（iOS 前置）

这 5 处如果按 Android 写死，以后上 iOS 就要动筋骨。建议 M0 就建接口，Android 先实现。

| 能力 | 现在的写法（Android） | 应该改成 | 为什么 |
|---|---|---|---|
| 元数据 / 内嵌封面 | 直接调 `MediaMetadataRetriever` | `MediaProbe` 接口 + Android/iOS 两实现（iOS 用 AVAsset） | 平台 API 完全不同 |
| 视频转音频 | `MediaExtractor + MediaMuxer`，ffmpeg 兜底 | `AudioExtractor` 接口 + Android 原生 / iOS `AVAssetReader+Writer` / ffmpeg 仅在 Android 兜底 | iOS 不用 ffmpeg 可省几十 MB，也避开 LGPL 静态链接的麻烦 |
| 本地文件 | SAF / 全盘扫描 + 路径字符串 | `LocalFiles` 接口 + 统一 Uri；Android SAF / iOS 文档选择器 + security-scoped bookmark | iOS 没有"扫全盘"这回事 |
| 长任务 / 后台 | Android 前台服务 | `BackgroundTasks` 接口 + Android 前台服务 / iOS 仅前台执行 | iOS 后台不允许长时间转码 |
| 平台判断 | 散落各处的 `Platform.isAndroid` | 全部收进 `core/platform`，业务层不出现 | 否则 iOS 分支会长满全项目 |

这不是"提前设计"，是**五个已经知道会分叉的点**。现在多写 5 个接口，以后少改 50 个文件。

---

## 3. iOS 与 Android 的真实差异

| 能力 | Android | iOS | 影响 |
|---|---|---|---|
| 息屏/后台播放 | 前台服务 `mediaPlayback` | `UIBackgroundModes: audio` + Now Playing | 都能做，audio_service 已封装 |
| 锁屏 / 蓝牙控制 | MediaSession | MPNowPlayingInfoCenter / MPRemoteCommandCenter | 都能做 |
| 本地库 | SAF 或全盘扫描 | **没有全盘**，只能导入到 App 或读 NAS | iOS 上"本地库"= 导入 + NAS |
| 明文 HTTP 局域网 | network security config 放行 | ATS 限制 + 本地网络权限说明 | 要配置 `NSAllowsLocalNetworking` 和用途描述 |
| 自签证书 | `badCertificateCallback` | 同样可回调，但要加本地网络权限 | 保留"仅对此源忽略证书"开关 |
| 后台转码 | 前台服务可跑完 | 退到后台会被挂起 | iOS 只能前台转，UI 要明说 |
| 文件共享 | SAF / 数据线 | Files App + `UIFileSharingEnabled` | 导入体验不同 |
| 桌面小组件 | AppWidget | WidgetKit | 以后做要两套 |
| 相册（换封面） | READ_MEDIA_IMAGES | Photos 权限 | 文案与流程不同 |

**注意**：iOS 上"NAS 直连 + 播放"是完整体验；"本地导入"会退化成"从 Files 选文件复制进来"。如果你主要在 NAS 上听，iOS 体验不会打折。

---

## 4. 上架 iOS 的三道门槛

1. **一台 Mac + Xcode**（硬性，Windows 上无法打包 iOS）。
2. **Apple Developer Program，99 美元/年**。免费账号也能签，但证书 7 天过期，要反复重签。
3. **审核材料**：隐私政策、`PrivacyInfo.xcprivacy` 隐私清单、本地网络用途说明、无版权内容声明。

两条路线：

- **自签 IPA**（你最早提的）：不需要审核，用 AltStore / SideStore 安装，7 天续签；仍需 Mac 打包。
- **上架 App Store**：需要开发者账号 + 审核；播放器类应用本身没问题（VLC、Infuse 都在），但不能内置任何内容源。

**现在能做的准备**：把 `PrivacyInfo.xcprivacy` 和隐私政策提前写好；把 ATS / 本地网络配置写进 ios/Runner/Info.plist 模板；把转码的"仅前台"提示做进 UI。

---

## 5. 开源要注意的 6 件事

### 5.1 许可证：别选 GPL

| 许可证 | 适合你吗 | 说明 |
|---|---|---|
| **Apache-2.0** | **推荐** | 宽松、带专利授权、与 App Store 兼容；别人可商用但需保留声明 |
| MIT | 可以 | 更短更松，但没有专利条款 |
| MPL-2.0 | 可以 | 文件级 copyleft，改了的文件要开源 |
| GPL-3.0 / AGPL | **不建议** | 与 App Store 条款冲突（VLC 前车之鉴）；AGPL 还会波及服务端 |

参考项目里 Folia 是 AGPL——**只借思路，一行代码都不要拷**，否则你的整个项目会被传染成 AGPL。

### 5.2 绝对不能进仓库

- `android/key.properties`、`*.jks`、`*.keystore`
- `.env`、任何 API key
- NAS 地址、账号、密码、WebDAV 的 FN Connect 域名
- 个人签名证书、Apple 团队 ID
- 测试用的私人音频文件

`.gitignore` 从第一次提交就要写好；CI 签名用 GitHub Secrets 注入。

### 5.3 ffmpeg 的 LGPL

`ffmpeg_kit_flutter_new_audio` 是 LGPL 构建。开源 + 分发 APK 时要在"关于 → 开源许可"里列出 FFmpeg、附 LGPL 文本，并说明如何替换库文件。**iOS 上尽量不用它**（走 AVFoundation），既省体积也避开静态链接的合规争议。

### 5.4 仓库该有什么

```
README.md            截图、功能、构建步骤、路线图
LICENSE              Apache-2.0
CONTRIBUTING.md      如何提 PR、代码风格、提交规范
CHANGELOG.md         每个版本改了什么
.github/workflows/   analyze + test + build APK + Release
docs/adr/            架构决策记录
docs/                方案、飞牛指南、iOS 说明
```

### 5.5 CI 与发布

- 每次 push：`flutter analyze` + `flutter test`。
- 打 tag：构建签名 APK，发 GitHub Release，附更新日志。
- 版本号语义化（1.2.3+123），数据库版本跟 app 版本分开记。
- 发布通道：stable / beta 两个 tag 前缀，设置里可切更新通道（以后做）。

### 5.6 社区成本

开源意味着要回 Issue、看 PR。建议：issue 模板（bug / feature）、PR 模板、明确的"不做什么"清单（不接在线曲库、不做社交），能挡掉一半无效请求。

---

## 6. 更新机制（让"后期更新"真的轻松）

1. **功能开关**：新功能默认关闭，灰度打开；出问题远程关掉，不用发版。
2. **数据库迁移必带测试**：每个 schema 版本一个迁移用例，升级不炸库。
3. **布局/皮肤用注册表**：新增只注册，不改老代码。
4. **依赖每季度升一次**，平时不追新；升级前跑一遍 golden + 集成测试。
5. **ADR**：每次大改写半页"为什么"，半年后你还知道原因。

---

## 7. 我的建议（按顺序）

1. **M0 就把 5 个抽象建好**（MediaProbe / AudioExtractor / LocalFiles / BackgroundTasks / Platform），Android 先实现。
2. **许可证用 Apache-2.0**，第一次提交就放 LICENSE 和 .gitignore。
3. **iOS 放 M6**：Android 稳定后再开；先做自签 IPA，确认体验没问题再考虑上架。
4. **Android 保留 SAF 模式**：现在侧载可以用全盘扫描，但别把它做成唯一路径——以后上 Google Play 或开源给他人用，SAF 才是通行证。
5. **不要把 FFmpeg 当唯一转码方案**：Android 原生通道是主路，iOS 用 AVFoundation，ffmpeg 只是兜底。

一句话：**这套方案能上 iOS、能开源、能长期更新，前提是现在把 5 个接口和 1 个许可证定对。**
