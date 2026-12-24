# Issue #86 覆盖安装后启动超时与无响应排查

2026-12-12 · 分支 `wenqa1/fix-86-startup` · 关联 #86（Part of #86，不关闭议题）

## 环境与产物

| 项目 | 值 |
|---|---|
| 构建 | `:app:assembleDebug -PtargetAbis=x86_64`（debug，`com.pcxx.earhaven.lastwave`） |
| APK SHA-256 | `b95fded8bdf577f99a00f1d27b73baa64005dd446b953575879d7dfc4dff2a59` |
| 测量设备 | MuMu 模拟器 `emulator-5568`，Android 15 / API 35，型号 `V2344A`，x86_64，900×1600，240 dpi |
| 主机负载 | 每轮开始前记录，本轮为 40%–66% |
| ADB | 37.0.3 |

早期探测还使用过同一 MuMu 的另一个实例 `127.0.0.1:16448`（同为 Android 15 / API 35）；最终 8 轮在该实例断开后改在 `emulator-5568` 上完成。两轮数据量级一致。

### Android 36 环境状态（阻塞证据）

议题要求在 Android 36 模拟器上复验。本机当前没有 Android 36 系统镜像，且任务要求不下载或安装新的 SDK 包：

- `emulator -list-avds`：只有 `earhaven-api34`（`system-images/android-34/google_apis/x86_64`，API 34）
- `sdk/system-images`：只有 `android-34`；`sdk/platforms`：只有 `android-37.0`（编译平台，不是可启动镜像）
- adb 可连的 MuMu 实例（`127.0.0.1:16448`、`127.0.0.1:16608`、`emulator-5558`、`emulator-5568`）均为 Android 15 / API 35

因此本轮在 API 35 上完成覆盖安装与冷启动测量，结果**不能替代** API 36 结论；API 36 复验仍待有镜像的环境。设备探测原文见 [device-probe.txt](device-probe.txt)。

## 打点设计

全部打点集中在 `StartupTrail`，日志 tag 统一为 `EarHavenStartup`，可用
`adb logcat -s EarHavenStartup` 过滤；同时保留原有 `lastwave_startup_trail.log` 启动面包屑（保留最近 10 次启动），供诊断导出读取。

| 打点 | 位置 | 含义 |
|---|---|---|
| `launch` | `Application.attachBaseContext` 第一行 | 进程已存活 `processAgeMs`（来自 `Process.getStartElapsedRealtime()`） |
| `app.init.diagnostics` | `attachBaseContext` | 诊断文件日志安装 |
| `app.attach` | `attachBaseContext` 末尾 | 进程启动 → Application 附加完成 |
| `app.onCreate.start` / `app.onCreate.end` | `Application.onCreate` | 应用级初始化；期间含 `app.init.canvasCache`（Media3 缓存 SQLite 索引） |
| `prewarm.extractor` / `prewarm.innerTube` | `onCreate` 的 IO 协程 | 后台预热；与首帧并行，用于观察资源竞争 |
| `activity.onCreate.start` | `MainShellActivity.onCreate` 入口 | Activity 创建开始 |
| `activity.content.set` | `setContent` 返回 | 组合注册完成 |
| `activity.firstFrame` + `coldStart.complete` | 首个 `onPreDraw` | 首帧；`coldStart.complete` 输出进程启动以来的总耗时 |
| `session.restore` | `MusicPlayer.init` | 播放会话恢复（含 FnMusic 加密队列读取、JSON 解码、队列/本地视频文件校验） |
| `library.init` | `LocalMusicLibrary.init` | 本地音乐库构造（SharedPreferences 读取、扫描判定） |
| `library.scan` / `library.scan.result` | `launchImport` 的 IO 协程 | 本地扫描耗时与增删改计数 |
| `library.mirrorRestore` | `PlaylistRepository.startupSync` | 公共歌单镜像恢复 |
| `artwork.prewarm` | `ArtworkRepository.init` | 封面 Room 缓存预热 |
| `artwork.imageLoader` | `newImageLoader` | Coil 图片加载器构建 |

实现要点：

- 所有耗时以进程启动为原点（`Process.getStartElapsedRealtime()`），而不是打点初始化时刻；日志格式统一为 `stage=<名称> deltaMs=<距上一打点> totalMs=<距进程启动>`。
- Trace：`startup:coldStart` 为跨 Application → 首帧的异步区间；`timed` 生成同线程 slice；`timedSuspend` 用 `beginAsyncSection`/`endAsyncSection` 覆盖跨挂起的 IO 区间。未开启 atrace/systrace 时这些调用为空操作。
- 开销：每次启动约 20 行 logcat；trail 文件仍沿用原有逐阶段小写入（新增约 6 行主线程小写入），无网络、无 WakeLock、无新增权限。
- 行为不变：没有修改任何业务分支；`newImageLoader` 仅从块体改为 `timed { ... }` 返回同一实例；首帧监听逻辑不变。
- `startup:coldStart` 只在首帧时结束；若进程在首帧前死亡，trail 文件中的最后一个 stage 即为死亡位置。

