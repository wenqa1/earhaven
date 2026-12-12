# Issue #85 首页平板 2 倍字号焦点超时复现与统计/下载页复验

2026-12-12

## 结论

- **未能复现应用侧的首页焦点超时。** 除安装首轮 2 次异常（未计入，见下）外，52 次启动/探针（46 次冷启动 + 6 次焦点探针；46 次冷启动中 30 次有原始输出；720 dp 与 1029 dp、系统 2.0 倍字号、简体中文）中，应用窗口获得输入焦点的时间为 1.95–3.65 秒（`dumpsys` 轮询窗口 8.0 秒），`mCurrentFocus` 均落到 `MainShellActivity`；没有应用 ANR、崩溃或窗口失焦记录，`StartupTrail` 首帧 1.14–1.36 秒（20 次）。
- **复现了同类的「界面读取 / 焦点」失败，根因在 UI 自动化工具链。** 冷启动后立即执行 `uiautomator dump`：720 dp 0/12 次失败；切换分辨率到 1544×1920 后 11/12 次失败；横屏 1920×1544 下 1/6 次失败；`uiautomator` 进程在退出时发生 SIGSEGV（`crash buffer` 中 7 次 `Cmdline: uiautomator`）。这不是应用窗口没有焦点，而是自动化在窗口就绪/分辨率变化期间读不到根节点。
- **代码侧排除 Compose 焦点、输入法和动画。** 当前首页（`FeedScreen`）没有 `FocusRequester`、文本输入框或输入法调用；应用内仅搜索页、建歌单和设置搜索会主动请求焦点并弹出输入法。首页的无限动画（正在播放脉冲、加载骨架）不参与窗口焦点。启动时序方面，`StartupTrail` 记录的 `app.attach → activity.firstFrame` 为 1.14–1.36 秒（20 次），与焦点到达时间一致，没有发现阻塞主线程的初始化。
- **原始「首页」实现已变更。** 2026-12-05 的首页/统计分别是 `FeedScreen` 与 `HomeScreen`；2026-12-08 的 `59fdd4b` 起统计 tab 改用 `ListeningStatsScreen`，`HomeScreen` 已无调用点。旧记录无法按原屏幕逐像素复现，本记录按当前 main 的首页、统计、下载页面复验。
- 本次**没有应用代码改动**。问题不在应用侧，不引入与 Issue 无关的界面修改。

## 环境

| 项目 | 值 |
|---|---|
| 分支 | `wenqa1/fix-85-tablet-focus`（自 `8bdb03d` 切出；证据构建于 `0c3cb0b`；PR 分支随后合并 main `60ed409`） |
| 构建 | `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug -PtargetAbis=x86_64 --no-daemon --max-workers=2`，debug，`com.pcxx.earhaven.lastwave`；构建提交 `0c3cb0b` |
| APK | `app-debug.apk`，SHA-256 `065e10b1b8378956fc0c10e680fa72a49733b3bc2513ce92cb91238aff69ef5c`；初测包 `8bdb03d` 的 SHA-256 为 `4cc386f0aa82c431e04515270a5130cd24d2349a735658d0c2ee74ace9ccea83` |
| 模拟器 | MuMu 模拟器实例 2，Android 15（API 35），`zh-Hans-CN`，物理 900×1600 |
| 平板宽度 | `wm size 1080x1920`（720 dp）/ `wm size 1544x1920`（1029 dp），`wm density 240`，竖屏 `user_rotation=0` |
| 字号 | `settings put system font_scale 2.0`（应用内按既有策略上限 1.3 倍渲染） |
| ADB | `127.0.0.1:16448` |

说明：派发要求中的 Android 36 模拟器在本机不可用——Android SDK 只安装了 platform/build-tools，没有 emulator 与 system-image，现有可用模拟器均为 MuMu Android 15。此前的 #90、#104 复验记录同样使用 MuMu Android 15。应用侧结论（焦点时序、无 ANR、首页无输入法/焦点代码）不依赖 API 36 特有行为；Android 36 与真机仍留待对应环境复验。

## 复现与定位

### 1. 应用窗口焦点时序

每次冷启动前 `am force-stop`，随后用 `am start -W` 启动并从 `dumpsys window` 轮询 `mCurrentFocus`。

| 批次 | 宽度 | 次数 | 首帧 `am TotalTime` | 窗口获得焦点 | 失焦/ANR |
|---|---|---|---|---|---|
| 初测（主目录 debug 包） | 720 dp | 8 | 1.69–2.44 s | 2.30–3.19 s | 0 |
| 初测（主目录 debug 包） | 1029 dp | 8 | 1.58–2.73 s | 2.18–3.26 s | 0 |
| 高负载复测（宿主同时跑多个 Gradle 构建与 3 个模拟器） | 720 dp | 6 | 1.82–3.02 s | 2.16–3.43 s | 0 |
| 焦点异常探针 | 720 dp | 6 | — | 1.95–2.86 s | 0 |
| 最终包 `4cc386f0…`（8bdb03d） | 720 dp | 6 | 2.38–2.86 s | 2.96–3.40 s | 0 |
| 最终包 `4cc386f0…`（8bdb03d） | 1029 dp | 6 | 1.72–2.87 s | 2.19–3.65 s | 0 |
| 最终包 `065e10b1…`（0c3cb0b） | 720 dp | 6 | 1.88–2.08 s | 2.42–2.67 s | 0 |
| 最终包 `065e10b1…`（0c3cb0b） | 1029 dp | 6 | 1.86–2.12 s | 2.33–2.61 s | 0 |

