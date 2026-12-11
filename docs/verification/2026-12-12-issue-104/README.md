# Issue #104 中文文案复验记录

2026-12-12

## 环境

| 项目 | 值 |
|---|---|
| 分支 | `wenqa1/fix-104-zh-strings` |
| 构建 | `:app:assembleDebug -PtargetAbis=x86_64`（debug，`com.pcxx.earhaven.lastwave`） |
| 模拟器 | MuMu 模拟器实例 1，Android 15，`zh-Hans-CN`，900×1600 |
| ADB | `127.0.0.1:16416` |

说明：`127.0.0.1:16384` 及 `127.0.0.1:16608` 正被并行任务使用。本次复验启动空闲克隆实例 1（`127.0.0.1:16416`，Android 15 / zh-CN），未影响其他实例。验证过程只安装 debug 包，未修改业务数据。

## 复验结果

### 1. 搜索页艺术家 Tab

搜索 `Taylor Swift` 并切到「艺术家」Tab，最高结果卡片徽标为 `最佳艺术家`，不再显示 `TOP ARTIST`。

截图：[01-search-top-artist.png](01-search-top-artist.png)

同组徽标（`最佳单曲`、`本地匹配`、`最佳播客`、`最佳专辑`、`最佳播放列表`、`用户`）、艺术家副标题回退值 `艺术家` 以及 `搜索“…”` 建议行也一并改为字符串资源。

无障碍树摘录（[search-top-artist-ui.xml](search-top-artist-ui.xml)）：

```
text="艺术家"
text="最佳艺术家"
text="Taylor Swift"
text="个人资料 • @TaylorSwift"
```

### 2. 曲风时间周期

进入「推荐 → 我的曲风」，时间周期下拉菜单显示：

- 过去 7 天
- 本月
- 过去 12 个月
- 全部时间

不再出现 `Past 7 Days` / `This Month` / `Last 12 Months` / `Overall`。

截图：[02-genres-periods.png](02-genres-periods.png)  
无障碍树摘录（[genres-periods-ui.xml](genres-periods-ui.xml)）：

```
text="过去 7 天"
text="本月"
text="过去 12 个月"
text="全部时间"
```

### 3. 艺术家页空态/错误态

播放一个艺术家名为 `ZZ Nonexistent Artist 104` 的本地测试音频，从全屏播放器点艺术家名进入艺术家页，空态显示：

> 暂时找不到“ZZ Nonexistent Artist 104”的可播放曲目。

不再向用户展示 `No playable tracks found for "…" right now.`。加载失败与艺术家名为空的异常文案同样改为资源（`art_error_load_named`、`art_error_empty_name`）。

截图：[03-artist-empty.png](03-artist-empty.png)  
无障碍树摘录（[artist-empty-ui.xml](artist-empty-ui.xml)）：

```
text="暂时找不到“ZZ Nonexistent Artist 104”的可播放曲目。"
text="再试一次"
```

### 4. AutoEQ 设备型号标签

设置 → 音频与播放 → 耳机校准 → 「按设备独立保存」显示：

> 为 手机扬声器 保存配置

不再显示 `Phone speaker`。有线耳机、蓝牙耳机、USB 音频设备的回退标签也改为资源；已保存的设备配置列表同样按设备键显示本地化名称。

截图：[04-autoeq-device-label.png](04-autoeq-device-label.png)  
无障碍树摘录（[autoeq-ui.xml](autoeq-ui.xml)）：

```
text="按设备独立保存"
text="为 手机扬声器 保存配置"
```

## 构建产物核对

`aapt2 dump resources app-debug.apk` 中的对应条目（完整输出见 [resource-dump.txt](resource-dump.txt)）：

```
string/search_top_artist
  () "TOP ARTIST"
  (zh) "最佳艺术家"
string/ge_period_7day
  () "Past 7 Days"
  (zh) "过去 7 天"
string/art_error_no_tracks
  () "No playable tracks found for “%1$s” right now."
  (zh) "暂时找不到“%1$s”的可播放曲目。"
string/autoeq_device_speaker
  () "Phone speaker"
  (zh) "手机扬声器"
```

`python .github/scripts/review/resource_checks.py`：通过（`values` 与 `values-zh` 键集合一致，无 locale 目录遮蔽）。

## 本地检查

以下命令均在本分支的 `native/android` 下执行并通过：

```sh
./gradlew :app:compileDebugKotlin
./gradlew :app:assembleDebug -PtargetAbis=x86_64
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
python .github/scripts/review/resource_checks.py
```

## 待复核项

- 本机未实测真实蓝牙/有线/USB 输出下的 AutoEQ 标签回退，代码路径已统一走 `autoeq_device_*` 资源。