## 覆盖安装 + 冷启动多轮结果

每轮流程：`adb install -r -d` 覆盖安装 → 清空 logcat → `am start -S -W -n com.pcxx.earhaven.lastwave/com.lastwave.app.MainShellActivity`（`-S` 先强制停止）→ 等待 8 秒后抓取 logcat。测量前预先授予 `POST_NOTIFICATIONS`，避免系统权限弹窗抢占“首个显示 Activity”；第 7、8 轮验证过未授权时弹窗会污染 `am start -W` 的 TotalTime。

| 轮次 | 类型 | 主机负载 | 安装 ms | am start TotalTime ms | 应用首帧 ms | 进程启动次数 | ANR/崩溃 |
|---|---|---|---|---|---|---|---|
| 1 | 覆盖安装 | 49% | 2086 | 2495 | 1944 | 1 | 无 |
| 2 | 覆盖安装 | 62% | 1659 | 3066 | 2599 | 1 | 无 |
| 3 | 覆盖安装 | 60% | 1715 | 2185 | 1800 | 1 | 无 |
| 4 | 覆盖安装 | 66% | 1731 | 2660 | 2180 | 1 | 无 |
| 5 | 覆盖安装 | 55% | 1582 | 2031 | 1672 | 1 | 无 |
| 6 | 冷启动 | 40% | — | 2260 | 1886 | 1 | 无 |
| 7 | 冷启动 | 58% | — | 2120 | 1766 | 1 | 无 |
| 8 | 冷启动 | 66% | — | 2554 | 2162 | 1 | 无 |

完整机器可读数据见 [rounds.csv](rounds.csv)。

结论：

- 8/8 轮均为 `LaunchState: COLD`，每轮只启动一个应用进程；`am start -W` 的 TotalTime 为 2031–3066 ms，应用自身首帧为 1672–2599 ms。两者差值 354–551 ms，即系统在 `attachBaseContext` 之前的进程创建/启动开销。
- 8/8 轮 logcat 均未出现 `am_anr`、`am_crash`、`FATAL EXCEPTION` 或 `ANR in`；没有出现 20 秒超时或“无响应”。最慢首帧 2.60 秒（负载 62%）。
- 早期在 `127.0.0.1:16448`、旧基线（21eb9c9）APK 上的 8 轮（5 轮覆盖安装 + 3 轮冷启动）在 69%–100% 负载下应用首帧为 2.05–3.77 秒，同样 0 ANR；与本次趋势一致，说明首帧主要随宿主/模拟器负载变化。
- 第 7、8 轮在未授予通知权限时，系统 `GrantPermissionsActivity` 会先于应用首帧显示，使 `am start -W` 的 TotalTime 变成权限页首帧（1368 ms），与应用侧数据不一致；排查 20 秒事件时应同时比对 `coldStart.complete` 与前台 Activity。

### 分段耗时（8 轮，HEAD 构建）

| 阶段 | 范围 | 中位数 | 说明 |
|---|---|---|---|
| 进程启动 → `attachBaseContext` | 440–691 ms | 540 ms | 应用代码前：进程 fork/ART/ContentProvider |
| `app.init.diagnostics` | 12–19 ms | 13 ms | 主线程文件日志安装 |
| `attach` → `onCreate.start` | 92–145 ms | 115 ms | Hilt Application 注入等 |
| `Application.onCreate` 主体 | < 2 ms | — | 其中 `canvasCache` 3–10 ms |
| `onCreate.start` → `content.set` | 223–311 ms | 255 ms | 启动意图处理、权限检查、`setContent` |
| `content.set` → 首帧 | 274–388 ms | 323 ms | 首次组合与绘制 |
| `session.restore` | 6–15 ms | 8 ms | 含 FnMusic 加密队列读取；当前队列较小 |
| `library.init` | 距上一打点 36–69 ms | — | 本地库构造 + Hilt 注入 |
| `library.scan` | 17–36 ms | 25 ms | 3–6 首已入库曲目，IO 线程 |
| `artwork.prewarm` | 30–101 ms | 64 ms | IO 线程，与首帧并行 |
| `library.mirrorRestore` | 1–4 ms | 2 ms | IO 线程 |
| `prewarm.extractor` | 12–74 ms | 23 ms | IO 线程 |
| `prewarm.innerTube` | 4731–5150 ms | 4861 ms | 首帧**之后**的后台预热（结束于 5358–6005 ms） |
| `artwork.imageLoader` | 2–13 ms | 4 ms | 首次构建发生在 5040–7105 ms，未进入启动关键路径 |

代表性日志（第 1 轮，节选）：

