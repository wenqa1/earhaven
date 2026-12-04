# PR 检查与合并规则

## 目标流程

```text
创建 PR → 自动检查当前提交 → 必要的策略确认与 AI 初审 → 维护者审阅 → 手动合并
```

检查通过后，由维护者结合产品范围、实现质量和验证证据决定合并或要求修改。CI 和 AI 初审都不会自动合并 PR。

## 仓库内自动检查

[`ci.yml`](../.github/workflows/ci.yml)在 Pull Request 和 `main` 推送时运行：

- 判断变更范围，运行维护脚本测试与工作流语法检查。
- 影响 Android 时，执行 Kotlin／Compose Debug 构建、全量 JVM 单测与 Lint。
- 影响 iOS 时，执行 SwiftUI 模拟器构建、启动测试与最低系统版本检查。
- 启用且涉及依赖变更时，执行依赖审查。
- 扫描可达提交历史中的凭据，拒绝被跟踪的私有文件和构建产物。
- 通过 `Native checks` 汇总所有应执行任务的结果。普通文档改动跳过原生构建。

`Flutter checks` 是旧规则集使用的兼容状态名，仅转交 `Native checks` 的结果，不运行 Flutter。当前原生平台检查由各自的工作流执行。

普通 CI 使用只读权限。可信的元数据、策略检查和可选 AI 初审从默认分支读取审核代码，分别申请写标签、评论或提交状态所需的权限，不执行 PR 提供的审核脚本。模型密钥仅在受控的 `ai-review` 环境中使用。配置与权限说明见[维护手册](github-maintenance.md)。

## 策略确认与 AI 初审

CI 或 PR 元数据任务完成后，[`Review policy`](../.github/workflows/review-policy.yml)会检查当前 PR 并生成 `EarHaven / review policy` 状态。涉及工作流、审核规则、权限等敏感路径时，维护者需先独立审核，再从 Actions 的 `Review policy` 页面选择 **Run workflow → main**，填入 `pr_number`、`head_sha` 与 `base_sha`。确认绑定具体 PR、贡献提交和目标分支提交；任一版本变化后重新核对。

可选 AI 初审按照仓库启用状态和受控环境运行；它提供审查意见，不能代替自动测试或维护者的最终决定。

第三方插件的评审也纳入处理。提交或更新 PR 后，在讨论、行内评论和评审记录中查看回复，核对它评审的提交。复现仍存在的问题，补回归检查并更新同一 PR。最后核对新提交的 CI 和评审状态，再交给维护者决定合并。

## GitHub 合并门禁

工作流产生检查结果，GitHub 的分支规则决定能否合并。规则集应保留 PR 流程、禁止强制推送和删除、要求解决审查讨论，以及适用于当前维护人数的审批要求。

仓库现有维护记录使用 `Flutter checks` 和 `Secret scan` 两项兼容门禁。切换到 `Native checks`、`Secret scan` 和 `EarHaven / review policy` 前，先确认相应工作流已进入默认分支，并在当前提交的测试 PR 上验证状态正常产生，再由维护者确认更新规则集。实际启用项以 [GitHub 仓库规则](https://github.com/wenqa1/earhaven/rules)为准。

自动检查通过后仍由维护者手动合并。独立审阅者加入后，可进一步要求至少一位独立批准。
