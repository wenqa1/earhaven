# 夜语 NightWhisper · 最终方案 v2.1（定稿）

> 唯一方案，以本文为准。v2.0 与 v1.0 为过程稿。
> 平台：Android 手机 / 平板（首发，侧载 APK）→ iOS（IPA 自签 / 后续可上架）
> 跨平台与开源：[iOS 适配与开源说明](ios-and-opensource.md)（5 个平台抽象 + 许可证建议）
> 技术栈：Flutter 3.50.1 / Dart 3.14.0

---

## 0. 一句话

一个**只播你自己文件**的 ASMR 播放器：按博主和标签整理几千条内容，连家里的飞牛 NAS，息屏整夜播放，定时渐弱关闭，视频一键转成音频并自动配封面。逻辑像网易云，质感像文库，播放页像 Folia。

---

## 1. 边界（先把误会说清）

| 会做的 | 不会做的 |
|---|---|
| 参考网易云的**功能清单与信息布局**（队列、定时、倍速、继续收听、播客式系列） | 不登录网易云、不调接口、不导入歌单、不下载内容 |
| 参考文库的**视觉质感**（自定义调色板、多字体、玻璃、触感） | 不复制它的书卷排版 |
| 参考 Folia 的**沉浸播放页与皮肤机制** | 不复制代码（AGPL），不做歌词引擎 |

所有音频只来自本机或你自己的 NAS。不做社交、评论、在线曲库、会员。

---

## 2. 内容组织：博主 → 系列 → 音频 + 标签（核心）

你的习惯是 `asmr/博主名/作品/音频`，App 就按这个习惯长，不强迫你改目录。

### 2.1 自动识别层级

| 目录层级 | App 里的身份 | 例子 |
|---|---|---|
| 源根目录 | 媒体源 | 飞牛 `asmr` |
| 第一层文件夹 | **博主（Creator）** | `Yuki ASMR` |
| 第二层文件夹 | **系列（Series）** | `雨夜耳语 Vol.3` |
| 音频文件 | **单条（Track）** | `01 舔耳.mp3` |

规则与例外：

- 根目录直接放的散文件 → 归入「散装音频」，可手动指派博主。
- 博主名自动归一化（去首尾空格、全角转半角、忽略大小写），避免 `Yuki` 和 `yuki ` 变成两个人。
- 同一个人多个马甲/拼写 → 博主页「合并到…」，音频跟着走，标签不丢。
- 博主头像优先级：文件夹里的 `cover.jpg` → 最新一条的封面 → 名字首字生成的色块。
- 博主页显示：作品数、总时长、最近更新、Top 标签、播放全部 / 随机播放。

### 2.2 标签系统

**预设标签**（可改名、可改色）：`#舔耳` `#触发音` `#耳语` `#雨声` `#白噪音` `#角色扮演` `#心跳` `#咀嚼` `#敲击` `#助眠`

**自由标签**：输入即创建，自动去重、去首尾空格、统一全半角。

**三个打标签入口**（都要顺手）：

1. 资料库长按多选 → 底部「打标签」→ 批量加/减。
2. 播放页标签区点「+」→ 当场打。
3. 博主页选中整个系列 → 一次给几十条打同一批标签。

**筛选**：

- 资料库顶部标签栏，多选筛选。
- 默认「任一命中」（宽），可切「同时满足」（窄）。
- 博主页内也能按标签过滤，比如只看这个博主的 `#触发音`。

**管理**：标签页可重命名、合并、删除、看使用次数；删除标签不删音频。

**智能场景**（P1）：标签组合存成场景，比如「雨夜 = #雨声 + #耳语」，首页一键开播。

**自动打标**（P1）：文件名或文件夹名命中关键词就自动加标签，规则可编辑（含「舔耳」→ `#舔耳`）。几千条内容第一次导入时，这一步能省掉大量手工。

### 2.3 数据模型

