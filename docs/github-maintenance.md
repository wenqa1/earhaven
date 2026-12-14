# 静听仓库维护

## 先识别变更范围

- `rebuild/`：Android 与 iOS 原生重构，用[重构专用检查](../.github/workflows/rebuild-ci.yml)核对当前提交。报告分别写编译、单测、模拟器、真机与未验证；旧版 CI 通过不算重构验收。
- `native/`：默认分支原生客户端，用现有原生检查、凭据扫描与策略检查；保留旧版的安全和兼容证据。
- 根目录、工作流、权限范围、仓库规则和许可文件：独立审核。不为了减少文件改弱检查，也不在功能分支改变默认分支保护规则。

## 日常检查

优先查看当前 PR 头部提交、目标分支、原始差异、全部相关 Actions 和未解决的讨论。观察到的结果要区分实际复现、静态推断和缺证据。自动初审可有可无，不替代维护者决定；涉及外部服务时，不把未脱敏的内容、附件、设备路径、媒体和令牌送出去。

旧版可选初审的详细参数见[历史维护说明](https://github.com/wenqa1/earhaven/blob/f91046f7d8b1de2caabfaad633e7f1762e79f15d/docs/github-maintenance.md#可选的-ai-初审怎么配置)，不表示重构需要启用它。现有表单、PR 元数据、可信策略和扫描是互相连着的，不因流程名称看似重复而关闭。主分支的规则与权限以仓库当前配置和[审核策略](github-pr-policy.md)为准；文档不代表已经更改这些设置。合并和发布须另行授权并重新核对确切提交。

## 本地验证和安全边界

- 应用构建命令见[开发说明](DEVELOPMENT.md)。只读检查审核脚本可运行 `PYTHONPATH=.github/scripts/review python3 -B -m unittest discover -s .github/scripts/review/tests`。
- [仓库维护参考](../.agents/skills/github-maintainer/SKILL.md)保留报告模板和安全核对，不绑定特定客户端、模型或审批能力。
- 公开回复只写必要、脱敏且可复核的信息。个人音视频、NAS 连接、账号、凭据、签名和未脱敏证据留在私有位置。安全报告见 [SECURITY.md](../SECURITY.md)。
