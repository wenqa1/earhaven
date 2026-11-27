<div align="center">

<img src="docs/assets/banner.svg" alt="耳畔 Earhaven" width="100%">

<h3>只播你自己文件的 ASMR 播放器</h3>

<p>
  <a href="#快速下载">下载</a> ·
  <a href="docs/final-plan-v2.md">方案</a> ·
  <a href="docs/DEVELOPMENT.md">开发</a> ·
  <a href="docs/fnos-connection-guide.md">飞牛连接</a> ·
  <a href="CONTRIBUTING.md">参与</a>
</p>

<p>
  <img src="https://img.shields.io/badge/Flutter-3.50.1-02569B?logo=flutter&style=flat-square" alt="Flutter">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&style=flat-square" alt="Android">
  <img src="https://img.shields.io/github/v/release/wenqa1/earhaven?label=release&style=flat-square" alt="Release">
  <img src="https://img.shields.io/github/license/wenqa1/earhaven?style=flat-square" alt="License">
  <img src="https://img.shields.io/github/stars/wenqa1/earhaven?style=flat-square" alt="Stars">
  <img src="https://img.shields.io/badge/status-M0%20skeleton-yellow?style=flat-square" alt="Status">
  <a href="https://github.com/wenqa1/earhaven/actions/workflows/ci.yml"><img src="https://github.com/wenqa1/earhaven/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
</p>

</div>

---

**耳畔**是一个本地优先的 ASMR 播放器：音频来自你的手机或家里的 NAS，按博主和标签整理，睡前一键定时，到点渐弱再停。

它不接入任何在线曲库，不上传你的收听数据，也不提供内容源。你听到的每一条，都是你自己放在硬盘里的。

## 界面一览

<p align="center">
  <img src="docs/assets/preview.svg" alt="三套首页布局" width="100%">
</p>

三套首页共用同一份数据与同一批组件，只改变“先看到什么”。在 **设置 → 外观 → 首页布局** 里随时切换，重启后保留。

- **列表流**：顶部继续收听 + 最近列表，找东西最快，日常默认。
- **沉浸流**：一整块封面占上半屏，睡前闭眼也能按对。
- **卡片流**：专题大卡 + 博主卡片墙，周末慢慢逛。

## 为 ASMR 做的四件事

### 第一层文件夹，就是博主

你的目录大概是这样：`asmr/博主名/系列/音频`。App 不要求你改结构，直接把第一层文件夹识别成博主，第二层识别成系列。

同名不同拼写（`Yuki` / `yuki ASMR`）可以手动合并；根目录的散文件归到「散装音频」，再指派给某个博主。

### 每条音频，都能打上标签

预设 `#舔耳`、`#触发音`、`#耳语`、`#雨声`、`#白噪音` 等十个常用标签，也能随手新建。

三个入口：资料库长按多选批量打、播放页当场打、博主页给整个系列一次打完。筛选默认「任一命中」，也可以切成「同时满足」。标签组合还能存成场景，比如「雨夜 = #雨声 + #耳语」。

### 定时关闭，先渐弱再停

倒计时 15 / 30 / 45 / 60 / 90 分钟，或「播完当前这一条」。

到点不是硬切，而是先淡出 10 秒再暂停，避免在半梦半醒时被突然的安静吓到。定时状态会持久化，杀掉界面也照样生效。

### 视频，一键变成音频

选中视频后自动探测音轨：编码兼容时直接无损提取（10 分钟视频约 1–3 秒），不兼容才转码。

封面自动抽三帧候选，也可以随时换成相册里的图，或者从视频时间轴另选一帧。

## 核心能力

| 模块 | 能力 | 状态 |
|---|---|---|
| 播放 | 息屏 / 后台播放、通知栏与锁屏控制、蓝牙按键、音频焦点、拔耳机暂停 | M1 |
| 播放 | 定时关闭（渐弱）、播完暂停、断点续播、队列、顺序 / 单曲 / 随机、0.5–2.0 变速 | M1 |
| 整理 | 博主识别、系列分组、标签与批量打标、标签筛选、搜索、收藏、最近播放 | M2 |
| 来源 | 本地文件、飞牛 NAS、WebDAV、SMB、SFTP、FTP、Navidrome | M2 / M4 |
| 转换 | 视频转音频、自动抽帧封面、后台任务队列、压缩转码 | M3 |
| 系统 | 三套首页布局、深浅色、平板双栏、播放页皮肤、桌面小组件 | M0 / M5 |

## 现在到哪一步

项目处于 **M0 工程骨架**，已经可以安装运行：三 Tab、三套首页、设置项、5 个平台抽象都已完成，静态分析零告警、11 个测试通过、能打出 release APK。

播放内核在 M1，所以**现在还不能真正出声**——这是预期内的。

<details>
<summary>M0 具体完成了什么</summary>

- 单包 feature-first + 三层结构，`app / core / design / features`
- 设计令牌与明暗主题，颜色只来自 `tokens.dart`
- 三套首页布局 + 视觉气质 + 主题模式，全部持久化
- 五个平台抽象：元数据、视频转码、本地文件、后台任务、平台能力
- 类型化错误与用户文案映射、博主名归一化、开源许可页
- `tool/dev.dart` 开发者命令、GitHub Actions、Issue / PR 模板

