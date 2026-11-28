# PR 检查与合并规则

## 目标流程

```text
创建 PR → GitHub Actions 自动检查 → 检查全部通过 → 维护者审阅 → 合并到 main
```

自动检查负责发现格式、分析、测试、构建和凭据问题。检查通过后由维护者判断产品范围、实现质量和验证证据，再选择合并或要求修改。CI 绿灯本身不会触发自动合并。

## 仓库内自动检查

`.github/workflows/ci.yml` 在 Pull Request 和 `main` 推送时运行以下必需任务：

- Dart 格式检查
- Flutter 静态分析
- Flutter 测试
- Android Debug APK 构建
- Gitleaks 凭据扫描，检查当前改动及历史提交

所有工作流仅申请只读仓库权限。PR 检查不需要仓库写权限或个人访问令牌。

## GitHub 仓库合并门禁

工作流文件只负责产生检查结果。必须在 GitHub 仓库设置中将规则绑定到 `main`，Git 才会拒绝绕过检查的合并。维护者需在 `Settings → Rules → Rulesets` 新建 Active ruleset，并选择 `main` 分支：

1. 阻止删除分支和强制推送。
2. 要求通过 Pull Request 才能合并。
3. 要求以下状态检查全部通过：`Flutter checks`、`Secret scan`。
4. 要求解决所有已提交的审查对话。
5. 单人维护阶段允许仓库所有者在自动检查通过后亲自审阅并决定是否合并。协作者加入后应启用至少 1 位独立审批。
6. 不启用自动合并。维护者应在检查完成后明确点击合并。

规则集已启用，绕过名单为空。最新提交必须通过由 GitHub Actions 提供的两项指定检查，分支需与 `main` 同步。单人维护阶段由维护者手动决定是否合并。独立审阅者加入后可将必需批准数调为 1。

[查看仓库规则集](https://github.com/wenqa1/earhaven/rules/28284004)
