# Issue #90 中文文案复验记录

2026-12-12

## 环境

| 项目 | 值 |
|---|---|
| 分支 | `wenqa1/fix-90-zh-strings` |
| 构建 | `:app:assembleDebug -PtargetAbis=x86_64`（debug，`com.pcxx.earhaven.lastwave`） |
| 模拟器 | MuMu 模拟器，Android 15，`zh-Hans-CN`，900×1600 |
| ADB | `127.0.0.1:16416` |

说明：原 QA 使用的 MuMu 实例（`127.0.0.1:16384`）正被多个并行 bot 任务同时占用，测试期间安装包被其他任务覆盖。为排除干扰，复验在同一个 MuMu 的独立克隆实例（`127.0.0.1:16416`，同样 Android 15 / zh-CN）上完成。

## 复验结果

### 1. 艺术家页排序

艺术家页显示 `歌曲（9）`，排序按钮为 `播放最多`；点开后菜单为：

- 播放最多
- 最近播放
- 我听过的歌曲

截图：[11-artist-sort.png](11-artist-sort.png)

同页其余文案已改为字符串资源：`单曲与 EP`、`全屏显示`、`显示照片`、`显示动态视频`、`艺术家动态`、`返回`。本次复验所用艺术家没有 Apple Motion 画布和单曲分区，因此这几项未出现在截图中，由资源表与代码引用核对（见下）。

### 2. 播放失败提示

以不可解析的 videoId 触发解析失败，播放器错误条显示：

> 此歌曲暂时无法播放。
> 再试一次

不再显示 `Unable to resolve a playable audio stream for <videoId>`。内部异常仍只写入日志，便于排查：

```
LastWaveResolver: [RESOLVE_FAILED] ... error=IOException message=Unable to resolve a playable audio stream for O1RAUOLTzBc
```

截图：[08-full-player.png](08-full-player.png)  
日志：[playback-error-logcat.txt](playback-error-logcat.txt)

### 3. 快捷操作面板 content-desc

`uiautomator dump` 读取到的无障碍描述：

```
android.view.View | 关闭工作表 | [0,0][900,600]
android.view.View | 拖动手柄 | [426,633][474,639]
```

截图：[quick-actions-sheet.png](quick-actions-sheet.png)  
无障碍树摘录：[quick-actions-a11y.txt](quick-actions-a11y.txt)

## 构建产物核对

`aapt2 dump resources app-debug.apk`：

```
string/close_sheet
  () "Close sheet"
  (zh-rCN) "关闭工作表"
string/m3c_bottom_sheet_drag_handle_description
  () "Drag handle"
  (zh-rCN) "拖动手柄"
string/art_sort_cd
  () "Sort songs"
  (zh) "排序歌曲"
string/art_singles_eps
  () "Singles & EPs"
  (zh) "单曲与 EP"
string/playback_track_unavailable
  () "This track can’t be played right now."
  (zh) "此歌曲暂时无法播放。"
```

`python .github/scripts/review/resource_checks.py`：通过（`values` 与 `values-zh` 键集合一致，无 locale 目录遮蔽）。
