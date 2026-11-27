# 夜语 NightWhisper — ASMR 移动播放器 产品与技术方案 v1.0

> **本文为过程稿，最终方案以 [final-plan-v2.md](final-plan-v2.md) 为准（已含博主分类与标签系统）。**

> 平台：Android 手机 / 平板（首发）→ iOS（IPA 自签）
> 技术栈：Flutter 3.50.1 · Dart 3.14.0 · Material 3
> 参考项目：mikufoxxx/Wenku8_Flutter（同期同栈，采用 audio_service + just_audio，自定义调色板 / 多字体 / 玻璃质感 / 触感反馈）；chthollyphile/folia-major（产品结构参考：沉浸播放页 + 多套皮肤 + 多源适配器，TypeScript 实现，仅借思路不借代码）
> 文档状态：待确认，确认后进入 M0
>
> 配套文档：[飞牛 NAS 连接指南](fnos-connection-guide.md) · [UI 与架构方案对比](ui-and-architecture-options.md)

---

## 0. 结论摘要

| 维度 | 决策 |
|---|---|
| 客户端形态 | Flutter 原生 App（非小程序、非 H5） |
| 播放内核 | just_audio 0.10.6 + audio_service 0.18.19 + audio_session 0.2.4 |
| 后台/息屏 | Android 前台服务 `mediaPlayback` + 媒体会话；iOS 预留 `UIBackgroundModes: audio` |
| 状态管理 | flutter_riverpod 3.5.0（Notifier / AsyncNotifier） |
| 路由 | go_router 18.1.4（ShellRoute + 全屏播放页） |
| 本地库 | drift 2.35.4 + sqlite3 3.9.2（native assets，WAL） |
| 视频转音频 | 原生 MediaExtractor/MediaMuxer 快速通道（不重编码）+ ffmpeg_kit_flutter_new_audio 兜底 |
| 协议接入 | WebDAV / SMB / FTP(S) / SFTP，统一由「本地 HTTP 流代理」暴露为 `http://127.0.0.1` 供播放器消费 |
| 密钥存储 | flutter_secure_storage 11.2.0（Android Keystore） |
| 首发分发 | 侧载 APK（自签名 Keystore），保留 SAF 与全盘扫描两种模式 |
| 代码组织 | 按功能分包 + 三层（presentation / domain / data），端口-适配器隔离协议 |
| 设计语言 | 深色优先、封面驱动取色、大圆角、低饱和、弱动效，手机 3 Tab + 平板双栏 |

---

## 1. 需求解读与边界

### 1.1 明确需求

1. **息屏播放**：锁屏、切后台、长时间（整夜）播放不中断，通知栏/锁屏可控制。
2. **定时关闭**：倒计时结束自动停止，最好带渐弱；支持"播完当前再停"。
3. **看完暂停**：单条内容播放结束后停在结尾暂停，不自动连播（可配置）。
4. **视频转音频**：选择视频后自动提取音轨、生成音频条目，并自动抓取封面。
5. **封面可自定义**：自动封面（内嵌图 / 同目录图 / 视频抽帧）+ 手动换图（相册 / 视频帧 / 裁剪）。
6. **多协议媒体源**：WebDAV、FTP/FTPS、SFTP、飞牛 OS（fnOS）等 NAS 接入。
7. **UI 参考 Wenku8_Flutter**：精致、克制、有质感的 Material 3 自定义风格，而非默认组件堆砌。
8. **综合市面播放器能力**：变速、快进快退、队列、循环/随机、收藏、历史、搜索、播放列表、断点续播、音效、统计等。

### 1.2 关键假设（需你确认，见第 10 节）

- "看完暂停" = 当前音频/视频播放完毕后**暂停并停在结尾**，不自动播下一条；同时提供"停止并回到开头 / 自动下一条 / 单曲循环"三档可选。
- 飞牛 OS 没有对第三方开放的媒体 API，按 **SMB 或 WebDAV** 接入，做一个"飞牛 OS 预设向导"（自动探测 445 / 5005 / 5006 端口，一键生成源）。
- 内容全部来自用户本地或自有 NAS，应用不内置任何内容源、不做爬虫、不做在线曲库。
- 首发为侧载 APK，可使用 `MANAGE_EXTERNAL_STORAGE` 做全盘扫描；后续如上架商店再降级为纯 SAF。

### 1.3 非目标（本期不做）

- 在线音乐平台接入、歌词库、云账号体系、社交。
- 多轨实时混音 / 双耳节拍合成（列入 P2）。
- DLNA 投屏、Android Auto、CarPlay（列入 P2，架构预留）。
- iOS 实机交付（本期只做"零 Android 专属耦合"的预留）。

### 1.4 为什么不用微信小程序

