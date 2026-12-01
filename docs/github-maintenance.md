# 静听 GitHub 维护手册

## 日常怎么用

| 阶段 | 谁处理 | 你能看到什么 |
| --- | --- | --- |
| GitHub 自动检查 | GitHub Actions | 变更分类、凭据和依赖检查、相关平台的构建、测试与分析结果。 |
| 可选初审 | 你配置的模型 | 符合触发条件时给一份初步报告，异常时说明不可用，继续人工审核。 |
| 深入审核 | Codex 的 `github-maintainer` 技能 | 一分钟中文结论、风险、实际验证结果、技术证据及建议回复。 |
| 最终决定 | 仓库维护者 | 看报告，决定要求修改、暂缓或授权合并。 |

贡献者可以在 Issues 选择规范表单。自动回复核对必要信息、给排查线索和标签。「待处理」表示刚进入分诊，收到「等待补充」或「疑似重复」时可以编辑 Issue 或补充说明。「需要维护者确认」表示需要人工判断，潜在敏感内容请改用私密报告。维护者负责确认问题。PR 从当前头部提交重新检查，模型意见供进一步审核参考。合并由仓库 Ruleset 和当前提交的必过检查控制。新分诊、可信审核和自动初审需要工作流先合入默认分支，之后才会处理仓库对应的事件。主分支迁移在[草稿 PR #14](https://github.com/wenqa1/earhaven/pull/14)中审查。

在静听仓库里打开 Codex，可以直接说：

- `用 $github-maintainer 巡检静听最近一周的 Issue 和待审核 PR。`
- `用 $github-maintainer 深审指定 PR，讲清修复效果、已验证范围和风险。`
- `用 $github-maintainer 对比这次和上一次的审核，告诉我还有什么问题。`

如要代为合并，先确认报告里的 PR 编号和完整提交 SHA，再授权对应版本。Codex 会重新查询 GitHub，确认检查、冲突和讨论状态。涉及外部贡献者的回复、关闭 Issue、保护规则和正式发布也由维护者决定。

## 两端怎么检查

Android 使用 LastWave Native 派生的 Kotlin 和 Jetpack Compose 工程。配置 Android SDK、NDK、CMake 和 JDK 后，从 `native/android` 执行：

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Windows 在 E 盘工作区加载 `.local/env.ps1` 后使用 `gradlew.bat`。已知基线失败与 Lint 诊断需按 PR 的检查报告核对。构建出 APK 表示打包成功，具体功能还要查看对应测试证据。

SwiftUI 工程位于 `native/ios`。在 macOS 上用 Xcode 打开 `native/ios/EarHaven.xcodeproj`，选择共享的 `EarHaven` scheme 和已安装的 iOS 模拟器后运行 Build 与 Test。产品支持目标为 iOS 和 iPadOS 16.2 起。不同模拟器版本和真机的验证范围应分别记录。

更改原生工程或共享构建规则时，CI 执行受影响的平台任务。普通文档改动执行通用检查。iOS CI 会校验编译产物的最低系统版本为 16.2，并在托管环境可用的 iPhone 模拟器上运行启动测试。iOS 16.2 实机以及 iPad 实测另行记录。旧版 Flutter 目录用于查历史功能，原生客户端的验证入口为各自的工程。

## 主分支怎么切换到新检查

当前主分支规则集需要 `Flutter checks` 和 `Secret scan`。迁移版本保留 `Flutter checks` 这个状态名，由它转交 `Native checks` 的结果。兼容任务只读取检查结论，实际构建使用 Kotlin 和 SwiftUI。`Secret scan` 继续检查凭据和私有文件。

CI 或 PR 元数据任务完成后，可信的 `Review policy` 从默认分支运行。能准确定位当前 PR 时，它会发布绑定提交的 `EarHaven / review policy` 状态。更改工作流、审核规则、权限配置等敏感内容时，维护者先独立审核，再从 Actions 的 `Review policy` 页面选 **Run workflow → main**，填入 `pr_number`、`head_sha` 和 `base_sha`。确认同时绑定 PR 编号、贡献提交和目标分支提交。版本发生变化后，按当前的两个完整 SHA 重新审核。

正式切换时，先确认新工作流已经进入默认分支，并用测试 PR 上的当前提交验证 `Native checks`、`Secret scan` 和 `EarHaven / review policy` 三项都正常出结果。再由维护者批准规则集变更，用上述三个已验证的检查替代过渡配置。保留 PR 流程、禁止强推和删除、要求解决讨论，以及适用于单维护者的审核方式。

## 依赖检查

仓库配置了 Dependabot 每周检查 GitHub Actions 及 `native/android` 的 Gradle 依赖版本。新增 Gradle 或 Swift 依赖时，需要在 PR 写用途、许可、项目维护情况和对两端构建的影响。

GitHub 的依赖图已查询验证，Dependabot 漏洞提醒已开启，Actions 变量 `DEPENDENCY_REVIEW_ENABLED` 已设为 `true`。涉及依赖文件的 PR 会触发 GitHub 依赖差异审查。本次依赖差异通过记录覆盖到了 GitHub Actions。Gradle 与 Swift 的漏洞扫描覆盖需要实际依赖进入仓库依赖图后确认。

## 哪些文件留在本机

把个人音视频、私有截图、抓包和调试日志、资料库备份、NAS 配置与签名材料放在工作区的 `.local/private/`。提交公开截图前检查画面与元数据，演示优先使用合成数据。提交前核对暂存文件，避免把本机配置打进安装包或发送到 GitHub 的评论和附件。凭据使用本机安全配置或 GitHub 的环境 Secrets。

GitHub 的 `Secret scan` 会拦下已被跟踪的私有文件，扫描可达的提交内容，并以检查结果报告失败。发现异常后在本机核对具体内容。

## 可选的 AI 初审怎么配置

AI 初审当前关闭。准备接入时，先确认所选中转服务的费用和公开源码处理条款，再按下表设置。仓库变量在 **Settings → Secrets and variables → Actions → Variables**，审核专用 Secrets 在 **Settings → Environments → ai-review** 中。该环境仅允许 `main`。

| 放置位置 | 名称 | 值 |
| --- | --- | --- |
| Repository variable | `AI_REVIEW_ENABLED` | `true` 开启，`false` 或留空关闭。 |
| Repository variable | `AI_MODEL` | 中转服务实际支持的模型名称。 |
| 审核环境 Secret | `AI_BASE_URL` | HTTPS 的 OpenAI 兼容接口基址。 |
| 审核环境 Secret | `AI_API_KEY` | 审核专用、设有额度限制的 API Key。 |

仓库所有者提交的公开 Issue 和已通过原生检查的正式 PR 可以自动进入初审。其他贡献者的问题先由基础分诊处理，外部 PR 可直接交给 Codex。GitHub 无法把外部 PR 的检查准确关联到当前提交时，AI 同样交由 Codex。维护者可在 **Actions → AI preliminary review → Run workflow → main** 发起额外初审，使用 `kind`、`number` 和 `revision` 指定目标。PR 的 `revision` 是完整提交 SHA，Issue 的 `revision` 是 Issue 或作者最新补充留言的 UTC 更新时间。资料不完整、风险未知或涉及审核规则时，继续用 Codex 核查。相同资料版本复用已有结果，模型调用受频次、大小和超时限制。每日 12 个候选任务是工作流软限制，专用 Key 的实际日额度需要在中转服务侧设置。碰到可能含敏感信息的文本、日志、附件链接、账户或设备路径时，模型流程会停止发送并交给 Codex。

更换模型时更新 `AI_MODEL`，更换服务时一并更新接口地址和专用 Key。保持 Key 在审核环境的 Secrets 内，维护时只核对是否存在和是否可用。关闭开关后，GitHub 基础检查和 Codex 审核可以继续。若无需保留服务配置，可在 GitHub 删除这两个 Secrets，再到服务方撤销对应 Key。

## 怎样停用或回退

- 停用 AI 优先把 `AI_REVIEW_ENABLED` 设为 `false`。短期停用分诊或初审工作流时，可以从 Actions 页面临时禁用对应的非必过工作流。恢复后，后续符合条件的事件会重新运行。
- 回退文件通过新的 PR 撤销维护配置提交。先检查 Ruleset 当前绑定哪些检查名称，确保回退后它们仍有结果。涉及必过检查改名或撤除时，请维护者批准对应 Ruleset 的变动，再按可用性顺序切换。保留凭据扫描、主分支保护与人工合并。
- 安全问题通过[私密报告](../SECURITY.md)提交。自动标签、机器人报告、日志和附件里只放可公开的信息。供应商超时、额度不足或报告格式无效时，查看 Actions 结论，交给 Codex 审核。