原始输出：

- [coldstart-720dp-2x.txt](evidence/coldstart-720dp-2x.txt)
- [coldstart-1029dp-2x.txt](evidence/coldstart-1029dp-2x.txt)
- [coldstart-final-720dp-2x.txt](evidence/coldstart-final-720dp-2x.txt)
- [coldstart-final-1029dp-2x.txt](evidence/coldstart-final-1029dp-2x.txt)
- [coldstart-highload-720dp-2x.txt](evidence/coldstart-highload-720dp-2x.txt)
- [focus-anomaly-probe.txt](evidence/focus-anomaly-probe.txt)
- 启动分段：[startup-trail-720dp.txt](evidence/startup-trail-720dp.txt)、[startup-trail-1029dp.txt](evidence/startup-trail-1029dp.txt)

表格中初测两行共 16 次为探索阶段，未保留原始输出；其余 30 次均有对应文件（高负载 6 次、两版最终包各 12 次）。

冷启动轮次中按 `ANR in|not responding|NO_INPUT_CHANNEL|Unknown focus|Dropping event because no targets|Timeout waiting for focus` 过滤 logcat，均无命中（上述文件没有 `log[N]` 行）。

安装首轮异常（共 2 次）：宿主同时运行 3 个模拟器和多个 Gradle 构建，第 1 次冷启动在 8.0 秒轮询窗口内未出现应用焦点，第 2 次约 52 秒才出现；该轮原始输出未落盘，这 2 次也未计入前述 46 次。此后 30 次有原始输出的冷启动（高负载 6 次、两版最终包各 12 次）均未再出现，与 Issue 中「复现一次、之后多轮未再复现」的描述一致。

### 2. UI 自动化读取失败（可复现的「焦点超时」来源）

冷启动后**立即**执行 `uiautomator dump`：

| 场景 | 次数 | `null root node` 失败 |
|---|---|---|
| 720 dp，启动后立即读取 | 12 | 0 |
| 1544×1920 切换后立即读取（分辨率/旋转变化期间） | 12 | 11 |
| 横屏 1920×1544 下重复读取 | 6 | 1 |

失败输出固定为：

```
ERROR: null root node returned by UiTestAutomationBridge.
```

同时 `logcat -b crash` 记录到 `uiautomator` 进程反复在退出线程 SIGSEGV：

```
Cmdline: uiautomator
pid: 21448, tid: 21448, name: Shutdown thread  >>> uiautomator <<<
signal 11 (SIGSEGV), code 1 (SEGV_MAPERR)
```

证据：[uiautomator-race-720dp-2x.txt](evidence/uiautomator-race-720dp-2x.txt)、[uiautomator-race-1029dp-2x.txt](evidence/uiautomator-race-1029dp-2x.txt)、[uiautomator-landscape-race-1029dp.txt](evidence/uiautomator-landscape-race-1029dp.txt)、[uiautomator-crash-landscape.txt](evidence/uiautomator-crash-landscape.txt)。

结论：QA 工具在应用窗口尚未就绪或模拟器分辨率/旋转刚变化时读取界面，会拿到 `null root` 或崩溃，表现为「焦点超时 / 界面读取超时」。这不是 `MainShellActivity` 没有输入焦点——同一时段 `dumpsys window` 的 `mCurrentFocus` 正常。

### 3. 代码侧排查

- `FeedScreen`（首页）与 `ListeningStatsScreen`（统计）没有 `FocusRequester`、`BasicTextField`/`OutlinedTextField` 或 `LocalSoftwareKeyboardController`；首页仅有无限脉冲和加载骨架动画。
- 应用内请求焦点/输入法的位置只有：搜索页 `LaunchedEffect { focusRequester.requestFocus(); keyboardController?.show() }`、建歌单弹窗、设置搜索。它们都不在首页启动路径上。
- 本地下载页的表单会请求输入法；实测 URL 输入框获得焦点后 `mInputShown=true`，`mCurrentFocus` 仍为 `MainShellActivity`，没有焦点丢失。
- `StartupTrail` 冷启动分段：`app.attach → app.onCreate.end → activity.content.set → activity.firstFrame`，首帧 1.14–1.36 秒（20 次）。

## 平板 2 倍字号走查

两档宽度均为系统 2.0 倍字号、简体中文、竖屏。截图与无障碍树：

