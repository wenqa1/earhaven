# Issue #80 睡眠定时淡出复验记录

2026-12-12

## 环境

| 项目 | 值 |
|---|---|
| 分支 | `wenqa1/feat-80-sleep-fade` |
| 构建 | `:app:assembleDebug`（debug） |
| 模拟器 | MuMu 模拟器，Android 15，`zh-Hans-CN`，1440×3200 |
| ADB | `127.0.0.1:16385` |

说明：派发时给出的端口是 `16384`，但该 MuMu 实例在并行任务占用下重启后由 `MuMuManager` 分配到 `16385`；设备、系统与语言均与要求一致。

测试音轨为本地生成的 2 分钟测试音频（`fadetest2`），通过界面设置 1 分钟自定义睡眠定时。每次运行前用 `adb shell settings get system volume_music_speaker` 记录系统媒体音量。

## 复验结果

三种场景都能在 logcat 中看到 10 秒增益轨迹，并在归零后走原有暂停路径；系统媒体音量全程保持 99/100。

### 1. 前台

```
12-12 03:53:14.573 I/MusicPlayer( 8954): Sleep fade t-9s gain=0.977 casting=false
12-12 03:53:15.350 I/MusicPlayer( 8954): Sleep fade t-8s gain=0.899 casting=false
...
12-12 03:53:23.354 I/MusicPlayer( 8954): Sleep fade t-0s gain=0.098 casting=false
12-12 03:53:24.387 I/MusicPlayer( 8954): Sleep fade complete (gain=0) -> pause, casting=false
```

媒体会话状态随后变为 `PAUSED`，播放器按钮回到“播放”。

截图：[02-foreground-paused.jpg](02-foreground-paused.jpg)  
日志：[foreground-logcat.txt](foreground-logcat.txt)

### 2. 后台

按 HOME 让应用退到后台后等待定时结束：

```
12-12 03:58:57.745 I/MusicPlayer( 8954): Sleep fade t-9s gain=0.997 casting=false
...
12-12 03:59:07.743 I/MusicPlayer( 8954): Sleep fade complete (gain=0) -> pause, casting=false
```

截图：[03-background.jpg](03-background.jpg)  
日志：[background-logcat.txt](background-logcat.txt)

### 3. 锁屏

`adb shell input keyevent KEYCODE_SLEEP` 熄屏（`dumpsys power` 显示 `mWakefulness=Asleep`）后等待定时结束：

```
12-12 04:03:45.393 I/MusicPlayer( 8954): Sleep fade t-9s gain=0.988 casting=false
...
12-12 04:03:55.305 I/MusicPlayer( 8954): Sleep fade complete (gain=0) -> pause, casting=false
```

截图：[04-lockscreen.jpg](04-lockscreen.jpg)  
日志：[lockscreen-logcat.txt](lockscreen-logcat.txt)

### 4. 定时设置界面

通过“睡眠定时 → 自定义”设置 1 分钟，确认倒计时入口未改动：

截图：[01-timer-set.jpg](01-timer-set.jpg)

## 投屏与独占 USB

当前环境没有 Chromecast 接收端和 USB DAC，两项未做设备实测，行为由代码路径核对：

- **投屏**：Cast 播放不经过 `localPlaybackVolume`，淡出改为向接收端发送 `castVolume * gain` 的音量命令；到点后等待接收端回传 `PLAYER_STATE_PAUSED` 再恢复用户音量，避免远端暂停未生效时出现满音量；淡出期间断开投屏会在会话结束前恢复基准音量。
- **独占 USB**：`localPlaybackVolume` → `NativeProcessingAudioSink.setVolume()` → `ExclusiveUsbOutput` 的软件增益，淡出自动生效，暂停仍走原有 `pauseOnMain()`。
- **内录 / 直通**：sink 的 `lastVolume` 软件增益同样来自 `localPlaybackVolume`，淡出自动生效。

## 自动化检查

- `./gradlew :app:testDebugUnitTest`：1553 个测试通过（含 `SleepFadeTest` 11 个；最终代码已合并 main 的 #96 StopAfterTrack）。
- `./gradlew :app:lintDebug`：`BUILD SUCCESSFUL`；`.github/scripts/review/ci_checks.py lint` 校验 new fingerprints = 0、increased fingerprints = 0。
- GitHub Actions：`Native checks`、`Secret scan`、`EarHaven / review policy` 在对应 head 上运行，结果见 PR 检查页。
