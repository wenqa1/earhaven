# 参与 EarHaven

感谢你愿意帮助改进耳畔。项目目前处于重建阶段，功能与架构仍会快速调整。提交较大功能前，建议先开 Issue 对齐范围，避免重复实现。

## 开发环境

本机开发使用仓库约定的工作区和工具链。Windows 下从仓库根目录加载环境：

```powershell
. .\.local\env.ps1
flutter pub get
```

提交前运行完整本地检查：

```powershell
dart format --output=none --set-exit-if-changed lib test tool
flutter analyze
flutter test
flutter build apk --debug
```

CI 会再次执行这些检查并构建 Android APK。通过本地检查不代表真实设备、锁屏播放、文件授权或 NAS 已验收，相关改动需要在 PR 中写清验证设备与结果。

## 代码约定

- Flutter 单应用，以仓库根目录作为唯一工程入口。
- 新功能优先按 `lib/features/<功能>/` 组织，页面放在 `presentation`，领域规则和数据访问保持边界清晰。
- 视觉实现沿用 `lib/design` 和 `lib/app/theme` 中现有组件与令牌。
- 数据库结构变化需要迁移和迁移测试。
- 新依赖应说明用途、许可和维护情况。
- 对用户可见的行为变化补充测试或说明合适的验证方式。

## Pull Request

1. 从 `main` 创建分支，每个 PR 聚焦一项可审阅的改动。
2. 填写 PR 模板，说明动机、实现范围、测试结果和已知限制。
3. 界面变化附手机尺寸截图，平台行为变化写明测试设备和系统版本。
4. 自动检查全部通过后，等待维护者审阅和合并。不要直接向 `main` 推送。
5. 修复审阅意见后，在 PR 中说明对应变化。

不要在 Issue、PR 或日志中公开访问令牌、NAS 地址与凭据、签名文件或私人音频。