小程序无法做到：常驻前台服务与息屏连续播放、任意本地目录/协议（SFTP/SMB）访问、本地 ffmpeg 转码、后台长任务。且目标是 Android 平板 + 后续 iOS IPA，必须走原生壳。因此本方案采用 Flutter，不使用小程序能力。

---

## 2. 功能规划（综合市面播放器）

优先级：P0 = MVP 必须；P1 = 首个正式版；P2 = 后续迭代。

### 2.1 播放内核

| 能力 | 优先级 | 说明 |
|---|---|---|
| 后台/息屏播放 | P0 | 前台服务 + 媒体会话，整夜不掉线 |
| 通知栏 / 锁屏 / 蓝牙耳机按键 | P0 | 封面、标题、进度、上一首/下一首/暂停 |
| 音频焦点与打断 | P0 | 来电/其他 App 播放时暂停或 duck，结束后恢复 |
| 耳机拔出暂停 | P0 | `becomingNoisy` 监听 |
| 定时关闭 | P0 | 见 4.2 |
| 断点续播 | P0 | 单条 + 队列双层记忆，冷启动恢复 |
| 进度拖动 / ±15s / ±30s | P0 | 可配置步长 |
| 队列与播放模式 | P0 | 顺序 / 列表循环 / 单曲 / 随机（含"随机后不重复"） |
| 变速播放 | P0 | 0.5×–2.0×，保持音调 |
| 播放完成行为 | P0 | 暂停 / 停止 / 下一条 / 循环 |
| 淡入淡出 | P1 | 播放开始/暂停/切歌/定时结束 |
| 跳过静音、无缝衔接 | P1 | just_audio 原生能力 |
| 音量增强 / 均衡器 | P2 | Android LoudnessEnhancer / Equalizer |
| 睡眠统计 | P1 | 入睡时间、有效播放时长、定时是否生效 |

### 2.2 媒体库

| 能力 | 优先级 | 说明 |
|---|---|---|
| 本地目录扫描 | P0 | 增量索引，音频 + 视频，支持 mp3/m4a/aac/flac/wav/ogg/opus + mp4/mkv/mov/webm |
| 元数据解析 | P0 | 标题/作者/专辑/时长/码率/采样率，原生 MediaMetadataRetriever |
| 封面体系 | P0 | 见 4.5 |
| 收藏 / 最近播放 / 历史 | P0 | 首页"继续收听"入口 |
| 搜索 / 排序 / 筛选 | P0 | 标题、作者、文件夹、来源；按时间/名称/时长/播放次数 |
| 文件夹树浏览 | P1 | 保留 NAS 目录直觉 |
| 播放列表 | P1 | 手动 + 智能（按标签/来源/时长） |
| 标签与批量操作 | P1 | 耳语 / 雨声 / 角色扮演 / 白噪音… |
| 桌面小组件、快捷磁贴 | P2 | Android AppWidget + TileService |
| M3U/PLS 导入导出 | P2 | 迁移友好 |

### 2.3 视频转音频

| 能力 | 优先级 | 说明 |
|---|---|---|
| 单文件转换 | P0 | 快速通道无损提取，见 4.4 |
| 自动封面 | P0 | 抽帧 3 张候选，默认取 50% 处 |
| 后台任务队列 | P0 | 进度通知、失败重试 3 次、可取消 |
| 批量文件夹导入 | P1 | 递归扫描 + 队列 |
| 压缩转码 | P1 | 64/96/128 kbps AAC/Opus，省空间 |
| 转换后可删原视频 | P1 | 二次确认，默认保留 |

### 2.4 协议与远程

| 能力 | 优先级 | 说明 |
|---|---|---|
| 本地存储 | P0 | SAF 目录授权 + 全盘模式 |
| WebDAV | P0 | 首选远程协议，原生 Range |
| SMB | P0 | 飞牛 OS / Windows 共享（SMB2/2.1） |
| SFTP | P0 | dartssh2，支持密钥与密码 |
| FTP / FTPS | P1 | 老 NAS 兼容 |
| Navidrome / Subsonic | P1 | 若在飞牛上用 Docker 跑 Navidrome / 音流，可直连曲库、封面、播放列表 |
| 飞牛 OS 预设 | P0 | 一键探测 + 引导开启 WebDAV |
| 远程库索引 | P0 | 首次全量、后续按 mtime/size 增量 |
| 边下边播 + 缓存 | P0 | 4MB 预读、512MB LRU 可调 |
| 下载任务/离线 | P1 | 断点续传、批量 |
| 多源聚合搜索 | P2 | 跨源同名去重 |

### 2.5 系统与体验

深色/浅色/跟随系统、封面动态取色、平板双栏、横屏沉浸、动态字号、TalkBack、触感反馈、崩溃日志导出、数据备份/恢复（设置 + 播放列表 + 进度）。

---