```dart
class Creators extends Table {
  TextColumn get id => text()();
  TextColumn get sourceId => text().references(Sources, #id)();
  TextColumn get name => text()();
  TextColumn get normalizedName => text()();   // 归一化后用于去重/合并
  TextColumn get coverId => text().nullable()();
  TextColumn get note => text().withDefault(const Constant(''))();
  DateTimeColumn get createdAt => dateTime()();
}

class Tags extends Table {
  TextColumn get id => text()();
  TextColumn get name => text()();
  TextColumn get normalizedName => text()();
  IntColumn  get color => integer().withDefault(const Constant(0xFF8E86F0))();
  BoolColumn get isPreset => boolean().withDefault(const Constant(false))();
  IntColumn  get usageCount => integer().withDefault(const Constant(0))();
}

class MediaTags extends Table {
  TextColumn get mediaId => text().references(MediaItems, #id)();
  TextColumn get tagId => text().references(Tags, #id)();
  DateTimeColumn get createdAt => dateTime()();
  @override
  Set<Column> get primaryKey => {mediaId, tagId};
}
```

`MediaItems` 增加：`creatorId`、`seriesName`、`trackNo`。
索引：`UNIQUE(sourceId, normalizedName)`、`(creatorId, seriesName)`、`media_tags(tagId)`、`media_tags(mediaId)`。
搜索：SQLite **FTS5** 虚表覆盖 标题 / 博主 / 系列 / 标签，几千条也是毫秒级。

### 2.4 为什么先做这个

几千条内容，没有博主和标签，你只能一层层翻文件夹；有了这两层，"昨晚那个舔耳"两次点击就能找到。这比多一套皮肤重要得多。

---

## 3. 功能定版

### P0 · 第一版 APK

- 本地导入 + 飞牛 NAS（WebDAV）
- **博主自动识别 + 博主页**；标签：打、批量打、筛选
- 息屏/后台播放；通知栏、锁屏、蓝牙按键
- 定时关闭（倒计时 / 播完当前 + 渐弱）
- 播完暂停（可切停止 / 下一条 / 单曲循环）
- 断点续播、队列、顺序 / 单曲 / 随机、0.5–2.0 变速、±15/30 秒
- 封面解析链 + 自定义封面
- 视频转音频（快速通道 + 抽帧封面）
- 收藏、最近播放、搜索（标题/博主/标签）
- 首页布局开关（列表流默认；沉浸流、卡片流先留框架）

### P1 · 首个正式版

- **三套首页布局全部可用**（设置里切换，见第 4 节）
- 博主合并、标签管理、智能场景、自动打标
- SMB / SFTP / FTP、Navidrome（Subsonic）
- 边下边播 + 缓存上限、离线下载
- 播放页皮肤（雨幕 / 极简 → 烛光 / 黑胶 / 声波）
- 睡眠统计、书签 / AB 循环
- 平板双栏、横屏、批量转换

### P2

桌面小组件、快捷磁贴、Android Auto、DLNA、多轨混音、听歌报告。

---

## 4. UI 定版

### 4.1 骨架（固定）

```
底部 3 Tab：首页 · 资料库 · 设置
      ↑ 常驻迷你条（封面 + 标题 + 进度环 + 播放键）
      ↑ 点击/上滑 → 全屏播放页
全屏播放页：黑胶/封面 → 标题 + 博主 → 标签行 → 进度 → 主控制 → 定时/倍速/收藏/队列/更多
      ↑ 左右滑切歌；上滑展开信息页；下滑收起
```

资料库顶部用分段控件切四个视角：**博主 / 文件夹 / 标签 / 播放列表**，默认「博主」。

### 4.2 三套首页都做，设置里切换

设置 → 外观 → 首页布局：`列表流`（默认）/ `沉浸流` / `卡片流`。

| 布局 | 首页长什么样 |
|---|---|
| 列表流 | 顶部继续收听卡 + 最近列表 + 博主入口，找东西最快 |
| 沉浸流 | 一张大封面占上半屏，下面三行横滑（最近 / 收藏 / 专题） |
| 卡片流 | 专题大卡 + 博主卡片墙 + 合集横滑，适合周末逛 |

**实现纪律（避免变成三份代码）**：

