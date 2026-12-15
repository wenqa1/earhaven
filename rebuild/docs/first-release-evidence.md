# 静听 1.0 · 验收记录与复测模板

**NO-GO。** 2026-12-15，`6.3achonggou` 开发证据快照，不是发布证明。下表只对各行提交生效；[早期台账](verification-ledger.md)仍保留。首发语言验收以本页的五种选择加跟随系统为准，旧文档里的中英两种不能覆盖本轮范围。

## 已核对：按提交拆开记

| 提交 / 原始记录 | 观察到的结果 | 不能据此推断 |
| --- | --- | --- |
| [f22e2ac · Android](https://github.com/wenqa1/earhaven/actions/runs/49444393887) | API 35 模拟器经设置界面选过 3 风格、6 配色。浓度 0%、高光 100%，关玻璃冷启动再开启仍保留；重置为 60% / 45%，风格和配色不变。 | 全部组合都验过、真实光学折射或对比度达标。 |
| [1652357 · iOS](https://github.com/wenqa1/earhaven/actions/runs/49448713813) | iPhone 模拟器用启动参数显示三组原生设置页。 | 实际点选和冷启动持久化。 |
| [1f95a01 · Android](https://github.com/wenqa1/earhaven/actions/runs/49470225584/job/152288415810) | API 35 模拟器、系统选择器、合成 WAV。制品 `16845808596` 的 `03-explicit-full-player.png` 为 1280×900，界面树有 Pause、0:05。 | 真机有声、真实分屏或视频播放。 |
| [1f95a01 · iOS](https://github.com/wenqa1/earhaven/actions/runs/49470225584/job/152288416099) | 制品 `16846014358` 的 `earhaven-ios-queue.png` 为 1320×2868 暂停画面。另一个 `earhaven-ios-playing.png` 近乎全白，弃用。后续截图脚本断言失败，退出码 1。 | 不得将任务总绿灯记为截图流程通过。 |
| [836d667 · Android](https://github.com/wenqa1/earhaven/actions/runs/49473621639/job/152299780488) | 缺少 FFmpeg / ffprobe，生成视频样本前即阻断。 | 播放器通过或解码失败。 |
| [64acc8e · iOS](https://github.com/wenqa1/earhaven/actions/runs/49476841259/job/152310393886) | macOS 上 AVFoundation 验证私有副本、稳定 ID、解码一帧、拒绝改名为 MP4 的纯音频；未签名模拟器构建通过。 | iPhone 的视频画面连续变化、实际文件选择器、锁屏或音轨输出。 |
| [64acc8e · Android](https://github.com/wenqa1/earhaven/actions/runs/49476841259/job/152310393517) | 按日志所列测试类合计 135 项 JUnit 用例通过。API 35 模拟器启用视频检查，脚本通过：制品 `16850280888` 的 `VIDEO-PASS.txt` 确认系统选片后停在 0 秒，点击播放从 1 秒到 4 秒、青转橙。关闭后原音频停在 0:26，下一首仍在；无声片被拒，两份源文件摘要未变。 | 视频持久入库、物理耳机输出、锁屏或最近任务隐私。 |

上表两张 `1f95a01` 播放器 PNG 的 SHA-256（原文件，不是 ZIP），依次为：

- Android：`f547fbb82acff87b2ae1a48af8361400f2a5c29a19e1a52613057ab5ed19f777`
- iOS：`8e7b1b39b64bf11593d20063096d52a0c3e604cca04ed445b755acdb9658bc39`

## 复测起点：只用自制样本

在干净检出的 `rebuild/` 下，使用 Python 3.9+、带 libx264/libmp3lame/AAC 的 FFmpeg 和 ffprobe。检查通过后生成**同批**样本；将副本交给两端、保留基准和 SHA-256，重编码或更换工具链后重新编号。

```sh
set -eu
python3 -B qa/check.py
python3 -B -m unittest discover -s qa
work="$(mktemp -d)"
python3 -B qa/make_batch_fixtures.py "$work/batch" --capacity
python3 -B qa/make_player_fixtures.py "$work/player"
python3 -B ci/video_fixtures.py "$work"
```

- [批量 WAV](../qa/import-batch.md)：同名 3 秒和 9 秒；按实际来源分别取回样本比对，不能拿基准副本充数。[播放器](../qa/player.md)：有图 50 秒、31 秒和无图 17 秒；快速切换时不应串封面、位置或声音。
- [视频](../ci/video_fixtures.py)：`QA-Film.mp4` 48 秒，上半画面每 3 秒在青橙之间切换，左 440 Hz、右 880 Hz 交替；立体声耳机从低音量试听。`QA-Mute.mp4` 只有画面，另用纯音频改名、截断副本作反例。分别记录轨道检查、时间推进、可见画面和实际听感。

## 待验：每台设备、每个候选分别记录

**M2–M3 · 工程与内部验收。** 只认同提交的重构版构建、单测、Lint、打包后权限与原生检查。选跑步骤逐一查原始结果和制品，跳过不算通过。[开发包预检](../qa/release-candidate-evidence.md)只用于追踪 Debug / 模拟器制品。

| 用例 | 操作与判定（均为验收目标，不是已通过） |
| --- | --- |
| L · 语言与外观 | 简体中文、English (UK)、English (US)、日本語、한국어、跟随系统逐个切换并冷启动。核 Colour / Color、Favourites / Favorites、旧 English 仍为美式；更改系统语言仅跟随模式切换翻译。覆盖错误、复数、读屏、横竖屏、大字体、真分屏、亮暗色和关玻璃；播放中不丢队列和位置。 |
| F · 文件与存储 | 真正打开 SAF / 文件 App，测试取消、临时与长期授权、撤权后重选、离线提供方、同名异内容、复制时中断和存储不足。Android 95→96→97 不丢旧项；iOS 移走测试源后副本仍可用。确认移除前后原件摘要相同。 |
| V · 视频 | 先播音频并排一首，再选择 MP4。记录临时打开与持久入库的区别；不得擅自出声。点播、前后拖动、切横屏、退回、重启，各核当前项、画面、进度和原队列。异常输入须可恢复，无残缺条目。 |
| P · 路由与隐私 | 扬声器、有线、蓝牙分别验证切曲、暂停、来电、拔线和断连，不突然外放或自行恢复。检查锁屏控制、系统媒体、蓝牙标题及最近任务缩略图，私密标题、封面和画面不得外泄。分别实测定时、播完当前和队尾对循环的优先级、取消淡出、冷开恢复仍暂停。 |
| U · 升级与恢复 | [旧备份](portable-library-preview.md)分别试 v10/v11、v4 歌单镜像、缺失/重复指纹、未来版、超限与损坏；匿名预览不算写入恢复，取消或失败须无变更。另用同标识兼容签名的前后测试构建原位升级，核 ID、收藏、歌单、授权/副本、语言；新旧应用并存不算升级。 |
| N · 来源与扩展 | 合成响应不算连通。获准后以隔离只读测试源分测 [WebDAV](webdav-read-only.md) 与个人飞牛音乐，覆盖拒绝/恢复授权、离线、证书失败、换号不串库。按[扩展路线](plugin-extension-plan.md)分别记主题预览/撤销、系统文件提供方、授权网络保存、本地视频另存音轨；离线校验不算已开放安装，能播放不代表能提取。 |

**M4–M5 · 真机与候选。** Android API 29 / 35 / 37、红米 K60、小米平板 8 Pro 按实测系统登记；iOS 16.2、近期 iPhone、iPad 分开记。TalkBack / VoiceOver 实操；空库、96/97 和 5,000 首分开测，达不到容量记阻断。按[工程门槛](professional-release-plan.md)验锁屏 8 小时×3、切曲 1,000 次、延迟与稳定性，记样本数及失败，不以模拟器代替。

**逐例复制：** 日期 / 完整提交 / 构建号与包 SHA-256 或归档标识 / 设备与系统 / 语言和输出路由 / 用例与样本摘要 / 操作及预期 / 实际结果与分母 / 通过、失败、阻断或未测 / 脱敏证据 / 复测人及修正提交。不得附私有路径、曲目、账号、地址、凭据或签名材料。

**放行前：** 按[发布验收](release-gates.md)逐渠道复核升级、签名、依赖与许可、隐私、支持与更高构建号修复预案。缺关键证据、数据丢失、隐私泄露或意外外放均阻断；换包须复验。本记录不发起 PR、合并、签名或发布。