## 3. 总体架构

### 3.1 分层

```
┌ 表现层 (features/*/presentation)  Widget / Page / Controller
├ 领域层 (features/*/domain)        Entity / UseCase / Port(抽象接口)
├ 数据层 (features/*/data)          RepositoryImpl / DAO / Adapter / Scanner
└ 平台层 (core/platform)            MethodChannel / 前台服务 / 权限 / 代理
```

约束：
- Controller 只依赖 UseCase/Port，不直接碰 Dio、dartssh2、drift。
- 领域层不 import Flutter（除 foundation 的不可变注解）。
- 协议差异全部收敛在 `MediaSourceAdapter` 实现里，上层只见统一的 `MediaEntry` / `StreamHandle`。

### 3.2 目录结构

```
lib/
  main.dart
  app/
    bootstrap.dart            # 启动、日志、错误上报、依赖预热
    router.dart               # go_router：ShellRoute + /player 全屏
    theme/
      tokens.dart             # 颜色/字号/间距/圆角/动效常量
      theme_builder.dart      # 由封面 seed 生成 ColorScheme
    di/providers.dart
  core/
    errors/app_exception.dart # 类型化错误 + 用户文案映射
    logging/logger.dart
    platform/
      media_probe.dart        # MethodChannel: 元数据/内嵌封面
      audio_extractor.dart    # MethodChannel: MediaExtractor+Muxer
      video_frame.dart        # MethodChannel: 抽帧
      storage_permission.dart
    utils/                    # 路径、哈希、时长格式化、拼音首字母
  design/
    components/               # GlassCard, CoverArt, SeekBar, ChipRow, SheetScaffold
    motion/                   # 页面转场、封面 Hero、按压反馈
  features/
    player/
      domain/                 # QueueItem, PlaybackSnapshot, SleepTimer, EndBehavior
      application/            # PlayerController, QueueController, SleepTimerService
      service/audio_handler.dart
      presentation/           # now_playing_page, mini_player, queue_sheet, timer_sheet
    library/
      data/                   # drift dao, local_scanner, metadata_repo
      domain/                 # MediaItem, Collection, Tag
      presentation/           # home, library, folder_browser, search, detail
    sources/
      domain/media_source_adapter.dart
      data/adapters/{local,webdav,smb,ftp,sftp}_adapter.dart
      data/remote_index.dart
      data/stream_proxy.dart  # shelf 本地 HTTP 代理
      presentation/source_list, source_editor, fnos_wizard
    converter/
      domain/conversion_job.dart
      data/extract_fast.dart, extract_ffmpeg.dart, cover_extractor.dart, job_queue.dart
      presentation/converter_page.dart
    settings/
    statistics/
  data/
    db/app_database.dart      # drift tables + migrations
    db/tables.dart
    prefs/app_prefs.dart
```

### 3.3 播放引擎

**单一真相源**：`NightWhisperAudioHandler extends BaseAudioHandler` 持有 `AudioPlayer`、队列、定时器、完成策略。UI 只通过 `PlayerController` 发命令、订阅 `playbackState` / `mediaItem` 流。

```
UI (PlayerController)
   │  play / pause / seek / setQueue / setTimer
   ▼
AudioHandler ──► just_audio ──► ExoPlayer ──► 本地文件 / 127.0.0.1 代理
   │
   ├─► MediaSession（通知栏、锁屏、蓝牙、耳机按键）
   ├─► SleepTimer（进程内 Timer + 持久化 endsAt）
   └─► ProgressWriter（每 5s 或暂停时写库，节流）
```

要点：
- Handler 与 Activity 生命周期解耦；用户划掉界面，服务仍在播。
- 完成事件统一在 Handler 处理，避免 UI 不在前台时策略失效。
- 队列切换有两种模式：默认 `playlist`（走 ExoPlayer 无缝衔接）；当完成策略为"播完当前暂停"时切换为 `single-item` 步进（牺牲无缝，换取可控的"停在结尾"）。

### 3.4 协议适配与本地流代理（关键设计）

```dart
abstract interface class MediaSourceAdapter {
  SourceKind get kind;
  SourceCapabilities get capabilities;      // rangeRead / write / thumb / search
  Future<void> connect();
  Future<List<MediaEntry>> list(String path);
  Future<StreamHandle> open(String path, {int? offset});
  Future<Uint8List?> readSmall(String path); // folder.jpg / .nfo
  Future<void> dispose();
}
```

`StreamProxy`（shelf，绑定 `127.0.0.1` 随机端口）：
- 路由：`GET /s/{token}`，token = HMAC(sourceId|path|size|mtime)，防目录穿越与盗链。
- 解析 `Range: bytes=start-end`，返回 206 + `Content-Range`，64KB 分块；预读 4MB；命中磁盘 LRU 直接零拷贝。
- 统一的超时、重试、鉴权刷新（WebDAV token / SFTP 重连）都在代理内完成，播放器只认 http。