- 三个布局共用 `HomeViewData`（一份数据、一个控制器），布局只决定"摆什么、摆哪、密度"。
- 所有卡片、行、标签条都是同一批组件，布局层不许自己写新的卡片。
- 布局层不许直接访问数据库或协议，只能拿只读快照。
- 每套布局 × 3 个宽度（手机 / 小平板 / 大平板）做 golden 测试，改组件时一眼看出有没有压坏。
- 开发顺序：列表流（M2）→ 沉浸流（M5 前）→ 卡片流（M5 前），开关从 M2 就存在，后两套补齐即可。

### 4.3 气质与皮肤（与布局正交）

- 气质：`文库`（默认，低饱和留白）/ `云村`（高密度）/ `夜航`（全动效），只换 tokens。
- 播放页皮肤：雨幕 / 烛光 / 黑胶 / 声波 / 极简；首版雨幕 + 极简。
- 皮肤只读播放快照，不许碰播放逻辑。

### 4.4 设计令牌

| 项 | 值 |
|---|---|
| 背景 / 表面 / 浮起 | `#0A0C10` / `#12161D` / `#1A2029` |
| 文本 主/次/弱 | `#F2F5F9` / `#9AA4B2` / `#6B7686` |
| 品牌 / 强调 | `#8E86F0` / `#E8C39E` |
| 标签色 | 预设 10 色，低饱和，深色底上对比度 ≥ 4.5:1 |
| 圆角 | 8 / 14 / 22 / 32 |
| 动效 | 120ms 状态 · 220ms 页面 · 320ms 封面 |

### 4.5 平板

`<600dp` 单栏；`600–839dp` 侧栏；`≥840dp` 双栏（左博主/列表，右播放或详情）。博主卡片在平板上 3–4 列。

---

## 5. 架构定版（单包 feature-first + 三层）

```
lib/
  app/          启动、路由、主题、依赖注入
  core/         错误、日志、权限、平台通道、工具、拼音/归一化
  design/       令牌 + 通用组件 + 皮肤
  features/
    player/       domain / data / presentation
    library/      domain/{media_item,creator,tag,series}.dart
                  data/{scanner,creator_resolver,tag_repo,fts}.dart
                  presentation/{home_layouts,creator_page,tag_page,library}
    sources/      domain/media_source_adapter.dart
                  data/adapters/{local,webdav,smb,ftp,sftp,subsonic}_adapter.dart
                  data/stream_proxy.dart
    converter/    快速通道 + ffmpeg 兜底 + 任务队列
    theme/        skin.dart + skins/{rain,candle,vinyl,wave,minimal}
    settings/
    statistics/
  data/          drift 表、迁移、仓储实现
```

### 六条铁律

1. 功能之间只准通过 `domain` 接口说话，禁止互相 import `presentation`。
2. `domain` 不依赖 Flutter，保证能单测、能抽包。
3. 数据库、网络、协议只出现在 `data/`，页面永远不直接连 NAS。
4. 播放器只有一个真相源（AudioHandler），页面不许自己算下一首。
5. 颜色字号只在 `tokens.dart` 定义；布局只摆插槽，不新造组件。
6. 数据库改动必须带迁移和迁移测试；皮肤与布局都不许碰播放逻辑。

### 关键链路

```
UI → Riverpod 控制器 → AudioHandler → just_audio → 本地文件 / 127.0.0.1 流代理 → NAS
                                     ├ 定时器（渐弱 → 暂停 → 停服务）
                                     └ 媒体会话（通知/锁屏/蓝牙）
```

- 所有远程源经 `StreamProxy` 暴露成 `http://127.0.0.1:port/s/{token}`，统一鉴权、Range、4MB 预读、512MB 缓存。
- 视频转音频：`MediaExtractor + MediaMuxer` 无损提取（10 分钟约 1–3 秒），不兼容才用 ffmpeg。
- 扫描在 isolate 内，先建博主与文件索引，元数据和封面进后台队列，逐步补齐。

---

## 6. 技术栈（已核对最新版）