| 页面 | 720 dp | 1029 dp | 结果 |
|---|---|---|---|
| 首页（推荐） | [截图](evidence/home-720dp-2x.png) · [树](evidence/home-720dp-a11y.xml) | [截图](evidence/home-1029dp-2x.png) · [树](evidence/home-1029dp-a11y.xml) | 顶部胶囊、问候语、快速访问、曲风、推荐卡片正常；长标题省略号；上下滚动正常 |
| 统计 | [截图](evidence/stats-720dp-2x.png) · [树](evidence/stats-720dp-a11y.xml) | [截图](evidence/stats-1029dp-2x.png) · [树](evidence/stats-1029dp-a11y.xml) | 标题、汇总卡、歌曲/艺人/最近记录排版正常，长标题换行；列表可滚动，底部最后一项完整可见；本机已有播放记录（47:43、3 首、2 位艺人），树与截图同一会话采集 |
| 下载 | [截图](evidence/downloads-720dp-2x.png) · [树](evidence/downloads-720dp-a11y.xml) | [截图](evidence/downloads-1029dp-2x.png) · [树](evidence/downloads-1029dp-a11y.xml) | 标题、汇总行（0 首 / 0 位艺人 / 0 MB）、直链入口完整 |
| 直链下载 | [截图](evidence/direct-downloads-720dp-2x.png) | [截图](evidence/direct-downloads-1029dp-2x.png) | 说明文字换行正常，两个输入框与按钮完整 |
| 直链下载 + 输入法 | [截图](evidence/direct-downloads-ime-720dp-2x.png) | [截图](evidence/direct-downloads-ime-1029dp-2x.png) | URL 输入框获焦，`mInputShown=true`、`mImeWindowVis=3`、存在 `InputMethod` 窗口；窗口焦点保持在应用。该 MuMu 实例的搜狗输入法未在截图中绘制出软键盘，故以焦点与 `mInputShown` 为判据 |

720 dp 冷启动 → 首页滚动 → 统计页的录屏保存在本机 `docs/verification/2026-12-12-issue-85/evidence/coldstart-walkthrough-720dp.mp4`（约 2.1 MB，21.9 s）。仓库 `.gitignore` 忽略 `*.mp4`，录屏未随 PR 入库；关键状态已由上方截图与无障碍树覆盖。

说明：本次使用的 MuMu 克隆实例当前已有本机播放记录（47:43、3 首、2 位艺人），统计页覆盖了带数据列表；更长列表沿用 `ListeningStatsComponents` 的既有实现，未在本次改动范围内。真机（红米 K60、小米平板 8 Pro）仍待验。

## 回归检查清单（可重复）

```bash
D=<device>
adb -s $D shell wm size 1080x1920      # 720 dp
adb -s $D shell wm density 240
adb -s $D shell settings put system accelerometer_rotation 0
adb -s $D shell settings put system user_rotation 0
adb -s $D shell settings put system font_scale 2.0
adb -s $D shell am force-stop com.pcxx.earhaven.lastwave
adb -s $D shell am start -W -n com.pcxx.earhaven.lastwave/com.lastwave.app.MainShellActivity
adb -s $D shell "dumpsys window | grep mCurrentFocus"   # 必须先看到 MainShellActivity
adb -s $D shell uiautomator dump /sdcard/d.xml          # 再做界面读取/截图
```

1. 首页：顶部胶囊、问候语、快速访问、曲风、推荐卡片；上下滚动到底；长标题不截断。
2. 统计：打开「统计」tab；空态或带数据列表；字号不裁切，底栏与迷你播放器不遮挡最后一项。
3. 下载：打开「下载」页；检查标题、汇总行和直链入口；进入「直链下载」，点 URL 输入框确认获焦、`mInputShown=true` 且窗口不失焦。
4. 任意一步失败时，先记录 `mCurrentFocus`；若为 `null` 或非应用窗口，等待 1–2 秒再读；`uiautomator` 返回 `null root node` 时重启 adb/模拟器后重试，不要直接判为应用焦点缺陷。

## 检查结果

- `:app:assembleDebug`：通过，APK SHA-256 见上。
- `:app:testDebugUnitTest`：1,581 项，0 失败、0 错误、0 跳过。
- `:app:lintDebug`：通过；报告保留 281 条既有错误级诊断（`RestrictedApi` 等），本次未改源码，无新增诊断。
- 测试与 lint 为本地执行；该纯文档 PR 在 CI 中跳过 Android 作业（`Android Kotlin / Compose` 显示 skipping），其余检查通过。
- 工作树除本目录外无改动；不涉及权限、数据库、播放或网络行为。
- 证据中的 `127.0.0.1:16448` 为本地 ADB 端口，`10.0.2.2` 为模拟器宿主别名，均不含凭据。

## 限制与后续

- 本机没有 Android 36 模拟器，复验使用 MuMu Android 15；Android 36 与真机需在有对应环境时补验。
- 证据构建于 `0c3cb0b`；之后 main 的 UI 变更（#119 直链下载视频入口、Md3 配色等）未纳入本次走查；首页、统计与主壳的焦点相关代码未变。
- 统计页覆盖了当前实例的带数据列表；如需覆盖更长列表，可在有更多播放记录的实例上重复上述清单。
- 建议 QA 自动化在冷启动和 `wm size` / 旋转变化后先等待 `mCurrentFocus`，并对 `uiautomator` 的 `null root node` 做重试；这能消除本次记录中唯一的「焦点超时」来源。