协议能力矩阵：

| 协议 | 库（版本） | 目录 | 随机读 | 上传 | 风险 |
|---|---|---|---|---|---|
| WebDAV | webdav_client 1.2.2 | PROPFIND | HTTP Range ✓ | PUT ✓ | 库久未更新，Digest/自签证书需自测 |
| SMB | smb_connect 0.0.9 | ✓ | ✓ | △ | 仅 SMB1/2/2.1，SMB3 加密共享不支持 |
| SFTP | dartssh2 4.2.0 | readdir | offset 读 ✓ | ✓ | 首次握手较慢，需连接保活 |
| FTP/FTPS | ftpconnect 3.0.0 | LIST | REST 断点 △ | ✓ | 部分服务端不支持 REST，降级整文件缓存 |

结论：**WebDAV 作为一等公民**，飞牛 OS 向导优先推荐 WebDAV，SMB 作为兼容路径。

### 3.5 数据模型（drift）

```dart
class Sources extends Table {
  TextColumn get id => text()();
  TextColumn get kind => text()();            // local / webdav / smb / ftp / sftp
  TextColumn get name => text()();
  TextColumn get endpoint => text()();
  TextColumn get username => text().nullable()();
  TextColumn get secretRef => text().nullable()(); // 指向 secure_storage key，不落明文
  TextColumn get rootPath => text().withDefault(const Constant('/'))();
  DateTimeColumn get lastSyncAt => dateTime().nullable()();
  BoolColumn get ignoreBadCert => boolean().withDefault(const Constant(false))();
}

class MediaItems extends Table {
  TextColumn get id => text()();
  TextColumn get sourceId => text().references(Sources, #id)();
  TextColumn get remotePath => text()();
  TextColumn get localPath => text().nullable()();
  TextColumn get title => text()();
  TextColumn get artist => text().withDefault(const Constant(''))();
  TextColumn get album => text().withDefault(const Constant(''))();
  IntColumn  get durationMs => integer().withDefault(const Constant(0))();
  IntColumn  get sizeBytes => integer().withDefault(const Constant(0))();
  TextColumn get mime => text().withDefault(const Constant(''))();
  TextColumn get coverId => text().nullable()();
  TextColumn get originVideoPath => text().nullable()();
  BoolColumn get isFavorite => boolean().withDefault(const Constant(false))();
  IntColumn  get playCount => integer().withDefault(const Constant(0))();
  DateTimeColumn get lastPlayedAt => dateTime().nullable()();
  DateTimeColumn get createdAt => dateTime()();
}

class PlaybackStates extends Table {         // 断点续播
  TextColumn get mediaId => text()();
  TextColumn get queueId => text().nullable()();
  IntColumn  get positionMs => integer()();
  DateTimeColumn get updatedAt => dateTime()();
}
```

索引：`UNIQUE(sourceId, remotePath)`、`(lastPlayedAt DESC)`、`(title)`、`(isFavorite)`。
其余表：`playlists` / `playlist_items` / `collections` / `tags` / `media_tags` / `conversion_jobs` / `sleep_sessions` / `scan_runs`。
迁移：drift schema version + 显式 `MigrationStrategy`，每次升级附迁移测试。

### 3.6 文件布局

```
<appSupport>/db/nightwhisper.sqlite
<appSupport>/covers/<hash>_t.webp   # 200px 列表
<appSupport>/covers/<hash>_d.webp   # 640px 播放页
<appSupport>/covers/<hash>_f.webp   # 1440px 模糊背景
<appSupport>/converted/<mediaId>.m4a
<cache>/stream/<sourceId>/<hash>.part
<cache>/frames/<hash>.jpg
```

---

## 4. 关键功能实现

### 4.1 息屏 / 后台播放

Android 清单与权限：

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/>
<uses-permission android:name="android.permission.WAKE_LOCK"/>
<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
<uses-permission android:name="android.permission.READ_MEDIA_AUDIO"/>
<uses-permission android:name="android.permission.READ_MEDIA_VIDEO"/>

<service android:name="com.ryanheise.audioservice.AudioService"
    android:foregroundServiceType="mediaPlayback"
    android:exported="true" tools:ignore="Instantiatable">
  <intent-filter>
    <action android:name="android.media.browse.MediaBrowserService"/>
  </intent-filter>
</service>
<receiver android:name="com.ryanheise.audioservice.MediaButtonReceiver"
    android:exported="true">
  <intent-filter><action android:name="android.intent.action.MEDIA_BUTTON"/></intent-filter>
