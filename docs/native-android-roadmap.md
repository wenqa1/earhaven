# EarHaven 原生 Android 路线图

Android 的开发入口是 [`native/android`](../native/android)，使用 Kotlin 和 Jetpack Compose。仓库根目录的 Flutter 客户端作为迁移基线。SwiftUI 工程位于 [`native/ios`](../native/ios)。

每轮先核对当前代码、未提交变更、单测与 Lint 报告，再完成下表中最靠前的一项。记录实际操作、设备条件和待验项。Windows 本地构建从工作区加载 `.local/env.ps1`，在 `native/android` 运行 `./gradlew.bat --offline --no-daemon --console=plain checkArchitecture :data:testDebugUnitTest :data:lintDebug :features:lintDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`。同步变更走 PR 检查与审核。

## iOS 和 iPadOS 16.2 兼容性

- 2026-11-30 将 Xcode 工程、App、UI 测试和 Swift Package 的最低部署版本统一为 16.2。最低版本 CI 检查应用包声明，在 16.2 的 iPhone 和 iPad 模拟器分别验证安装、启动及首次建库。功能回归继续用 iOS 26.5 的 XCTest。
- CI 在 `535083e` 确认应用包的 `MinimumOSVersion` 为 `16.2`，iPhone 14 和 iPad（第 10 代）在 16.2 模拟器均通过安装、首页启动和 SQLite 首次建库。 [最低版本验证与首页截图](https://github.com/wenqa1/earhaven/actions/runs/46358146364/job/141646961681)
- 实体 iPhone 和 iPad 待验。下一项开发任务是 A6 WebDAV。

## A5 视频导入与封面

- Android 与 iOS 使用系统选择器多选音频和视频。视频任务按源文件 SHA-256 判重，处理状态写入本地数据库。AAC 优先无损封装为 M4A，其他可解码的音轨转为 AAC/M4A。Android 优先用系统提取器和取帧器，必要时使用 FFmpeg，iOS 使用 AVFoundation。
- 封面确认先展示大图，再展示带时间的候选帧。自动推荐跳过黑屏和纯色帧，仍可手选这些帧、从相册替换或在无推荐时直接入库。确认后音频和封面一起加入资料库。原视频默认保留，移入回收站依赖系统和文件提供方的可恢复操作。
- Android 用 WorkManager 执行并恢复导入。处理中可以从进度通知回到任务面板，也可以取消或重试。iOS 先登记整批任务，回到前台继续处理。若在确认封面提交前强停，重开会恢复所选封面，等待再次确认。

### 2026-11-30 验证

- Android `59a9e2a` 通过模块边界、51 项单测、Lint、Debug 构建及 6 项 API 26 Room 测试。三个模块 Lint 合计 0 错误、12 条警告。覆盖安装 `E354CAF7C1A5` 后，12 条既有音频、14 项导入任务和 10 个队列位置保留。 [Android CI](https://github.com/wenqa1/earhaven/actions/runs/46353996679)
- API 26 通过系统选择器验证 AAC、带 MP3 音轨的 MP4、MOV、MKV，以及无音轨提示。交付 APK 的 518 个 AAC 音频包与原视频逐一一致。前两秒为黑帧的样本自动推荐约 3 秒处的彩色帧。实测手选帧、相册封面、重复跳过、从通知返回并取消、强停续跑、播放、暂停、拖进度、队列和返回。把同一系统文档由无音轨视频替换成带 MP3 音轨的视频后，重新选择能成功导入并产生 8 张候选帧。封面面板在 360 dp 双倍字号及 960 dp 横屏的控件均可到达。
- iOS `b78d1c7` 通过 iOS 16.4 安装启动、36 项 Swift 包测试及 iOS 26.5 的 4 项 XCTest。视频用例覆盖 AAC、MP3 音轨、无音轨、重复、取消、提取时强停、保存时强停后恢复所选帧，以及入库播放。 [iOS CI](https://github.com/wenqa1/earhaven/actions/runs/46349556170)
- A0–A4 回归通过。Android 五个基线分别执行 21、31、31、35、46 项单测，Lint 和 Debug 构建通过。API 26 回归 A3 的播放、队列、系统 STOP、强停续播及 A4 的定时恢复与片尾停止。iOS 五个基线的 CI 已重跑。Flutter 基线通过格式检查、分析和 133 项测试。
- Android 13 及以上的通知授权、两端系统回收、iOS 实际文件选择器和相册，以及真机通知与媒体行为待验。继续保留 A3 的长时锁屏、耳机、蓝牙和通话验收。真实飞牛 NAS 在 A6 验收。
- [草稿 PR #12](https://github.com/wenqa1/earhaven/pull/12) 以 A4 分支为基线。按任务文件 §0 指定的 §3 顺序，下一项是 A6 WebDAV，先验证目录解析与播放所需的 Range，之后再验真实 NAS。主题、播放皮肤和分类导入继续由各自的 UI 任务跟踪。

### 导入界面参考

2026-11-30 查询 GitHub 仓库搜索 `android music player language:Kotlin` 和 `android music player compose language:Kotlin`，按 Stars 降序筛选。下表是与本轮相册换封面、候选浏览及批次处理最相关并核对过对应分支提交、许可证、截图和源码的项目。EarHaven 使用现有配色、自己的封面和 Compose 实现。

| 项目 | Stars、维护和许可证 | 用到 A5 的交互 |
|---|---|---|
| OuterTune | 5,472，`lite` 分支头为 2026-10-12，GPL-3.0。 | 保留现有内容页，在任务面板内浏览条目。封面的照片预览和候选帧使用真实文件。 [截图](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/fastlane/metadata/android/en-US/images/phoneScreenshots/01.jpg) · [选择面板](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/app/src/main/java/com/dd3boh/outertune/ui/dialog/AddToPlaylistDialog.kt#L100-L120) · [许可证](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/LICENSE) |
| Retro Music Player | 5,428，`dev` 分支头为 2026-11-20，GPL-3.0。 | 读取图片后更新可见预览，确认后写入资料库。 [截图](https://github.com/RetroMusicPlayer/RetroMusicPlayer/blob/41af88df479c9571592327d0ccc53901f6a67b6e/fastlane/metadata/android/en-US/images/phoneScreenshots/2.jpg) · [封面编辑](https://github.com/RetroMusicPlayer/RetroMusicPlayer/blob/41af88df479c9571592327d0ccc53901f6a67b6e/app/src/main/java/code/name/monkey/retromusic/activities/tageditor/AlbumTagEditorActivity.kt#L135-L151) · [许可证](https://github.com/RetroMusicPlayer/RetroMusicPlayer/blob/41af88df479c9571592327d0ccc53901f6a67b6e/LICENSE.md) |
| APlayer | 1,877，`compose` 分支头为 2026-11-27，GPL-3.0。 | Compose 选择列表使用稳定条目键和清楚的选中状态。本轮把它用于视频任务和候选帧。 [截图](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/fastlane/metadata/android/en-US/images/phoneScreenshots/02.jpg) · [选择列表](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/app/src/main/java/remix/myplayer/ui/screen/SongChooserScreen.kt#L155-L170) · [许可证](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/LICENSE) |

专辑大小图层级对照网易云音乐的公开上架页。封面预览后再确认的顺序对照 Apple Music 的歌单封面说明。 [网易云音乐 App Store 页面](https://apps.apple.com/cn/app/id590338362) · [Apple Music 用户指南](https://support.apple.com/guide/iphone/create-playlists-iph21addc265/ios)

另对照 Auxio（4,530 Stars，`dev` 分支 2026-11-29 更新）和 Gramophone（2,419 Stars，`beta` 分支 2026-11-29 更新）。两者都是 GPL-3.0。任务面板沿用 Auxio 的列表与操作层次，封面确认沿用 Gramophone 的大封面与次级控件层次。候选帧和任务状态来自耳畔的导入任务与私有文件。 [Auxio 截图](https://github.com/OxygenCobalt/Auxio/blob/e996e61b952cc324accc5a83cd02b67f82291538/fastlane/metadata/android/en-US/images/phoneScreenshots/shot3.png) · [Auxio 队列](https://github.com/OxygenCobalt/Auxio/blob/e996e61b952cc324accc5a83cd02b67f82291538/app/src/main/java/org/oxycblt/auxio/playback/queue/QueueFragment.kt) · [Gramophone 截图](https://github.com/FoedusProgramme/Gramophone/blob/ab0099ffea244c8b9913df6c37b9665cc55be708/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_4.jpg) · [Gramophone 播放面板](https://github.com/FoedusProgramme/Gramophone/blob/ab0099ffea244c8b9913df6c37b9665cc55be708/app/src/main/java/org/akanework/gramophone/ui/components/PlayerBottomSheet.kt)

Android 转码依赖固定为 `dev.ffmpegkit-maintained:ffmpeg-kit-min:8.1.9`。该 AAR 包含 LGPL-3.0 许可和 `arm64-v8a`、`x86_64` 原生库。已核对 AAR 的 SHA-256 `bfbdb3fcc53c0583e08624ab1560309d936745fe63e965715017a764aaabdc6f`。分发 APK 时将随该库维护相应许可与源码获取说明。 [上游版本](https://github.com/ffmpegkit-maintained/ffmpeg/releases/tag/v8.1.9-lts-android)

## 此前 · A4 睡眠定时

- Android 和 iOS 的播放页都可选择 10、15、20、30、60 分钟或自定义 1–180 分钟，也可选择「播完当前」或「播完列表」。三种模式互斥，当前状态显示在播放页，随时可取消。
- 倒计时按毫秒截止时间保存。最后 10 秒线性降低播放器音量，到点暂停并立刻恢复原音量和手动续播能力。重开应用读取已保存的截止时间。两端确认写入后才接受变更，写入失败保留原定时。播放定时不改系统音量。
- 「播完当前」在片尾暂停，优先于连播和单曲循环。「播完列表」按当前队列继续到最后一条，定时结束后保留原播放模式。手动切曲不算播完。自动续播遇到失效文件时清除发起该次续播的定时并保留错误提示。

### 2026-11-30 验证

- A0–A3 复验通过。Android 各版本通过 21、31、31、35 项单测、Lint 和 Debug 构建。API 26 本轮重跑 A2 的 5 项与 A3 的 6 项 Room 测试，并重新操作 A3 的播放、暂停、拖动、队列、返回、系统 STOP 和强停恢复。Flutter 格式检查、静态分析和 133 项测试通过。iOS A0–A3 均重跑两档模拟器。 [A0 iOS](https://github.com/wenqa1/earhaven/actions/runs/46318426480) · [A1 iOS](https://github.com/wenqa1/earhaven/actions/runs/46318433447) · [A2 iOS](https://github.com/wenqa1/earhaven/actions/runs/46318441344) · [A3 iOS](https://github.com/wenqa1/earhaven/actions/runs/46322584564)
- Android `ac62890` 通过模块边界、46 项单测、Lint、Debug 构建和 6 项 API 26 Room 设备测试。Lint 为 0 错误、9 条警告。API 26 使用 `BBB99754CAC7` 覆盖安装，合成音频、封面、队列和断点保留。验证一分钟倒计时到点暂停、强停后恢复原截止时间、取消后重开保持关闭、两种播完模式，以及 360 dp 双倍字号与 960 dp 横屏。 [Android CI](https://github.com/wenqa1/earhaven/actions/runs/46336183927)
- iOS `894b806` 通过模块边界、36 项 Swift 包测试、iOS 16.4 安装启动及建库、iOS 26.5 的 3 项 XCTest。播放回归用真实 AVPlayer 验证定时重开恢复、两种播完选项切换和当前音频片尾停播。渐弱、音量恢复和写入失败由可控时钟与存储测试覆盖。 [iOS CI](https://github.com/wenqa1/earhaven/actions/runs/46333670422)
- A3 红米 K60、小米平板 8 Pro、iPhone 与 iPad 的 30 分钟锁屏或后台播放、实际音量、蓝牙与通话中断仍待真机验收。真实飞牛 NAS 在 A6 验收。
- A4 之后推进了 A5 的系统选择器、音轨提取和封面确认。WP6 的三套播放皮肤及完整定时面板仍保留在 UI 进度表。

### 定时交互参考

2026-11-30 按 GitHub Stars 核对 Kotlin 播放器。下列项目均为 GPL-3.0。EarHaven 使用自己的定时逻辑、样式和图标。

| 项目 | Stars 与维护 | 对照和应用 |
|---|---|---|
| Metrolist | 15,428，`main` 分支 2026-11-29 有提交 | 定时面板提供时长、剩余时间与取消；耳畔在播放页和面板共享同一状态。该提交 README 中的播放页截图路径不可用。 [定时面板源码](https://github.com/MetrolistGroup/Metrolist/blob/c0c2afcded560f8601e1ad361cc327ff9c52eb14/shared/src/commonMain/kotlin/com/metrolist/shared/ui/components/SleepTimerDialog.kt#L140) |
| ArchiveTune | 8,991，`main` 分支 2026-11-23 有提交 | 用底部面板收纳常用时长和片尾选项。耳畔在一组单选中呈现三种模式。 [播放器截图](https://github.com/rukamori/ArchiveTune/blob/210a0f430f50981cde5dda262804e7cb3a2939f1/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_2.jpg) · [定时面板源码](https://github.com/rukamori/ArchiveTune/blob/210a0f430f50981cde5dda262804e7cb3a2939f1/app/src/main/kotlin/moe/rukamori/archivetune/ui/player/SleepTimerBottomSheet.kt#L146) |
| Voice | 3,326，`main` 分支 2026-11-29 有提交 | 在播放操作附近显示倒计时，并清楚区分倒计时与播完当前章节。耳畔把剩余时间和播完模式显示在定时入口。 [定时状态截图](https://github.com/PaulWoitaschek/Voice/blob/26f326a84b414d69a1104639049b398e4a5716d8/fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png) · [定时状态源码](https://github.com/PaulWoitaschek/Voice/blob/26f326a84b414d69a1104639049b398e4a5716d8/core/sleeptimer/api/src/main/kotlin/voice/core/sleeptimer/SleepTimer.kt#L14) |

网易云音乐的官方商店介绍把定时关闭和循环列为收听控制。Apple 的 iPhone 使用手册展示系统倒计时结束时停止播放的操作。 [网易云音乐 App Store](https://apps.apple.com/cn/app/id590338362) · [Apple 使用手册](https://support.apple.com/guide/iphone/set-timers-and-alarms-iph8241d6b2a/ios)

## 此前 · A3 播放引擎与后台播放

- Android 由 Media3 前台服务统一处理应用、通知和系统媒体命令。播放页显示当前模式，可切换播完暂停、连续播放和单曲循环。普通第三方应用无法读取播放队列。系统停止命令保存断点并停止解码，再次播放时从同一音频位置继续。Room 2 → 3 迁移保留队列和各 `AudioLocation` 的进度。
- iOS 由 AVPlayer、AVAudioSession 和系统媒体控制接管本机音频播放。Core Data 在暂停、跳转和退到后台时保存断点。自然播完将对应位置归零。过期加载和播完回调无法覆盖新音频或更新的跳转。耳机断开和音频中断会暂停，由用户决定何时继续。

### 2026-11-30 验证

- A0–A2 在各自基线重跑 Android 构建、Lint、单测和 API 26 覆盖安装。A2 的 5 项 Room 设备测试通过。Flutter 格式检查、静态分析和 133 项测试通过。A0、A1、A2 的 iOS 16.4 启动和 iOS 26.5 测试均通过。 [A0 iOS](https://github.com/wenqa1/earhaven/actions/runs/46318426480) · [A1 iOS](https://github.com/wenqa1/earhaven/actions/runs/46318433447) · [A2 iOS](https://github.com/wenqa1/earhaven/actions/runs/46318441344)
- Android `3f4a7eb` 通过模块边界、35 项单测、6 项 API 26 Room 设备测试和 Debug 构建。Lint 为 0 错误、12 条警告。SHA-256 前缀为 `26E48F2545CC` 的 APK 从旧断点 `73,296 ms` 起播，并复验暂停、拖动、队列切换、后台播放、强停恢复、通知的播放与切曲、普通控制器连接被拒和系统停止后续播。该提交的 GitHub CI 也通过了 API 26 Room 测试。 [Android CI](https://github.com/wenqa1/earhaven/actions/runs/46324526417)
- A3 Android 前一版 `6B7F0E61EE23` 的 API 26 回归覆盖系统选择器导入与判重、三种播放模式、缺失音源恢复重试、临时焦点归还后保持暂停，以及 360 dp 双倍字号和 960 dp 横屏。验收使用合成音频。
- iOS `f5cf6b9` 的模块边界、24 项 Swift 包测试、iOS 16.4 安装启动及建库、iOS 26.5 的 2 项 XCTest 均通过。播放用例验证 AVPlayer 播放、暂停、拖动、断点落盘、重启恢复和播完归零。 [iOS CI](https://github.com/wenqa1/earhaven/actions/runs/46322584564)
- A3 双端状态为 📱 待真机验收。红米 K60 和小米平板 8 Pro 的锁屏与系统通知，以及 iPhone 和 iPad 的后台播放，均需验收 30 分钟连续播放、实际声音、蓝牙控制、拔耳机和通话中断。真实飞牛 NAS 在 A6 验收。
- 下一项 A4 实现互斥的倒计时、播完当前和播完列表。先扩展 Android 现有倒计时和两端的播放会话，再用可注入时钟验证 10 秒渐弱、音量恢复、优先级、取消和杀进程恢复。

### 播放交互的源码对照

GitHub Stars 按 2026-11-30 快照降序列出。三个项目均使用 GPL-3.0。维护日期取对应分支的提交。

| 项目 | Stars 与维护 | 对照和应用 |
|---|---|---|
| ArchiveTune | 8,992，`main` 分支 2026-11-23 有提交 | 核对播放与重复模式入口及媒体通知。耳畔把模式放在播放控件旁，由同一会话处理系统通知和应用操作。 [播放页截图](https://github.com/rukamori/ArchiveTune/blob/210a0f430f50981cde5dda262804e7cb3a2939f1/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_2.jpg) · [Media3 服务](https://github.com/rukamori/ArchiveTune/blob/210a0f430f50981cde5dda262804e7cb3a2939f1/app/src/main/kotlin/moe/rukamori/archivetune/playback/MusicService.kt#L1403) |
| OuterTune | 5,472，`lite` 分支 2026-10-12 更新说明，项目声明停止活跃开发 | 核对当前条目标记和按索引点播。耳畔由播放服务发布当前队列和索引，队列页与系统切曲同步。 [队列截图](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/assets/gallery/queue_expanded.png) · [队列源码](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/app/src/main/java/com/dd3boh/outertune/ui/player/Queue.kt#L810-L830) |
| Voice | 3,326，`main` 分支 2026-11-29 有提交 | 核对书籍位置与章节进度的关联。耳畔将进度存到 `AudioLocation`，从真实资料库恢复原文件与断点。 [播放截图](https://github.com/PaulWoitaschek/Voice/blob/26f326a84b414d69a1104639049b398e4a5716d8/fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png) · [进度源码](https://github.com/PaulWoitaschek/Voice/blob/26f326a84b414d69a1104639049b398e4a5716d8/core/playback/impl/src/main/kotlin/voice/core/playback/PlayerControllerImpl.kt#L67-L93) |

Apple Music 用于核对从迷你播放器展开后续播放列表的操作。网易云音乐官方商店图用于核对进入播放页前后的封面和标题层级。 [Apple Music 队列指南](https://support.apple.com/en-us/109336) · [网易云音乐 App Store](https://apps.apple.com/cn/app/id590338362)

## 此前 · A2 数据模型与迁移

- Android 的资料库、导入与播放服务共用一套 Room 库。A2 是第一版 Room 模型，沿用 `native_library.db`，从原 SQLite 磁盘版本 `1` 在单一事务内升级到 `2`。失败会回滚。旧音频内容哈希保留为去重键和本机文件名，音频、位置和封面使用 UUID。队列顺序、当前音频、封面引用和各位置的断点随数据迁移。 [导出的 Room 模型](../native/android/data/schemas/com.pcxx.earhaven.nativeapp.data.db.LibraryDatabase/2.json)
- iOS 首次落盘使用 Core Data 模型 `1`。先验证现有库的模型版本，已知模型在临时副本中迁移成功后替换，遇到未知版本时保留原库。A1 的 iOS 库只存在内存中，迁移测试使用独立的后继模型。 [Core Data 模型](../native/ios/EarHavenCore/Sources/EarHavenData/CoreData/LibrarySchema.swift)
- 两端按音频位置保存续播。删除博主后，音频移入「未归类」并保留播放列表和标签关联。合并标签在一个事务内保留不重复的音频关联。媒体来源用 `credentialRef` 引用安全存储，仍有关联位置时会拒绝删除来源。

### 本轮验证

- A0、A1 在各自提交上复跑 Android 单测、Lint 和 Debug 构建，分别通过 21 和 31 项单测。独立 API 26 模拟器复跑导入、暂停、跳转、队列、后台保存、重启和 A0 → A1 覆盖安装，并核对 360 dp 双倍字号和 960 dp 宽屏。Flutter 基线静态分析通过，133 项测试通过。 [A0 iOS 复验](https://github.com/wenqa1/earhaven/actions/runs/46313017434) · [A1 iOS 复验](https://github.com/wenqa1/earhaven/actions/runs/46313026760)
- A2 Android 在 `bee87e6` 通过模块检查、31 项单测、5 项 API 26 Room 设备测试和 Debug 构建。本地 Lint 为 0 错误、23 条警告。设备测试覆盖全部表、SQLite 1 → Room 2、异常回滚、未归类、标签并集、位置去重及播放列表回滚。CI 用 API 26 执行同一组数据测试。 [Android CI](https://github.com/wenqa1/earhaven/actions/runs/46316033382)
- API 26 从 A1 覆盖到 A2，本地 Debug APK SHA-256 前缀为 `D27B27870499`。四条原音频及选中封面的字节哈希保持一致，队列顺序和两个断点保留。Beta 从 `31,048 ms` 起播。验证暂停、跳转、切曲、强停重启、继续导入及同字节文件判重。合成素材和验收截图留在本地。
- A2 最终包在 360 dp 双倍字号和 960 dp 横屏复验了曲库封面、续听点、队列打开和系统返回。双倍字号的长作者名会显示省略号。
- A2 iOS 在 `26340b0` 通过导入边界与 15 项 Swift 包测试，其中 11 项覆盖真实 Core Data SQLite。iOS 16.4 安装启动后，从应用沙盒查询到新库和「未归类」记录。iOS 26.5 的首页 XCTest 通过。 [iOS CI](https://github.com/wenqa1/earhaven/actions/runs/46316216827)
- 下一项为 A3 播放引擎与后台播放。用统一的 `PlaybackSession` 接入 UI、媒体命令和中断，继续使用按位置保存的续播数据。红米 K60、小米平板 8 Pro、iPhone、iPad 与真实飞牛 NAS 的对应验收仍待实机执行。 [A2 草稿 PR #9](https://github.com/wenqa1/earhaven/pull/9)

### 开源参考

2026-11-30 核对 GitHub Stars、许可证、提交、截图和源码。三个项目均使用 GPL-3.0，本轮复用了交互思路和数据关系。

| 项目 | Stars 与维护情况 | 本轮对照 |
|---|---|---|
| OuterTune | 5,471，`lite` 分支 2026-10-12 有提交，仓库说明已停止活跃开发 | 队列用封面和底色区分当前项，DAO 按存储顺序恢复。EarHaven 在迁移后用原队列条目和顺序呈现现有队列页。 [队列截图](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/assets/gallery/queue_expanded.png) · [队列 DAO](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/app/src/main/java/com/dd3boh/outertune/db/daos/QueueDao.kt) |
| Voice | 3,325，`main` 分支 2026-11-29 有提交 | 续听入口展示封面与已播进度，播放层将位置和章节关联。EarHaven 将断点绑定到声音所在位置，升级后从首页继续播放。 [首页截图](https://github.com/PaulWoitaschek/Voice/blob/26f326a84b414d69a1104639049b398e4a5716d8/fastlane/metadata/android/en-US/images/phoneScreenshots/1_en-US.png) · [进度更新](https://github.com/PaulWoitaschek/Voice/blob/26f326a84b414d69a1104639049b398e4a5716d8/core/playback/impl/src/main/kotlin/voice/core/playback/playstate/PositionUpdater.kt) |
| APlayer | 1,877，`compose` 分支 2026-11-27 有提交 | 曲库行用真实封面、标题和作者。身份迁移保留旧曲目关系。EarHaven 保留旧库封面和元数据，并保留源文件内容哈希。 [曲库截图](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/fastlane/metadata/android/en-US/images/phoneScreenshots/01.jpg) · [身份迁移](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/app/src/main/java/remix/myplayer/data/db/SongIdentityMigration.kt) |

Apple Music 用于对照从迷你播放条进入播放页和队列的路径，网易云音乐用于对照首页音频条目的封面与文字层级。 [Apple Music 队列指南](https://support.apple.com/en-us/109336) · [网易云音乐 App Store](https://apps.apple.com/cn/app/id590338362)

## 此前 · A1 架构与模块边界

- Android 将领域契约、内存数据实现和 Compose 页面拆成独立模块。当前导入与续播继续使用原有本地资料库，由 Hilt 为播放器 ViewModel 提供数据入口。
- iOS 使用本地 Swift Package 隔离领域与数据层，由应用入口组装仓库协议并传给 SwiftUI。A1 的依赖规则和检查命令见[原生模块边界](native-architecture.md)。
- Android A1 的 [模块边界、单测、Lint 和 Debug CI](https://github.com/wenqa1/earhaven/actions/runs/46306987310) 已通过。API 26 用 A0 的真实 Debug APK 导入两段合成音频并保存队列，将 A1 覆盖安装后核对文件、SQLite 与 01:30 续播点，再测试播放、进度跳转、切曲、重启和新增导入。
- A0 [PR #7](https://github.com/wenqa1/earhaven/pull/7) 的播放修复已同步到 A1。播放服务负责保存后台进度与队列，缓冲失败保留已有断点，媒体会话断开后可以再次点播。同步后的 Android 本地 31 项单测通过，Lint 0 错误、12 条警告，Debug 构建通过。
- iOS 的边界脚本和 4 项 Swift 包测试通过。在 iOS 26.5 的 XCTest 中确认 `home.brand`。iOS 16.4 已在 A1 编译、安装并核对首页。 [Native iOS CI](https://github.com/wenqa1/earhaven/actions/runs/46309258175)
- 下一项为 A2 数据模型与迁移，按任务文件实现 Room 和 Core Data 并验证资料保留与标签合并。

## 上轮 · A0 原生工程复验

- 2026-11-30 在 E 盘干净检出运行 `testDebugUnitTest`、`lintDebug` 和 `assembleDebug`。16 项单测通过，Lint 0 错误、11 条警告，Debug APK 构建通过。Android 工程与构建工作流和 [通过的 Android CI](https://github.com/wenqa1/earhaven/actions/runs/46297248600) 内容一致。
- 用与构建产物 SHA-256 相同的 APK 在独立 API 26 模拟器复验。系统选择器导入两段合成 WAV，验证播放、暂停、点击进度条跳转、队列切换、返回、系统媒体键与重启续播。抽查 360 dp 双倍字号和 960 dp 横屏。旧 Flutter 基线的静态分析和 11 项测试通过。
- A0 构建当时声明 iOS 16.0，已在 iOS 16.4 模拟器实测安装并打开「耳畔」首页。[启动作业与截图](https://github.com/wenqa1/earhaven/actions/runs/46302351539/job/141469888014)。iOS 26.5 由 `simctl` 安装启动后执行 `testHomeShowsEarHavenBrand`，1 项通过。[Native iOS CI](https://github.com/wenqa1/earhaven/actions/runs/46302351539) 两个作业均通过。
- A0 双端工程已验收。接续 A1 架构与模块边界。红米 K60、小米平板 8 Pro、iPhone、iPad、实际声音输出、锁屏与耳机行为、睡眠定时和真实飞牛 NAS 待验。

## Android 功能路线 · 后台、锁屏、耳机、音频焦点与睡眠定时

A3 的 Media3 会话覆盖应用内播放、队列、系统媒体命令和断点恢复。锁屏、耳机和通话留待真机验收。A4 通过同一会话发布三种睡眠定时的状态。

| 顺序 | 功能闭环 | 状态 |
|---|---|---|
| 1 | 首页入库、真实封面点播、收听进度和返回 | API 26 模拟器验收通过，真机与正式签名升级待验 |
| 2 | 同一实际播放队列、点选、上下一条和重开恢复 | API 26 模拟器验收通过，真机待验 |
| 3 | 资料库搜索与管理，导入异常、重复和权限反馈 | API 26 模拟器验收通过，真机待验 |
| 4 | Android 后台、锁屏、耳机、音频焦点和睡眠定时 | A3 模拟器通过，真机待验。A4 双端定时通过自动化验收 |
| 5 | 视频导入、音轨提取与封面确认 | A5 双端模拟器通过，实体设备和系统回收待验 |
| 6 | 自动选帧、手动选帧和相册封面 | 自动与手选通过双端模拟器；Android 系统相册替换通过，iOS 相册待验 |
| 7 | WebDAV 目录、扫描、播放、拖动和恢复 | 下一项 A6，真实 NAS 待验 |
| 8 | 系统主题、设置持久化、平板分栏和 Android 发布 | 待做 |

## 本轮 · 资料库导入结果与失败恢复

- 系统选择器多选后的每个文件都保留清理后的显示名和明确结果。已导入、已恢复、重复、无读取权限、无法读取、空文件、无法识别音频、保存失败分别映射到可读状态。批次汇总显示成功、重复和失败数量。
- 失败批次提供「重新选择音频」。选择器取消后保留原报告、资料库搜索词、列表位置和当前播放。资料库刷新失败有独立的「刷新资料库」动作。播放中的导入只刷新资料库，不重建现有 Media3 队列。
- 导入检测使用与 Media3 1.11.1 相同的 `MediaExtractorCompat`，在应用私有副本上确认音轨和非空样本。目标哈希路径被目录占用时报告保存失败，避免伪装成已恢复。

### 本轮验证

| 检查 | 结果 |
|---|---|
| 单测、Lint 与构建 | `testDebugUnitTest` 15 项通过，`lintDebug` 0 个错误、14 个警告，`assembleDebug` 通过。最终 APK SHA-256 前缀为 `12575bb2eca3`，与 API 26 验收机已安装包一致。 |
| 混合导入 | 系统选择器一批选入长文件名 MP3、同字节改名副本、0 字节 MP3 和损坏 MP3。报告显示「成功 1 条，重复 1 条，失败 2 条」，逐项文件名和原因可见。有效音频的内嵌标题写入资料库，副本哈希与源文件一致。 |
| 重选、取消与可播放格式 | 取消重选后原报告和 `ImportMix` 搜索词保留。重新选择 PCM WAV、AAC M4A、FLAC 和 IMA ADPCM WAV，报告显示成功 4 条。应用私有副本都已入库，原播放队列仍为四条。 |
| 播放中导入 | 导入时「潮汐落日」从约 64,891 ms 继续到 79,658 ms，媒体会话仍为四条队列，导入结果关闭后暂停在 64,750 ms 以上，资料库新增一条。 |
| 来源权限与读取失败 | 安装本地隔离的 DocumentsProvider，分别让一个文件抛出权限异常、另一个文件返回读取异常。报告显示「没有读取权限」和「无法读取文件」，不显示 URI、文档 ID 或异常原文，资料库和队列未变化。 |
| 布局与可达性 | 普通手机、360 dp 双倍字号、约 500 × 260 dp 矮横屏、800 dp 竖屏及 1,200 dp 横屏均可看到关闭和重选。长文件名在普通手机和 2× 竖屏中换行完整显示，短横屏已验证可滚动到操作区。 |
| 待验 | 红米 K60、小米平板 8 Pro、TalkBack、锁屏与通知端到端操作、耳机、音频焦点、睡眠定时、API 36 手势导航、正式签名升级、iOS 和真实 NAS。 |

## 上轮 · 播放队列与 Media3 同步

- 迷你播放条和全屏播放器共用实际播放队列。按 Media3 当前项定位队列、在既有顺序跳转和移动「下一条」，重开后恢复顺序、当前音频和断点。
- 导入完成只更新资料库列表，当前 Media3 队列、播放和进度保持不变。
- 验证 API 26 模拟器的队列顺序、点选、上一首、下一首、封面滑动、播放中导入、冷启动恢复、2× 大字短屏及平板窗口。真机和系统体验待验。

## 上轮 · 首页、真实导入与续听

- 首页改为「收听」与「最近」。空库提供系统文件选择入口。导入后封面、标题和作者来自本机数据库。有播放记录才显示续听卡。
- 续听卡的封面与标题打开播放器，右侧按钮用于播放或暂停。准备时显示加载状态。最近加入横滑限八项，「查看全部」进入可滚动的完整列表。
- 全屏播放转场与浏览布局分开测量，避免打开播放器时重算退出页面的列表视口。系统返回先回原列表，再回首页概览。系统关闭动画后直接切换。
- 首页使用「静听」定稿图标。启动图标资源来自项目自有素材。
- 全屏播放的错误提示避开系统导航区。播放事件和进度读取校验当前音频 ID。上一条自然播完并前进到下一条时，重新点播上一条会从头开始。

### 验证结果

| 检查 | 本轮结果 |
|---|---|
| 单测、Lint 与构建 | `testDebugUnitTest` 四项通过，`lintDebug` 0 个错误、14 个警告，`assembleDebug` 通过。核对了验收机安装包与最终 APK 的 SHA-256。 |
| 空库和系统导入 | 独立 API 26 模拟器从空库通过系统选择器多选四段合成 MP3。四个应用私有副本按源文件 SHA-256 对照，列表显示内嵌封面与标题。 |
| 播放与续听 | 点封面播放，实测暂停位置保持，点卡片打开仍为暂停，点独立播放按钮从断点继续。拖动到约 1 分 40 秒，队列切换后选回同条恢复该位置。强制结束并重开，首页保留当前条目和断点，点播放继续。 |
| 交互与布局 | 手机检查横滑封面、「查看全部」、搜索聚焦及清除和系统返回。360 dp、2× 字号和关闭动画模式检查首页、列表、播放器控制与返回，默认动画另复验滚动位置。平板窗口 800 dp 竖屏、1,200 dp 横屏观察首页和旋转，横屏检查队列打开及返回。 |
| 播放失败与自动切歌 | 旧曲处于暂停或播放时分别点选一段文件缺失的测试音频。全屏提示完整显示在三键导航栏上方，新曲显示 00:00，数据库没有写入该曲进度。恢复测试文件后，切回旧曲保留断点。旧曲自然播完后自动播放下一条，重新点选旧曲从 00:00 开始。 |
| 覆盖安装 | 在独立 API 26 模拟器上用同签名、同版本号的两份不同 Debug APK 覆盖安装。在安装前、新包首次启动前、首次启动后三个时点核对四段音频与四张封面的 SHA-256，以及四条资料库记录和 SQLite 完整性。断点在三个时点均为 98,162 ms，点播放后从约 98 秒继续。 |
| 待验 | API 36 手势导航（本地镜像安装未完成）、红米 K60、小米平板 8 Pro、TalkBack、息屏长播、蓝牙与通知动作、正式签名升级，以及 iOS 和原生 WebDAV 的真实 NAS 测试。 |

早期的一次 API 26 覆盖安装后，数据库仍在，私有音频与封面目录丢失。安装器日志中的旧代码缓存 inode 当时与应用 `files` 目录的 inode 相同。之后的同包覆盖和不同 Debug 构建覆盖复验均保留了媒体数据，正式签名包仍需独立验证升级。

## 参考来源

GitHub 仓库搜索用 `android music player language:Kotlin` 和 `android music player compose language:Kotlin`，按 Stars 降序筛选，再按本机资料库与播放流程的相关性选择。下列星数为 2026-11-29 的检索快照。维护判断依据分支提交或项目声明，不用仓库更新时间代替。EarHaven 的界面代码、品牌和封面独立实现。

| 项目 | Stars、许可证与维护 | 核对路径和适用点 |
|---|---|---|
| [OuterTune](https://github.com/OuterTune/OuterTune) | 5,467，GPL-3.0。README 声明停止活跃开发。 | [截图](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/README.md#screenshots) · [首页](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/app/src/main/java/com/dd3boh/outertune/ui/screens/HomeScreen.kt#L130) · [迷你条](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/app/src/main/java/com/dd3boh/outertune/ui/player/MiniPlayer.kt#L76)。用于对照内容、迷你条和播放器的层级。 |
| [Retro Music Player](https://github.com/RetroMusicPlayer/RetroMusicPlayer) | 5,427，GPL-3.0。`dev` 分支头提交日期为 2026-11-20。 | [截图](https://github.com/RetroMusicPlayer/RetroMusicPlayer/tree/dev/fastlane/metadata/android/en-US/images/phoneScreenshots) · [首页](https://github.com/RetroMusicPlayer/RetroMusicPlayer/blob/dev/app/src/main/java/code/name/monkey/retromusic/fragments/home/HomeFragment.kt) · [迷你条](https://github.com/RetroMusicPlayer/RetroMusicPlayer/blob/dev/app/src/main/java/code/name/monkey/retromusic/fragments/other/MiniPlayerFragment.kt)。本轮采用真实内容先行、封面与标题分层的组织。 |
| [APlayer](https://github.com/rRemix/APlayer) | 1,877，GPL-3.0。`compose` 分支头提交日期为 2026-11-27。 | [截图](https://github.com/rRemix/APlayer/tree/compose/screenshoots) · [最近加入](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/app/src/main/java/remix/myplayer/ui/screen/LastAddedScreen.kt#L108) · [底栏](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/app/src/main/java/remix/myplayer/ui/widget/app/BottomBar.kt#L106)。本轮采用密度适中的最近列表、封面配标题和按曲目 ID 保留列表身份。 |
| [Symphony](https://github.com/zyrouge/symphony) | 1,724，AGPL-3.0。`main` 分支头为 2025-06-14。 | [截图](https://github.com/zyrouge/symphony/blob/dd04b872b8b4e6dd56172c053a5776c4d56ad080/media/screenshots.png) · [队列](https://github.com/zyrouge/symphony/blob/dd04b872b8b4e6dd56172c053a5776c4d56ad080/app/src/main/java/io/github/zyrouge/symphony/ui/view/Queue.kt#L54)。作为下一轮定位当前项的参考。 |
| [MusicApp-KMP](https://github.com/SEAbdulbasit/MusicApp-KMP) | 1,213，MIT。主分支在 2026 年 9 月有提交，定位为样例。 | [预览与源码](https://github.com/SEAbdulbasit/MusicApp-KMP/blob/3048f024f6670bc05a509772dd9461a6c189ce37/shared/src/commonMain/kotlin/musicapp/playerview/PlayerView.kt#L164)。核对紧凑播放条及方封面与外容器的圆角比例。 |

网易云音乐用于对照音频浏览入口、底栏与封面标题的层级。Apple Music 的官方队列流程用于对照从底部播放器打开全屏、再打开后续播放列表的路径。 [网易云音乐 App Store](https://apps.apple.com/cn/app/id590338362) · [Apple Music iPhone 队列指南](https://support.apple.com/en-mt/guide/iphone/ipha4521ef7d/ios)

### 队列交互的源码对照

- OuterTune 的 `lite` 分支头为 2026-10-12 的 README 更新。展开队列在实际列表中显示当前项，点选按索引切换。本轮沿用这两项交互，并用项目自身的圆角、封面和强调色实现。 [展开队列截图](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/assets/gallery/queue_expanded.png) · [队列点选](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/app/src/main/java/com/dd3boh/outertune/ui/player/Queue.kt#L810-L830)
- APlayer 对照保存条目顺序和恢复当前音频的路径。Symphony 对照队列首次展开时按当前索引定位。 [APlayer 保存与恢复](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/app/src/main/java/remix/myplayer/service/PlayQueueStore.kt#L23-L62) · [Symphony 队列定位](https://github.com/zyrouge/symphony/blob/dd04b872b8b4e6dd56172c053a5776c4d56ad080/app/src/main/java/io/github/zyrouge/symphony/ui/view/Queue.kt#L54-L61)
- Apple Music 用于对照底部播放条入口及「下一首播放」紧接当前项的操作。网易云音乐的官方商店图用于对照封面、标题和其他信息的层级。 [Apple Music 队列指南](https://support.apple.com/en-us/109336) · [网易云音乐 App Store](https://apps.apple.com/cn/app/id590338362)

### 导入交互的源码对照

使用 2026-11-29 的 GitHub Stars 快照，按 Stars 降序列出。维护日期取对应分支头提交，按 UTC 记。

| 项目 | Stars、许可证与维护 | 源码、截图与设计借鉴 |
|---|---|---|
| OuterTune | 5,467，GPL-3.0。`lite` 分支在 2026-10-12 更新 README，项目声明停止活跃开发。 | M3U 导入显示成功和失败的条目，并允许再次选择文件。耳畔把这套反馈用于本机音频，展示成功、重复、失败计数与逐项状态。有失败时可重新打开系统文件选择器。 [导入源码](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/app/src/main/java/com/dd3boh/outertune/ui/dialog/ImportM3uDialog.kt#L159-L252) · [资料库截图](https://github.com/OuterTune/OuterTune/blob/1b91406d758a95271e53c44ddfd9ce88b50a904e/assets/gallery/library_songs.png) |
| Auxio | 4,529，GPL-3.0。`dev` 分支在 2026-11-15 更新依赖。 | 元数据提取区分没有元数据、非音频和文件提供方失败。耳畔逐项提示无权限、读取失败或音频无法识别，能读取音轨但缺少标题时使用文件名。 [识别源码](https://github.com/OxygenCobalt/Auxio/blob/9e18f5fe660a76e0df91194a2b1bf7bba1952aee/musikr/src/main/java/org/oxycblt/musikr/metadata/MetadataExtractor.kt#L37-L54) · [曲库截图](https://github.com/OxygenCobalt/Auxio/blob/9e18f5fe660a76e0df91194a2b1bf7bba1952aee/fastlane/metadata/android/en-US/images/phoneScreenshots/shot1.png) |
| Gramophone | 2,417，GPL-3.0。`beta` 分支在 2026-11-18 更新翻译。 | 扫描器按文件回调汇总进度，曲库行先显示标题再给辅助信息。耳畔在批量导入期间显示处理状态，结束后用紧凑的两行列表展示文件名和结果。 [扫描源码](https://github.com/FoedusProgramme/Gramophone/blob/f8eb02d9f92e98c4876dbfed7519948752765cd3/app/src/main/java/org/akanework/gramophone/logic/utils/SdScanner.kt#L102-L126) · [曲库截图](https://github.com/FoedusProgramme/Gramophone/blob/f8eb02d9f92e98c4876dbfed7519948752765cd3/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_1.jpg) |
| APlayer | 1,877，GPL-3.0。`compose` 分支在 2026-11-27 提交修复。 | 资料库查询遇到系统字段兼容问题时缩小查询范围并重试。耳畔提供单独的「刷新资料库」操作，恢复列表时保留本批导入结果。 [查询源码](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/app/src/main/java/remix/myplayer/repo/MediaStoreLibrary.kt#L102-L137) · [首页截图](https://github.com/rRemix/APlayer/blob/85a64606abdffc7d9ad140b9d3aa5ea7dea1d719/screenshoots/1-home.png) |

Apple Music 桌面端提供本地文件或文件夹入库入口。网易云音乐官方商店图用于对照音频内容的呈现和入口层级。 [Apple Music Windows 导入指南](https://support.apple.com/guide/music-windows/import-items-already-on-your-computer-mus3081/windows) · [网易云音乐 App Store](https://apps.apple.com/cn/app/id590338362)
