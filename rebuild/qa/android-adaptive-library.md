# Android library playback preview

The adaptive pane uses available content width and height after Scaffold insets, not the device name. It opens alongside the Library at ≥840 dp wide and ≥520 dp tall, with font scale below 1.5. Short, narrow and large-text layouts stay single-pane. Phone playback remains immersive. A wide library can start tracks or playlists without leaving the list; Open player is a separate action, and neither resizing nor entering the pane acts on the playback model.

## Host versus native evidence

The pure decision tests cover exact thresholds, split, large font and invalid dimensions. They do not verify Compose positions or a tablet render. A normal native acceptance run must:

- Use exact branch APK and version/hash on a disposable emulator before any real device. Begin at normal app entry and import a synthetic audio fixture through the system picker, recording whether the actual picker was used.
- Cover narrow portrait, compact landscape, split, and a roomy tablet in Simplified Chinese and English, normal and largest practical font. Search in the library, play a visible item, then resize; retain query/filter and queue. Check no overlap with navigation or cut-off button bounds.
- In wide mode, play a row and verify current title changes in the pane without switching tabs; Open player then opens the normal full-screen playback view. Resize to single-pane and verify current media remains selected. Reopen player and return to library without refreshing the list.
- Record genuine emulator PNGs as emulator previews, not speaker, system-control or real tablet proof. If a simulator cannot run, report the missing lane; Debug/JVM/Lint do not replace it.

### 正常入口回归

API 35 隔离模拟器曾在正常启动即因 `No ActivityResultRegistryOwner` 退出（AndroidX 文件选择器在语言资源容器里找不到 Activity）。保留资源语言覆盖，但让上下文保留其原 Activity 作为底层。验收从系统启动，先确认 App 为前台，再从真实「添加音频」打开 DocumentsUI；另用跟随系统、英文与中文重复，不因换语言失去系统返回或文件选择。诊断照片不是预览，未通过不得交截图。

### 全屏播放

播放页应保留封面、顶部返回/更多和播放控制，不重复展示底部导航；系统返回与顶部按钮都回到原来曲库，搜索和正在播放的队列不重置。底部手势区域保留安全距离。Android 模拟器见从真实曲库点「打开播放器」后标签消失，再回原曲库三标签恢复；这不是出声或真机返回手势验收。