</receiver>
```

要点：
- `MainActivity` 继承 `AudioServiceActivity`（或 Fragment 版），否则锁屏/通知点击无法回到界面。
- `AudioSessionConfiguration.music()`；监听 `interruptionEventStream`（来电暂停、结束后按策略恢复）与 `becomingNoisyEventStream`（拔耳机暂停）。
- 前台服务只在真正播放时启动，暂停超过 5 分钟自动降级，避免被系统判定滥用。
- OEM 后台限制（MIUI / EMUI / ColorOS）：首次进入设置页时给出"允许后台运行 + 忽略电池优化"的一键引导，并记录是否已授权。
- 通知渠道：`playback`（低优先级、常驻）+ `tasks`（转换/扫描进度）。
- iOS 预留：`UIBackgroundModes: audio`、`MPNowPlayingInfoCenter`、`MPRemoteCommandCenter`，audio_service 已封装，本期只保证抽象层不写死 Android API。

### 4.2 定时关闭

状态模型：

```dart
sealed class SleepTimer {}
class SleepOff extends SleepTimer {}
class SleepAt extends SleepTimer { final DateTime endsAt; final Duration fade; }
class SleepEndOfTrack extends SleepTimer { final Duration fade; }
class SleepEndOfQueue extends SleepTimer {}
```

实现：
- Timer 归属 AudioHandler，每 1s 更新剩余；状态持久化 `endsAt`，进程重启后按绝对时间重算，过期即视为结束（不自动续播）。
- 到点流程：渐弱（默认 10s，可 0–30s）→ `pause()` → 可选 `stop()` 释放服务 → 清理通知 → 写一条 `sleep_sessions` 记录。
- 三种触发：倒计时 / 播完当前 / 播完队列；另加"指定时刻"（如 23:30）作为 P1。
- UI：播放页定时按钮显示剩余角标；快选 15/30/45/60/90 分钟 + 滚轮自定义 + 渐弱滑杆；到点前 60s 发一条轻提示（不弹窗打断）。
- 边界：定时器运行中用户手动暂停 → 停止计时还是继续倒计时？取"继续倒计时但到点只停播不报错"，并在设置里提供开关。

### 4.3 看完暂停

- 监听 `processingState == completed`：
  - `pauseAtEnd`（默认）：`pause()`，位置停在结尾；可选"回到开头但不播"。
  - `stopAndReset`：`stop()` + `seek(0)`，释放前台服务。
  - `playNext`：队列前进。
  - `repeatOne`：`seek(0)` + `play()`。
- 视频预览（转换前试看）同样走该策略，播完停在封面帧，不自动循环。
- 队列模式注意：见 3.3，pauseAtEnd 时用单条步进，避免 ExoPlayer 自动进阶。

### 4.4 视频转音频

双通道流水线：

```
选择视频
  → MediaExtractor 探测音轨（mime / 采样率 / 声道 / 时长）
  → 音轨编码 ∈ {aac, mp3, opus, flac} 且容器可封装？
      是 → MediaMuxer 直接 copy 到 .m4a（不重编码，10 分钟视频约 1–3 秒）
      否 → ffmpeg -vn -c:a aac -b:a 128k（ffmpeg_kit_flutter_new_audio）
  → MediaMetadataRetriever 抽 3 帧（10% / 50% / 90%）→ 选封面
  → 写 MediaItems（originVideoPath 记录来源）→ 触发封面缓存