</details>

## 快速下载

> [!TIP]
> 首个公开安装包随 **v0.1.0** 发布，直接到 [Releases](https://github.com/wenqa1/earhaven/releases) 下载 APK，传到手机安装即可（需允许“安装未知来源应用”）。

目前想先跑起来，可以从源码构建：

```bash
git clone https://github.com/wenqa1/earhaven.git
cd earhaven
flutter pub get
dart run tool/dev.dart build --split
```

产物在 `dist/`，按 ABI 拆分后单包约 20 MB。

## 快速开始

环境：Flutter 3.50.1 / Dart 3.14 / Android SDK 36 / JDK 21。

```bash
dart run tool/dev.dart setup     # 拉依赖 + 检查环境
dart run tool/dev.dart run       # 跑到已连接的真机
dart run tool/dev.dart preview   # 没手机时用 Chrome 看界面
dart run tool/dev.dart check     # 格式 + 分析 + 测试
dart run tool/dev.dart build     # 打 release 包到 dist/
```

完整命令与目录说明见 [开发指南](docs/DEVELOPMENT.md)。

## 架构

```
UI（Widgets）
  ↓ Riverpod 控制器
领域层（实体 / 接口 / 用例）  ← 不依赖 Flutter
  ↓
数据层（drift / 协议适配器 / 平台通道）
  ↓
本地文件 · 飞牛 WebDAV · SMB · SFTP · FTP
```

- 按功能分包，功能之间只通过 `domain` 接口说话。
- 协议差异收敛在 `MediaSourceAdapter`，加一个协议只是加一个文件。
- 播放器只有一个真相源（M1 接入的 `AudioHandler`），页面不许自己算下一首。
- 五个平台抽象从第一天就留好，iOS 适配只补实现。

细节见 [ADR 0001](docs/adr/0001-single-package-feature-first.md) 与 [ADR 0002](docs/adr/0002-platform-abstractions.md)。

## 文档

| 文档 | 内容 |
|---|---|
| [最终方案 v2.1](docs/final-plan-v2.md) | 功能范围、UI、架构、数据模型、里程碑 |
| [开发指南](docs/DEVELOPMENT.md) | 环境、命令、目录地图、常见任务、发布流程 |
| [飞牛 NAS 连接指南](docs/fnos-connection-guide.md) | 三步接通，含一张排错表 |
| [UI 与架构方案对比](docs/ui-and-architecture-options.md) | 三套 UI / 三套架构的取舍过程 |
| [iOS 适配与开源说明](docs/ios-and-opensource.md) | 平台差异、上架门槛、许可证 |
| [文档索引](docs/README.md) | 按角色推荐阅读顺序 |

## 路线图

| 阶段 | 内容 |
|---|---|
| M0 | 工程骨架、设计令牌、三套布局、平台抽象（已完成） |
| M1 | 播放内核：息屏后台、通知与锁屏、定时渐弱、断点续播、队列 |
| M2 | 媒体库：扫描、博主识别、标签、搜索、封面 |
| M3 | 视频转音频：快速通道、抽帧封面、任务队列 |
| M4 | 协议：飞牛 WebDAV → SMB → SFTP → FTP，流代理与缓存 |
| M5 | 打磨：三套布局补齐、平板双栏、播放页皮肤、签名包 |
| M6 | iOS：后台音频、Now Playing、文件导入 |

## 参与

欢迎 Issue 与 PR。提交前请跑：

```bash
dart run tool/dev.dart check
```

先读 [CONTRIBUTING.md](CONTRIBUTING.md)。仓库不接受以下内容：

- 在线曲库接入、版权内容、破解 DRM
- 社交、评论、会员体系
- 签名文件、NAS 地址、账号密码、个人音频

## 致谢

- [Wenku8_Flutter](https://github.com/mikufoxxx/Wenku8_Flutter)：质感参考——自定义调色板、多字体、玻璃浮层、克制的触感与转场。
- [Folia](https://github.com/chthollyphile/folia-major)：沉浸播放页与多套皮肤的**产品思路**（AGPL，未复制任何代码）。
- 网易云音乐：信息骨架参考（3 Tab、迷你条、全屏播放页、队列 / 定时 / 倍速），仅借鉴功能与布局，不接入其服务。
- [Flutter](https://flutter.dev) / [Riverpod](https://riverpod.dev) / [go_router](https://pub.dev/packages/go_router)：让一个人也能把客户端写完整。

## 法律与免责声明

本项目不提供、不托管、不分发任何音频内容，也不包含任何在线音乐平台的接口或破解手段。所有内容由使用者自行提供，使用时请确保拥有相应版权或授权。

本项目与网易云音乐、飞牛 fnOS 等公司无关联。

## 许可证

[Apache-2.0](LICENSE)。第三方组件许可见应用内「设置 → 关于 → 开源许可」。
