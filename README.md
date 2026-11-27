# 耳畔 Earhaven

> 一个只播你自己文件的 ASMR 播放器。按博主和标签整理几千条内容，连家里的 NAS，息屏整夜播放，定时渐弱关闭。

[![Flutter](https://img.shields.io/badge/Flutter-3.50.1-02569B?logo=flutter)](https://flutter.dev)
[![Platform](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android)](https://www.android.com)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![Status](https://img.shields.io/badge/status-M0%20skeleton-yellow)](docs/final-plan-v2.md)
[![CI](https://github.com/wenqa1/earhaven/actions/workflows/ci.yml/badge.svg)](https://github.com/wenqa1/earhaven/actions/workflows/ci.yml)

---

## 它是什么

耳畔是一个**本地优先**的 ASMR 播放器：

- 音频来自你自己的手机，或家里的 NAS（飞牛 / WebDAV / SMB / SFTP / FTP）。
- 目录按 `博主 / 系列 / 音频` 组织，App 自动把第一层文件夹识别成博主。
- 每条音频可以打标签（`#舔耳`、`#触发音`、`#雨声`），支持批量打、按标签筛。
- 视频可以一键转成音频，并自动抽帧做封面。
- 睡前一键定时，到点渐弱再停，不吓醒你。

**不接入任何在线曲库，不做社交，不上传你的任何数据。**

## 现在能做什么

项目处于 **M0 工程骨架**，已经可以安装运行：

| 能力 | 状态 |
|---|---|
| 三 Tab 外壳、常驻迷你播放条、全屏播放页 | 已完成（界面占位） |
| 三套首页布局（列表 / 沉浸 / 卡片），设置内切换并持久化 | 已完成 |
| 视觉气质与深浅色主题开关 | 已完成 |
| 五个平台抽象（元数据 / 转码 / 本地文件 / 后台任务 / 能力） | 已完成 |
| 类型化错误、博主名归一化、开源许可页 | 已完成 |
| 静态分析零告警、11 个测试、release APK | 已完成 |
| 息屏播放、定时关闭、断点续播 | M1 |
| 媒体库、博主识别、标签 | M2 |
| 视频转音频 | M3 |
| 飞牛 WebDAV 与其它协议 | M4 |
| 平板双栏、播放页皮肤、iOS | M5 / M6 |

## 设计取向

三个参考，各取一部分：

| 来源 | 借什么 |
|---|---|
| 网易云音乐 | 信息骨架：3 Tab、迷你条、全屏播放页、队列 / 定时 / 倍速、播客式系列 |
| [Wenku8_Flutter](https://github.com/mikufoxxx/Wenku8_Flutter) | 质感：自定义调色板、多字体、玻璃浮层、克制的触感与转场 |
| [Folia](https://github.com/chthollyphile/folia-major) | 沉浸：全屏播放页与多套皮肤（只借思路，不复制代码，AGPL） |

三套首页布局共用同一份数据与同一批组件，只改变“先看到什么”，不是三份代码。

## 快速开始

```bash
# 1. 准备环境（Flutter 3.50.1 / Android SDK 36 / JDK 21）
flutter pub get
flutter doctor

# 2. 跑到手机
dart run tool/dev.dart run

# 3. 没有手机时，用 Chrome 看界面
dart run tool/dev.dart preview

# 4. 提交前检查
dart run tool/dev.dart check

# 5. 打包
dart run tool/dev.dart build --split
```

更多命令见 [开发指南](docs/DEVELOPMENT.md)。

## 项目结构

```
lib/
  app/          启动、路由、主题、Shell
  core/         错误、平台抽象、工具
  design/       设计令牌与通用组件
  features/     home / library / player / settings / sources
  data/         预留：数据库与仓储实现
docs/           方案、飞牛指南、ADR、开发指南
tool/dev.dart   开发者命令行
```

规则只有一条最重要：**功能之间只通过 domain 接口说话，页面不直接连数据库或 NAS。**
完整约定见 [ADR 0001](docs/adr/0001-single-package-feature-first.md)。

## 文档

- [最终方案 v2.1](docs/final-plan-v2.md) — 功能、UI、架构、里程碑
- [开发指南](docs/DEVELOPMENT.md) — 环境、命令、目录、常见任务
- [飞牛 NAS 连接指南](docs/fnos-connection-guide.md) — 三步接通，含排错表
- [UI 与架构方案对比](docs/ui-and-architecture-options.md) — 选型过程
- [iOS 适配与开源说明](docs/ios-and-opensource.md) — 平台差异、许可证、上架门槛

## 路线图

- **M1** 播放内核：息屏 / 后台、通知与锁屏、定时渐弱、断点续播、队列
- **M2** 媒体库：扫描、博主识别、标签、搜索
- **M3** 视频转音频：快速通道 + 抽帧封面 + 任务队列
- **M4** 协议：飞牛 WebDAV → SMB → SFTP → FTP，流代理与缓存
- **M5** 打磨：三套布局补齐、平板双栏、播放页皮肤、签名包
- **M6** iOS：后台音频、Now Playing、文件导入

## 参与

欢迎 Issue 与 PR。提交前请跑 `dart run tool/dev.dart check`。
先读 [CONTRIBUTING.md](CONTRIBUTING.md) 与 [开发指南](docs/DEVELOPMENT.md)。

## 不做什么

- 不接入网易云 / QQ 音乐 / 任何在线曲库
- 不提供内容源、不爬取、不分发版权音频
- 不做社交、评论、会员
- 不收集你的收听数据

## 许可证

[Apache-2.0](LICENSE)。第三方组件许可见应用内「设置 → 关于 → 开源许可」。