```

- 选择音频输出格式：默认 `.m4a`（兼容性最好）；源为 opus/flac 时可选原样封装。
- 任务队列：`conversion_jobs` 表 + 串行执行（同时最多 2 个），幂等键 = 源文件 hash；失败重试 3 次，指数退避；长任务挂 `tasks` 通知，进度节流 500ms。
- 文件监听：转换中 App 被杀，重启后把 `running` 状态改回 `pending` 并续跑。
- 内存：ffmpeg 以子进程/原生库执行，Dart 侧只传路径，不加载媒体数据。

### 4.5 封面体系

解析优先级（命中即停）：

1. 用户自定义封面（`coverId` 指向本地自定义资源）
2. 音频内嵌图（`MediaMetadataRetriever.embeddedPicture`）
3. 同目录 `cover.jpg` / `folder.jpg` / `<同名>.jpg|png|webp`
4. 转换视频时生成的抽帧封面
5. 远程目录 `folder.jpg`（走 `readSmall`，限制 2MB）
6. 生成占位：标题首字 + 由路径哈希决定的低饱和渐变

自定义能力：
- 相册选图 → 1:1 裁剪（image_cropper）→ 输出 1024px WebP → 写入 app 目录。
- 视频换封面：时间轴拖动取 8 张候选帧，选一张。
- 恢复默认：删除 `coverId`，回落到解析链。
- 缓存键 = `sha1(path|size|mtime)`；文件变动自动失效；三档尺寸一次生成，列表只解 `_t`（`cacheWidth` 限制解码尺寸）。

### 4.6 扫描与索引

- 本地：`MediaStore` 快速拉取音频（含时长/专辑），视频走目录遍历；用户授权目录用 SAF tree URI 持久化。
- 增量：以 `(path, size, mtime)` 判断变更；删除走软删 + 30 天清理。
- 并发：扫描在 `Isolate` 内完成（`compute` 或长驻 worker），每 200 条批量写库（单事务）。
- 元数据：优先原生 `MediaMetadataRetriever`；失败时用 `audio_metadata_reader` 兜底（纯 Dart，支持 ID3/FLAC/MP4）。
- 目标：1 万条首次索引 < 60s，二次启动 < 800ms（读库直出）。

### 4.7 平板与横屏

- 断点：`< 600dp` 单栏 + 底部导航；`600–839dp` NavigationRail + 单栏；`≥ 840dp` 列表/详情双栏，播放页常驻右栏。
- 播放页：竖屏 = 上封面下控制；横屏 = 左封面右控制 + 队列侧栏；封面最大 420dp，避免大屏空旷。
- 折叠屏：监听 `MediaQuery` 尺寸变化，不重建播放状态。
- 触控目标 ≥ 48dp，平板字号不放大过度（正文 14–15sp）。

---

## 5. UI / UX 设计规范

### 5.1 设计语言

关键词：深夜、安静、包裹感、低唤醒。参考 Wenku8_Flutter 的做法——自定义调色板（原始 / 系统 / 自定义 seed 三源）、多字体可选、玻璃与柔和描边、克制的触感与转场；不照搬阅读器的书卷气，改为"夜间电台"的质感。

- 深色优先，浅色为完整对等主题（不是反色）。
- 背景不用纯黑，用带蓝的深灰，减少 OLED 拖影与刺眼。
- 主色由当前封面取色生成，无封面时回落到品牌紫。
- 玻璃只用于浮层（迷你条、Sheet、播放页控制区），列表不用，避免性能与廉价感。
- 播放页背景 = 封面预模糊图 + 双层渐变遮罩（不用实时 `BackdropFilter`，低端机不卡）。

### 5.2 设计令牌

| 类别 | 值 |
|---|---|
| 背景 / 表面 / 浮起 | `#0A0C10` / `#12161D` / `#1A2029` |
| 描边 | `rgba(255,255,255,0.08)` |
| 文本 主/次/弱 | `#F2F5F9` / `#9AA4B2` / `#6B7686` |
| 品牌主色 | `#8E86F0`（夜雾紫） |
| 强调色 | `#E8C39E`（暖沙，用于定时/收藏等状态） |
| 成功 / 警告 / 错误 | `#4ADE80` / `#FBBF24` / `#F87171` |
| 圆角 | 8 / 14 / 22 / 32 / 全圆 |
| 间距 | 4 的倍数：4 8 12 16 24 32 48 |
| 字号 | 11 / 12 / 13 / 15 / 17 / 20 / 24 / 28 |
| 行高 | 正文 1.55，标题 1.25 |
| 动效 | 状态 120ms · 页面 220ms · 封面 320ms · 弹簧 Sheet |
| 模糊 | 封面背景 sigma 40（预渲染），浮层 20 |

字体：默认系统字体（中文思源黑体/鸿蒙体随系统）；标题可选"思源宋体"作为氛围款；数字与时间用等宽（`fontFeatures: tabularFigures`）。

### 5.3 信息架构

```
底部导航（手机）
├ 首页     继续收听 / 最近添加 / 收藏 / 定时快捷 / 睡眠统计入口
├ 资料库   来源（本地·WebDAV·SMB·SFTP）/ 文件夹 / 播放列表 / 标签
└ 设置     播放 / 外观 / 存储与缓存 / 协议源 / 转换 / 关于

常驻迷你播放条（三 Tab 之上） → 上滑/点击进入全屏播放页
```

全屏播放页（`/player`，Modal 式纵向滑入）：
- 顶部：下拉收起、右上更多（睡眠统计、音效、分享）
- 封面区：圆角 22、投影极轻、左右滑动切歌（跟手位移 + 阻尼）
- 信息区：标题（最多 2 行）、作者/来源、收藏
- 进度区：细线波形/进度（拖动放大拇指）、时间、章节标记（有则显示）
- 控制区：上一首 / 后退 15s / 播放暂停（56dp 主按钮）/ 前进 30s / 下一首
- 次级区：定时 · 倍速 · 封面 · 队列 · 音效（图标 + 文字，5 等分）
- 上滑：队列 Sheet（当前项高亮、拖动排序、滑动删除）