```
I/EarHavenStartup: launch pid=18263 processAgeMs=532
I/EarHavenStartup: stage=app.attach deltaMs=2 totalMs=579
I/EarHavenStartup: stage=app.onCreate.start deltaMs=138 totalMs=717
I/EarHavenStartup: stage=artwork.prewarm.start deltaMs=26 totalMs=802
I/EarHavenStartup: stage=activity.onCreate.start deltaMs=70 totalMs=872
I/EarHavenStartup: stage=artwork.prewarm durationMs=90 totalMs=892
I/EarHavenStartup: stage=activity.content.set deltaMs=256 totalMs=1148
I/EarHavenStartup: stage=session.restore durationMs=8 totalMs=1532
I/EarHavenStartup: stage=library.scan.start deltaMs=1 totalMs=1595
I/EarHavenStartup: stage=library.scan durationMs=30 totalMs=1625
I/EarHavenStartup: stage=library.scan.result deltaMs=0 totalMs=1625 added=0 updated=0 unchanged=3 removed=0 failed=0 unsupported=0 unreachable=0
I/EarHavenStartup: stage=activity.firstFrame deltaMs=318 totalMs=1943
I/EarHavenStartup: stage=coldStart.complete totalMs=1944
```

## 主线程阻塞静态分析

按启动顺序核对同步主线程工作，并用上述测量给出上界：

1. `Diagnostics.install`（`attachBaseContext`）：文件/线程初始化，实测 12–19 ms，未发现无界等待。
2. `Application.onCreate` 同步段：`app.init.canvasCache` 会打开 Media3 `SimpleCache` 的 SQLite 索引，实测 3–10 ms；其余为轻量注册。
3. `MainShellActivity.onCreate`：启动意图处理、权限请求、`setContent` 共 223–311 ms。
4. 首次组合：`PlayerViewModel` 内构造 `MusicPlayer`，其中 `restorePlaybackSession()` 在主线程同步读取 FnMusic 加密队列/SharedPreferences、解码 JSON 并校验本地视频文件，实测 6–15 ms（当前队列较小）；组合到首帧整体 274–388 ms。
5. 本地资料库：`LocalMusicLibrary.init` 读取 SharedPreferences 约 36–69 ms（含 Hilt 注入）；扫描在 IO 线程，17–36 ms（3–6 首）。
6. 封面：`ArtworkRepository` 预热在 IO 线程 30–101 ms；`newImageLoader` 里的 `runBlocking` 读取 DataStore 只会在首次图片请求时执行，实测首帧后 5–7 秒才发生，未阻塞本轮启动。
7. 后台预热：`innerTube` 预热持续约 4.7–5.2 秒（IO/主线程回调混合），发生在首帧之后；在低内存/高负载设备上可能与首帧争抢 CPU，是后续值得观察的竞争点。

未发现单点超过 500 ms 的应用主线程磁盘/数据库同步工作。当前样本的首帧时间主要随主机/模拟器负载变化，而不是某段应用初始化固定阻塞。议题中的 20 秒超时更接近模拟器/系统侧（覆盖安装后的 dexopt/IO 抖动、系统权限弹窗、宿主负载）叠加，而非应用内 ANR；本轮日志确实没有任何应用 ANR 记录。

## 建议的监控点

- 保留 `EarHavenStartup` 打点，线上/测试环境用 `adb logcat -s EarHavenStartup` 或诊断导出读取 trail。
- 关注阈值：`app.attach` > 2 s、`activity.content.set` > 1 s、`content.set → firstFrame` > 2 s、`session.restore` > 200 ms、`library.scan` > 2 s 时单独记录设备负载与磁盘状态。
- 复验 20 秒超时时，同时抓取 `am start -W`、`EarHavenStartup`、`am_anr`/`am_crash` 事件和 `dumpsys activity`；若 `am start` 的 TotalTime 与 `coldStart.complete` 差异很大，先检查是否有系统权限弹窗或其他前台 Activity 抢先显示。
- Android 36 镜像可用后，在相同流程下复跑本文件中的 8 轮，并与 API 35 数据对比。

## 检查结果

- `:app:testDebugUnitTest`：通过，1581 项，0 失败 / 0 错误 / 0 跳过（rebase 到最新 main 后重跑）。
  - 过程记录：一次全量运行因主机内存不足导致测试 JVM 崩溃（`hs_err` 显示 mmap 失败），并伴随 `DownloadedAudioStorageTest.failedPlaylistWriteRollsBackCoverChangeAndCanBeRetried` 一项失败；该用例隔离重跑通过、随后全量重跑 1581 项全部通过，判定为资源/顺序性抖动，并非本次改动引入（改动仅新增打点，未触及该用例路径）。
- `:app:lintDebug`：通过；SARIF 共 281 条 warning、0 条 error。改动文件无新增诊断；`MainActivity.kt` 的 3 条 `RestrictedApi` 位于 390/406 行，为既有代码。
- 变更仅新增启动打点与日志，不新增权限、不改变启动后的功能行为。