| 用途 | 选型 |
|---|---|
| 播放 | just_audio 0.10.6 + audio_service 0.18.19 + audio_session 0.2.4 |
| 状态 / 路由 | flutter_riverpod 3.5.0 / go_router 18.1.4 |
| 数据库 | drift 2.35.4 + sqlite3 3.9.2（FTS5、WAL、native assets） |
| 网络 | dio 5.11.1 |
| 协议 | webdav_client 1.2.2 / smb_connect 0.0.9 / dartssh2 4.2.0 / ftpconnect 3.0.0 |
| 流代理 | shelf 1.4.3 |
| 转码 | ffmpeg_kit_flutter_new_audio 3.0.0 |
| 元数据 | 原生 MediaMetadataRetriever + audio_metadata_reader 1.8.1 兜底 |
| 图片 | cached_network_image 4.0.7 + palette_generator 0.3.3+7 |
| 安全 | flutter_secure_storage 11.2.0 |

---

## 7. 飞牛连接（三步）

1. 飞牛后台 → 系统设置 → 文件共享协议 → **WebDAV** 开启；HTTP **5005** / HTTPS **5006**。
2. 「可见文件夹范围」勾选 `asmr`；用户与权限里给账号读取权限。
3. App 填 **IP + 5005 + 账号密码** → 测试 → 选 `asmr` → 扫描。

出门听：FN Connect → 勾选「允许远程访问 WebDAV」（fnOS ≥1.1.15）→ 把 `davxxx.fnos.net` 存成同一个源的第二个地址，App 自动择优。

SMB 只当备胎（组件仅支持到 SMB 2.1）。

---

## 8. 里程碑

| 阶段 | 交付 | 验收 |
|---|---|---|
| M0 | 环境 + 骨架 + 令牌 + CI | 真机跑空壳，analyze 零告警 |
| M1 | 播放内核 + 息屏 + 定时 + 断点 | 锁屏连播 30 分钟不断；定时渐弱停止 |
| M2 | 扫描 + 博主识别 + 标签 + 列表流首页 | 1 万条 < 60s；博主数正确；打标/筛标可用 |
| M3 | 视频转音频 + 任务队列 | 10 分钟 mp4 < 3s；失败可重试 |
| M4 | 飞牛 WebDAV + 代理 + 缓存 | 1GB 文件 seek < 1.5s；断网有提示 |
| M5 | 三套布局补齐 + 平板 + 皮肤 + 签名包 | 3 布局 × 3 宽度 golden 通过；冷启动 < 1.5s |

---

## 9. 我筛掉了什么

| 被筛掉 | 原因 |
|---|---|
| 接入网易云 | 版权与接口风险，你只需要它的功能结构 |
| 微信小程序 | 做不到息屏常驻、NAS 协议、本地转码 |
| Melos 多包 | 单人开发过重，方案二可原样升级 |
| NAS 上跑索引服务 | 多一个要维护的东西 |
| SMB 主通道 | 组件只到 SMB 2.1 |
| 歌词引擎 | ASMR 没歌词，改波形/章节 |
| 三套 UI 三套代码 | 维护地狱，改成"一套骨架 + 三套布局策略" |

---

## 10. 风险

1. **三套布局的维护成本** → 共用插槽组件 + 只读视图模型 + golden 测试，禁止布局层直连数据。
2. **标签膨胀**（几百个同义标签）→ 归一化、合并工具、使用次数排序、自动打标规则集中管理。
3. ffmpeg-kit 官方停更 → 锁社区分支，优先原生通道。
4. Android 14/15 前台服务收紧 + 国产 ROM 杀后台 → 严格 mediaPlayback、引导忽略电池优化、中断自愈。
5. 首次全库扫描慢 → 在家 Wi-Fi 扫、增量同步、并发限流。

---

## 11. 下一步

M0：装 Flutter 3.50.1 + Android SDK，建工程、落令牌、跑通空壳；随后 M1 给你第一个能装、能连飞牛、能锁屏播放的 APK。

你只需要：打开飞牛 WebDAV，准备一台开了 USB 调试的 Android 手机。