借鉴网易云的三处细节：迷你播放条带一圈细进度环；播放页主视觉默认是缓慢旋转的黑胶（可在设置里关掉，省电）；上滑展开的是"信息页"（章节 / 波形 / 来源 / 封面管理），不是歌词页。长系列内容用"单集列表 + 更新提醒"的播客式结构，正好对应 ASMR 的系列作品。

### 5.4 关键交互

- 双击封面左右半边：±15s，中央浮出提示。
- 进度条拖动：跟手预览时间，松手 seek；拖动中不跳变。
- 定时面板：底部 Sheet，快选 Chip + 滚轮 + 渐弱滑杆 + "播完当前"开关。
- 长按列表项：多选模式（收藏、加列表、转码、删本地）。
- 下拉刷新：远程源增量同步（本地源禁用）。
- 空状态：一句话说明 + 主行动按钮（"添加媒体源" / "扫描本机"），不堆插画。

### 5.5 无障碍与性能

- 对比度 ≥ 4.5:1；次要文本不低于 3:1 且不承载关键信息。
- 所有纯图标按钮带 `semanticLabel`；播放按钮朗读"播放/暂停"+ 曲名。
- 支持系统字号 0.85–1.3×，播放页信息区可换行不截断。
- 列表 `itemExtent` + `RepaintBoundary`；封面一律 `cacheWidth`。
- 冷启动 < 1.5s（首帧），列表滚动掉帧 < 1%，播放内存 < 250MB。

---

## 6. 依赖清单（已核对 pub.dev 最新版本，2026-11-27）

| 用途 | 包 | 版本 |
|---|---|---|
| 播放 | just_audio | 0.10.6 |
| 媒体会话/前台服务 | audio_service | 0.18.19 |
| 音频焦点 | audio_session | 0.2.4 |
| 状态 | flutter_riverpod | 3.5.0 |
| 路由 | go_router | 18.1.4 |
| 数据库 | drift / sqlite3 | 2.35.4 / 3.9.2 |
| 键值 | shared_preferences | 2.x |
| 密钥 | flutter_secure_storage | 11.2.0 |
| 网络 | dio | 5.11.1 |
| WebDAV | webdav_client | 1.2.2 |
| SMB | smb_connect | 0.0.9 |
| SFTP | dartssh2 | 4.2.0 |
| FTP | ftpconnect | 3.0.0 |
| 本地流代理 | shelf | 1.4.3 |
| 转码兜底 | ffmpeg_kit_flutter_new_audio | 3.0.0 |
| 元数据兜底 | audio_metadata_reader | 1.8.1 |
| 图片 | cached_network_image / palette_generator | 4.0.7 / 0.3.3+7 |
| 裁剪 | image_cropper | 14.0.0 |
| 选择文件 | file_picker | 13.4.1 |
| 权限 | permission_handler | 13.0.2 |
| 通知 | flutter_local_notifications | 23.0.4 |
| 屏幕常亮（可选） | wakelock_plus | 1.8.2 |
| 分享/导出 | share_plus | 13.3.1 |

说明：
- `sqlite3_flutter_libs` 已 EOL，改用 `sqlite3` 3.x 的 native assets，不再引入该包。
- `ffmpeg_kit_flutter_new_audio` 是社区维护的 ffmpeg-kit 分支的纯音频包，体积显著小于全量包，足够 `-vn -c:a` 场景；若后续需要 ape/wma 解码，再换全量包。
- `video_thumbnail` 最后更新停在 2025 年，且不支持新 SDK 约束，改用原生 `MediaMetadataRetriever` 抽帧，减少一个不稳定依赖。

---

## 7. 工程、构建与质量

### 7.1 环境（当前机器状态）

已具备：JDK 21、Git 2.55、Python 3.13、`platform-tools/adb`。
缺失：**Flutter SDK、Android SDK（platforms/build-tools/cmdline-tools）**，需先安装（约 2GB 下载）。

```bash
# 1) Flutter 3.50.1
git clone -b stable --depth 1 https://github.com/flutter/flutter.git D:/dev/flutter
export PATH="/d/dev/flutter/bin:$PATH"
flutter --version    # 期望 Dart 3.14.0

# 2) Android SDK（命令行工具）
#    下载 commandlinetools-win，解压到 D:/dev/android-sdk/cmdline-tools/latest
sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0"
flutter config --android-sdk D:/dev/android-sdk
flutter doctor -v
```

### 7.2 工程与签名

- 包名：`com.pcxx.nightwhisper`（待定）；`minSdk 26`、`targetSdk 36`、`compileSdk 36`。
- 架构：`arm64-v8a` + `armeabi-v7a`（ffmpeg 体积考虑，首发可只出 arm64）。
- 签名：`android/key.properties`（gitignore）+ `asmr-release.jks`，CI 用环境变量注入。
- 产物：`flutter build apk --release --split-per-abi`，同时出 universal 便于分享。
- `.gitignore`：`key.properties`、`*.jks`、`.env`、`build/`、`.dart_tool/`。

