<div align="center">

<img src="docs/assets/banner.svg" alt="耳畔 EarHaven" width="100%">

### 为自己的 ASMR 音频而做的播放器

本地优先 · 私人资料库 · 睡前播放

[项目状态](#项目状态) · [功能规划](docs/work-tasks/MASTER-TASKLIST.md) · [开发指南](docs/DEVELOPMENT.md) · [参与贡献](CONTRIBUTING.md) · [安全问题](SECURITY.md)

[![CI](https://github.com/wenqa1/earhaven/actions/workflows/ci.yml/badge.svg)](https://github.com/wenqa1/earhaven/actions/workflows/ci.yml)
[![Flutter](https://img.shields.io/badge/Flutter-3.50.1-02569B?logo=flutter)](https://flutter.dev)
[![License](https://img.shields.io/github/license/wenqa1/earhaven)](LICENSE)

</div>

---

**耳畔（EarHaven）** 是一款面向个人音频收藏的 ASMR 播放器，目标是把手机文件和自有 NAS 中的音频整理成易浏览的私人资料库，并提供适合睡前使用的播放体验。

项目正从原型阶段开始重建。当前仓库提供 Flutter 应用骨架、首页与设置交互原型，以及开发任务和架构文档。后台播放、完整资料库、NAS 播放和应用内视频转换仍在开发规划中，尚未构成可供日常使用的完整版本。

## 项目状态

- 当前阶段：T0 工程基线与单一 Flutter 工程入口
- 目标平台：Android 手机和平板优先
- 主要方向：个人文件导入、博主与系列整理、队列与睡眠定时、视频转音频与选帧封面、自有 NAS 来源
- 当前交付：开发原型，不是正式版

仓库不提供在线曲库或音频内容。界面参考用户选定的设计方向，并从 Apple Music、Spotify 等产品吸收通用交互经验，形成耳畔自己的信息架构和视觉表达。

## 设计预览

<p align="center">
  <img src="docs/assets/preview.svg" alt="耳畔首页布局原型预览" width="100%">
</p>

预览展示的是交互原型，用来讨论首页的信息层次和视觉方向。它不代表后台播放、媒体导入或 NAS 能力已经实现。

## 规划中的能力

| 模块 | 目标 |
|---|---|
| 私人资料库 | 导入本地音频，按博主、系列和标签组织，支持搜索、筛选与收藏 |
| 睡前播放 | 后台与锁屏控制、播放队列、断点续播、睡眠定时和渐弱暂停 |
| 视频导入 | 提取或转换音轨，自动生成候选封面，并允许从视频画面选帧 |
| 自有 NAS | 优先验证飞牛 WebDAV，再按真实需求扩展其他文件协议 |
| 适配体验 | 手机单手操作、平板宽屏布局、无障碍和稳定的空态/错误态 |

具体功能状态、依赖和验收条件维护在[总任务清单](docs/work-tasks/MASTER-TASKLIST.md)。

## 开发

从仓库根目录运行以下命令。Flutter SDK、Android SDK、JDK、依赖缓存和构建产物通过本地 `.local/` 配置放在工作区内。

```powershell
# Windows 维护环境已配置时先加载 .local/env.ps1
flutter pub get
flutter analyze
flutter test
```

详细环境说明、命令、目录结构和排错方法见[开发指南](docs/DEVELOPMENT.md)。新贡献请先阅读[贡献指南](CONTRIBUTING.md)。

## Pull Request 流程

所有代码改动通过 Pull Request 进入 `main`。PR 自动运行格式检查、静态分析、测试、Android 构建和凭据扫描。检查通过后，由维护者审阅并决定是否合并。仓库规则要求 PR 与这些检查作为合并前置条件，具体配置见[PR 检查与合并规则](docs/github-pr-policy.md)。

## 文档

- [完整开发任务与上线验收](docs/work-tasks/README.md)
- [架构与重建方案](docs/rebuild-plan.md)
- [开发环境与常用命令](docs/DEVELOPMENT.md)
- [飞牛 NAS 连接规划](docs/fnos-connection-guide.md)
- [Issue 与 PR 参与方式](CONTRIBUTING.md)

## 隐私与安全

不要提交 `.env`、访问令牌、NAS 凭据、签名材料、本机路径配置、个人音频或视频。项目提供忽略规则和 PR 凭据扫描，但它们不能替代检查历史提交。若凭据曾进入 Git 历史，应立即在对应服务中撤销或轮换，再处理历史清理。

发现安全问题请按[安全政策](SECURITY.md)私下联系维护者，不要在公开 Issue 中粘贴真实凭据或私人媒体。

## 许可

本项目按 [LICENSE](LICENSE) 中的许可条款分发。第三方依赖遵循各自许可证。