### 7.3 测试策略

| 层级 | 范围 | 工具 |
|---|---|---|
| 单元 | 定时器状态机、完成策略、队列随机算法、缓存键、路径安全 | flutter_test |
| Widget | 播放页控制、定时 Sheet、列表多选 | flutter_test |
| 集成 | 息屏 30 分钟、蓝牙按键、断点恢复、WebDAV 播放 | integration_test + adb |
| 手工 | 各 OEM 后台存活、平板横竖屏、弱网 seek | 检查清单 |

### 7.4 日志与可观测

- 结构化日志（级别/模块/耗时/请求 ID），release 只保留 warn 以上，环形缓冲 2MB。
- 崩溃：`FlutterError.onError` + `PlatformDispatcher.onError` 落盘，设置页可导出。
- 关键埋点（本地）：播放成功率、seek 耗时、首帧耗时、转换耗时、协议错误码。

---

## 8. 里程碑

| 阶段 | 内容 | 交付验收 |
|---|---|---|
| M0 | 环境搭建、工程骨架、主题令牌、CI（analyze + test） | 真机可跑空壳，`flutter analyze` 零告警 |
| M1 | 播放内核：本地导入、后台/息屏、通知锁屏、定时、断点、完成策略 | 锁屏连续播放 30 分钟不中断；定时到点渐弱停止；杀界面后仍可控 |
| M2 | 媒体库：扫描、元数据、封面、收藏/历史/搜索/列表 | 1 万条索引 < 60s；列表 60fps；封面缺失率 < 2% |
| M3 | 视频转音频：快速通道 + ffmpeg 兜底 + 抽帧封面 + 任务队列 | 10 分钟 mp4 转换 < 3s（快速通道）；失败可重试；后台通知可见 |
| M4 | 协议源：WebDAV → SMB → SFTP → FTP，代理流 + 缓存 | 远程 1GB 文件拖动 seek < 1.5s；断网有明确提示；凭据加密存储 |
| M5 | 打磨：平板双栏/横屏、动效、统计、书签/AB、小组件、签名包 | 平板无布局错位；冷启动 < 1.5s；release APK 可安装升级 |
| iOS | 后台音频、Now Playing、远程控制、文件导入 | 预留，不在本期 |

---

## 9. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| ffmpeg-kit 官方已停更，依赖社区分支 | 构建/体积风险 | 锁定 `ffmpeg_kit_flutter_new_audio 3.0.0`，优先走原生 MediaMuxer；抽象 `AudioExtractor` 接口便于替换 |
| Android 14/15 前台服务与通知权限收紧 | 息屏被停 | 严格 `mediaPlayback` 类型、按需启动、引导忽略电池优化、真机矩阵回归 |
| 国产 ROM 杀后台 | 整夜播放中断 | 白名单引导 + 播放中断检测 + 恢复提示 |
| SMB 库仅支持 SMB2/2.1 | 部分 NAS 连不上 | 主推 WebDAV；SMB 失败时给出"改用 WebDAV"的明确引导 |
| webdav_client 久未更新 | 兼容性/证书问题 | 封装 `WebDavClient` 薄层，必要时 fork 修 Digest/自签证书 |
| 大文件远程 seek 慢 | 体验差 | 代理 Range + 4MB 预读 + 磁盘 LRU；FTP 降级整文件缓存并提示 |
| 扫描大量文件卡顿 | ANR | Isolate + 批量事务 + 分页 UI |
| 平板布局返工 | 进度 | M0 就把断点与双栏骨架搭好，不等 M5 |
| 自签 iOS 7 天过期 | 后续 | 后续用 AltStore/SideStore 说明，不影响本期 |

合规：仅本地与用户自有 NAS；不内置内容源、不抓取第三方站点；隐私政策说明"凭据仅存本机 Keystore"。

---

## 10. 待确认决策

1. **应用名与包名**：暂定「夜语 NightWhisper」/ `com.pcxx.nightwhisper`，是否采用？
2. **"看完暂停"语义**：确认是"播完当前停在结尾"，还是"视频试看结束就暂停"？默认按前者实现并做成可配置。
3. **首发分发方式**：确认只做侧载 APK（可用全盘存储权限 + 忽略电池优化引导），还是也要考虑上架（需改纯 SAF）？
4. **飞牛 OS 接入方式**：你平时用 WebDAV 还是 SMB？决定 M4 的默认预设顺序。
5. **ASMR 专属增强**：是否需要多轨混音（雨声 + 人声）、AB 片段循环、睡眠报告？这三项影响 M5 排期。

确认后我按 M0 → M1 开始落地：先装 Flutter/Android SDK，生成工程骨架、主题令牌与播放内核，再逐阶段交付可安装的 APK。
