# 静听 1.0 · 验收记录与复测模板

**NO-GO。** 2026-12-16，`6.3achonggou` 开发证据快照，不是发布证明。下表只对各行提交生效；[早期台账](verification-ledger.md)仍保留。首发语言验收以本页的六种选择加跟随系统为准，旧文档里的中英两种不能覆盖本轮范围。

## 最新检查：窄屏大字号与发布打包

- **iOS 设置的实时玻璃样片**：[c16cf7a8 · 原生验收](https://github.com/wenqa1/earhaven/actions/runs/49925501410/job/153875134873)，第 1 次运行，iPhone 16 Pro Max／iOS 18.5 模拟器／普通字号。保持同一主题配色，分别观察磨砂强度、固定磨砂单独改变边缘高光，以及关闭后变为实底；18 种组合和冷启动设置用例通过，清理临时模拟器。报告及四张原图分别见制品 `17058603037`、`17058687854`。不代表系统减弱透明度、增强对比、大字号、iOS 16/26 或真机实测。
- **Android 双倍字号的玻璃调节**：[1a6efb35 · 标准检查](https://github.com/wenqa1/earhaven/actions/runs/49928581522/job/153885798315)，第 1 次运行，API 35 模拟器／360 dp。与普通字号比较，装饰样片消失，开关、两条滑杆及重置均可操作；实拖至 0%／100%，关闭后冷启动保留，重置回 60%／45%。制品 `17061585089` 内有八张同次原图；没有覆盖系统高对比、六种语言或真机。
- **Android 设置的实时玻璃样片**：[4cfcfd9d · 标准检查](https://github.com/wenqa1/earhaven/actions/runs/49917277938)，第 1 次运行，API 35 模拟器／普通字号。拖动两条滑杆，玻璃开启时能够透见水波，关闭后样片为实底；关闭后冷启动保留，重新开启和重置分别回到对应样片。原图制品 `17053508307`；未对高光单独采样、未原生检查大字号或系统高对比省略样片，也不代表真机。
- **iOS 英语长标题阶段性结果**：[c53f3bd · 原生检查](https://github.com/wenqa1/earhaven/actions/runs/49914213733/job/153835697643)，第 1 次运行。iOS 18.5 模拟器的英语视频播放、暂停用例通过；后续应用／合成样本完整性校验未通过，未封存最大字号证据、繁中用例或原图（失败报告 `17054990597`）。不得记为视频标题验收、系统字号或 iOS 16 实测。
- **Android 沉浸播放器的湖景取景**：[68391fb4 · 标准检查](https://github.com/wenqa1/earhaven/actions/runs/49909980207)，第 1 次运行，API 35 模拟器。360 dp／双倍系统字号下，内置湖景的岸灯和倒影在两帧都可见；同一合成曲目保持暂停，标题、收藏、进度和播放等布局矩形不变，抽样文字与控件对比未降。双倍字号原图见制品 `17051307428`，`heading.png` SHA-256 `15f4d9be1fc1bc01e77f42b9fc73484a1302f881f6e15b44be5336b08e992e5f`；普通字号同场景湖景区域与旧原图逐 RGB 一致（制品 `17051179822`）。没有验真的内嵌封面或真机显示。
- **Android 日语／韩语空歌单首屏**：[7fe832cb · Android](https://github.com/wenqa1/earhaven/actions/runs/49902823518/job/153794346420)，第 1 次运行，API 35 模拟器 360 dp／2× 字号。两语「新建歌单」均完整显示在首屏，点击区高 80 px，底缘距迷你播放器顶缘 59 px；空表单的提交按钮不可用，取消后仍在原空歌单，合成曲目保持暂停，完整说明可滚动查看。六语三个筛选页共 18 张原图见制品 `17049940184`，已核 ZIP 与逐图 SHA-256；不代表真机、TalkBack 或保存歌单实测。
- **Android 曲库六语**：[9d55b401 · 第 2 次运行](https://github.com/wenqa1/earhaven/actions/runs/49858468097/attempts/2)，制品 `17033140778`。API 35 模拟器、360dp 宽、两倍系统字号，使用两首合成 WAV。通过应用设置逐一选用简中、繁中、英式英语、美式英语、日语、韩语；每语实际点击「全部 → 收藏 → 播放清单 → 全部」，筛选唯一选中、对应内容切换、触控区域不小于 48dp，最后恢复跟随系统。日语和韩语的筛选自然排两行，其余为一行。没有覆盖真机读屏、右到左语言和任意媒体库状态。
- **Android 日语底栏**：[836da681 · 第 1 次运行](https://github.com/wenqa1/earhaven/actions/runs/49872442171)，制品 `17036780216`，ZIP SHA-256 `50fbb4b740cda31e92e61d74c47d283367d1e9328d73e9d905a8f70b094a04ef`。同样条件下六语筛选仍通过。人工核对同一原图的日语底栏，「ライブラリ」由两行变为单行，仍是同一字号及完整名称。原始 `ja-all.png` SHA-256 `9e5ef9c72aabc61a3b1dae5c800f86298f8eb574cbcb868a9b40ae6cbf655780`。这不代表已测试所有字体或真机触控。
- **Android 未签名发布构建**：[23b700e · 发布预检](https://github.com/wenqa1/earhaven/actions/runs/49838916017)，只核对了制品 `17020780788` 中的 `unsigned-release.json`。构建报告显示 APK 未签名、关闭调试与备份、权限保持离线，最低 API 29、目标 API 37；没有下载或安装 APK，也未验签名与上架。安卓、iOS 同提交常规构建另通过。
- **iOS 长视频标题**：[2ed716f · 常规构建](https://github.com/wenqa1/earhaven/actions/runs/49832970148) 通过。改动允许非全屏视频的长标题在辅助大字号下继续换行，待用英文和繁中合成视频实测标题末尾、按钮与暂停位置。同一功能不能用旧提交截图或编译通过替代。iOS 16.0 的[系统列表预检](https://github.com/wenqa1/earhaven/actions/runs/49825621721)在查询阶段超时，没有安装、启动系统或运行静听。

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

## 新增证据：语言、播放页、视频与内置扩展

下列 ZIP 均按对应提交与运行 ID 下载、比对 GitHub 的 SHA-256，并读取包内通过／失败标记。状态标记和原始 PNG 只证明实际覆盖的步骤；制品可能到期，不以截图替代复测。

| 范围 / 精确依据 | 已证实 | 仍未证实 |
| --- | --- | --- |
| **Android 六语** · [5a138b55 / API 35](https://github.com/wenqa1/earhaven/actions/runs/49491139422/job/152360372439) | 制品 `16855194804` 的 `LOCALE-PASS.txt` 和 `LOCALE-PLAYBACK-PASS.txt`：原生界面点选六种语言和跟随系统、各项冷打开、系统应用语言覆盖和 420dp / 2× 七项选择。六张设置截图可见正确选中项，繁体「設定」「霧面玻璃面板」与简体不同，英式 Colour 与美式 Color 不同。原曲界面时钟 7→45 秒，下一首不变。 | API 29、TalkBack、实际听音，以及候选包对旧系统语言偏好的迁移。 |
| **iOS 六语** · [5a138b55 / iOS 18.5](https://github.com/wenqa1/earhaven/actions/runs/49491139689/job/152357833567) | Xcode 16.4 暂存 Debug 探针，制品 `16855158589` 的 `stage.txt` 为 `pass`；读取原生菜单绑定、继承语言、英美资源、法语设备的美式文字回退、大字号及播放状态连续性；含六语 PNG（包括 `zh-Hant.png`）。后续 [e4df7a2 复跑](https://github.com/wenqa1/earhaven/actions/runs/49494655946/job/152369536632) 在模拟器枚举超时，只有 `select-ios-18-5-baseline` 标记，不覆盖新提交。 | 实际点击、逐种冷启动、VoiceOver、实际听音，或当前候选的全部外观及无障碍。 |
| **Android 三布局** · [780fb5fa / API 35](https://github.com/wenqa1/earhaven/actions/runs/49500557243/job/152389621380) | 制品 `16860441667` 的 `PLAYER-LAYOUT-PASS.txt` 和 `PASS.txt`：真点选应用三布局，实际 SAF 导入合成歌词、预览取消、只重置布局、两次冷开与队列先恢复不自播；手机 PNG 见沉浸封面、居中紧凑操作卡、居中歌词卡。MP4 暂停保持在 6 秒，返回音乐后曲目、队列、暂停时钟均保留，音量滑块 0.393→0.393，风格/配色保持。 | 设置内置扩展画廊的点击、真实分屏、音量输出路由、实声、真机，或 iOS 的布局操作。视频静帧不等于整套视频交互。 |
| **iOS 本地 MP4** · [2aa02c1 / iOS 18.5](https://github.com/wenqa1/earhaven/actions/runs/49498870459/job/152383898487) | 制品 `16859203344` 的 `stage.txt` 为 `pass`；原生模拟器的合成样本探针验证导入后不自播、拒绝无音轨样本、可见画面切换、拖动定位、扩大画面、仅听切换、保持曲目与队列、WAV 可用和样本字节保持。 | 实际点按、系统 Files、真实听音、输出路由、后台/最近任务隐私、真机，以及视频持久入库的全部路径。 |
| **iOS 播放布局当次未通过** · [1ac2bce / iOS 18.5](https://github.com/wenqa1/earhaven/actions/runs/49544729931/job/152542870735) | 编译、装包和启动已完成；首次沉浸截图后的确认未收到，原始阶段为 `fail-immersive:ack`，制品 `16881084352` 是诊断，不是三布局通过。此前 [2aa02c1](https://github.com/wenqa1/earhaven/actions/runs/49498870540/job/152383899100) 停在 `fail-compact:preference`。 | 待分别复验截图握手、当前界面动作、三布局、取消和冷重开保留；不能把一张图或普通构建当作全项通过。 |
| **普通构建、内置扩展与音量** · [780fb5fa 同提交双作业](https://github.com/wenqa1/earhaven/actions/runs/49500557243) | Android Debug / JUnit / Lint 均绿（内置布局草稿 4、应用音量 5、淡出 6 项通过）；离线目录原型 22 项通过。iOS [Xcode 26.6（17F113）](https://github.com/wenqa1/earhaven/actions/runs/49500557243/job/152389621920) 通过原生 Swift 音量边界、撤回、淡出、静音检查和未签名模拟器编译；构建确实包含 iOS 内置扩展画廊与音量控件。Android 画廊 `093885e`、iOS 画廊 `987d715` 和 iOS 音量 `62eedbe` 已被该提交包含。 | 这是编译、状态规则与资源覆盖，不是两端画廊的实际点按/原生截图，也不是 iOS 26 真机或真实音量路由。内置预览不是已上线市场，Python 参考验收不等于宿主实现生产签名、安装、联网下载或转码。 |

制品 ZIP 的 SHA-256（不是单张截图或应用包摘要）：

- `16855194804`：`73337efbb50a08d89899ec9f055d3233108e188252a056827ef20324d11382ee`
- `16855158589`：`9a87531b052841831461fbaef5f76017fab3c5904eca8fa821847a545f63f6ff`
- `16859203344`：`597a4e27eca40c1b3133e3fc063a32c580b091c7afeef7dd45ffb9834d784229`
- `16859629092`：`cf8cb0cb78a4db813c3fdf70f12d104ff1c4a4a59937358c836a19bab67180f2`
- `16860441667`：`208100c79f2ac8c6577eb02724ae88ed1f2f8449aa9c0041fa4095ba0c7f66f0`

**当前仍不放行。** 同一正式候选仍需在目标系统与真机复验布局偏好、内置扩展实际操作及同签名升级；还需完成读屏、分屏、实声/锁屏和耗电性能，真实授权的网络来源、媒体隐私（含最近任务和换号隔离）及签名/许可/渠道验收。列明未测和阻断，不用跨提交的绿灯推导已可发布。

## 新增证据：最低系统与声音控制

| 范围 / 精确依据 | 已证实 | 仍未证实 |
| --- | --- | --- |
| **iOS 最低 16.0** · [fe039202 / Xcode 26.6](https://github.com/wenqa1/earhaven/actions/runs/49510545368/job/152423842604) | 工程 Debug / Release 的 `IPHONEOS_DEPLOYMENT_TARGET` 都是 16.0，两个未签名模拟器包的 `MinimumOSVersion` 同为 16.0。 | 开机运行于 16.0、真机各路径、签名归档或商店资格。 |
| **主页玻璃、音量微调与 EQ** · [bce7cf2 / 标准双端检查](https://github.com/wenqa1/earhaven/actions/runs/49512913179) | 双端编译和检查成功。应用音量可每次增减 1 个百分点；其增益与睡眠淡出相乘，不写系统音量。Android 已接本地音频会话 EQ，iOS EQ 仍是测试目录的 PCM 参考。 | 这条普通检查不证明首页画面、最小音量能听见、真机 EQ、外放/蓝牙路线、或可将原声 PCM 与滤波输出混同。 |
| **Android 首页玻璃** · [3f3f981 / API 35](https://github.com/wenqa1/earhaven/actions/runs/49515784334/job/152441949266) | 制品 `16867391091` 标记 `HOME-GLASS-PASS.txt`：真实页面开关玻璃、保留按钮可点区域和当前标签语义；2× 字体下仍可到达两个入口。两张 540×1200 原图及像素对照达到脚本断言。 | 不是物理折射、TalkBack 语音、真机或 iOS 结果；测试未开文件或播放。 |
| **iOS 原生液态玻璃** · [6a568bc / iOS 26.5](https://github.com/wenqa1/earhaven/actions/runs/49520428129/job/152458176298) | 同一原生模拟器主页上确认三个快捷操作、系统底栏切换、默认原生玻璃和关闭后的不透明显示，两张 1320×2868 原始截图，制品 `16870315601` 的 `stage.txt` 通过。 | 不是直接触摸、真机或 VoiceOver 证据，也不证明 iOS 18.5 的颜色对比度已通过。 |
| **旧版 iOS 首页磨砂与底栏对比度** · [4d61827 / iOS 18.5](https://github.com/wenqa1/earhaven/actions/runs/49543000119/job/152536852161) | 制品 `16882181288` 的两张 1320×2868 PNG 与 `stage.txt` 已独立核对。实际未选中图标和文字在磨砂开启时为 7.21–7.24:1，关闭时为 8.45:1；素材、设置持久化、系统底栏切换均通过。ZIP SHA-256 `675ed83e77095a7fd6014ab63489f35b70061f25844705142d84d8b28b580925`。 | 这不是 iOS 26 原生液态玻璃、真机、直接点按或 VoiceOver。 |
| **Android 应用内音量** · [0195a07 / API 35](https://github.com/wenqa1/earhaven/actions/runs/49529709200/job/152490515596) | 在设置页通过原生触摸精确达到 0%/100%，逐百分点增减及边界禁用；测试音量 48% 在重进设置与应用冷开后保持，系统媒体音量索引和范围不变。制品 `16871739715` 中 `APP-VOLUME-PASS.txt`、界面记录和原始 PNG 一致。 | 未播放媒体，不代表实时增益、播放器浮层、听感或有线/蓝牙路线已经验证。 |
| **iOS 应用内音量** · [de84e41 / iOS 18.5](https://github.com/wenqa1/earhaven/actions/runs/49535966636/job/152512200387) | 制品 `16879730280` 中的 `stage.txt` 为通过。模拟器在已挂载的设置和暂停播放器编辑器中核对精确百分点及边界、取消还原、确认应用后的冷启动持久化、AVPlayer 实际增益属性和每次启动内系统 `outputVolume` 读数不变。ZIP SHA-256 `95f581a51f56332bc1b4d6b6c6998277f14e4ec5f623bbde2b4fdf5860ac4007`。 | 未播放媒体；脚本调用当前视图的操作，不是触摸、VoiceOver、真机听感或音频输出路线证据。 |
| **iOS EQ 离线采样** · [3f3f981 / Apple SDK](https://github.com/wenqa1/earhaven/actions/runs/49515784438/job/152441948898) | Xcode 26.6 / iOS Simulator SDK 26.5 对 16.0 部署目标类型检查成功；macOS 原生 AVAssetReader 的 12,000 帧、48 kHz 双声道合成样本中，tap 改变信号并与内核结果一致，测试未见右声道提前串音。 | 无 iPhone 或模拟器播放、声音路线、AirPlay、视频同步、实时性能；测试代码没有接入正式播放器。 |
| **iOS EQ 模拟器播放器内信号** · [4d61827 / iOS 18.5](https://github.com/wenqa1/earhaven/actions/runs/49543000306/job/152544277134) | 完整运行的制品 `16883245721` 仅含数值 `stage.txt`。同一个 `AVPlayerItem` 先暂停且无混音处理，明确播放后时钟推进至少 1 秒；48 kHz 合成 WAV 的每声道 128 帧内，左 `+0.125→+0.048953548`、右 `−0.0625→−0.024476774`，滤波尾音、参考误差与串音限制通过。暂停后只卸除本测试的处理。ZIP SHA-256 `6e126211727368e3a46cae6efcf8c0f03df734c319bae8f05f3f5ab0111f0e5b`。 | 独立 Debug 探针，不是正式 EQ、接收端录音、实际听感、旧版 iOS 兼容、耳机/蓝牙/AirPlay 切换或真机证据。 |

音效包声明只描述预设参数，不代表下载安装或实时执行。[动态处理参考](../plugins/audio-dynamics/README.md)的离线合成采样上限不等于 True Peak，也不能承诺耳机安全。

## 视觉重构复测：原生模拟器

本轮只覆盖重构分支；没有签名、合并或提交商店。以下证据按提交生效，模拟器截图和编译通过都不是发版批准。

| 提交及原始运行 | 已核验 | 仍不能据此推断 |
| --- | --- | --- |
| [2c8fc2f · Android API 35](https://github.com/wenqa1/earhaven/actions/runs/49561491162/job/152602136036) | 制品 `16891661547`：实际系统文件选择器一次选两份合成 WAV，首页不自动播放；显式播放后暂停，原生播放器在 3 秒位置保持不动。两张原图与样本摘要均复核。 | 真实音频输出、其他版本或物理设备。 |
| [0d9b6bd · Android API 35](https://github.com/wenqa1/earhaven/actions/runs/49565603141/job/152616839667) | 制品 `16893394466`：沉浸、紧凑、歌词优先三种布局，实际本地歌词、布局预览/取消/冷开/单项重置。应用音量保持 0.393，MP4 保持暂停在 6 秒，音频队列未变。 | 真实耳机、锁屏、读屏和分屏。 |
| [0d9b6bd · iPhone 模拟器](https://github.com/wenqa1/earhaven/actions/runs/49565602929/job/152616836678) | iOS 18.5 制品 `16895180479`：新版设置和 0% 音量编辑器原图，脚本核验 1% 端点、取消、应用、重启保存及系统音量未变。没有发起播放。 | 有声端到端播放、真机触控或最低系统交互。 |
| [68f6301 · Android API 35](https://github.com/wenqa1/earhaven/actions/runs/49568671934/job/152627849740) | 制品 `16893593167`：实际导入后等提示消失再拍，复核首页、显式播放、暂停及原始片段。Android 和 iOS 标准构建均过。 | 其他尺寸和外观组合的完整视觉验收。 |
| [68f6301 · iPad 模拟器](https://github.com/wenqa1/earhaven/actions/runs/49568671934/job/152627850287) | 制品 `16895029981`：2064×2752 简中双栏，当前项和下一首可见；同一浅色胶囊区域的选中字对比从旧图约 1.29:1 变为新图 8.48:1。无内嵌封面时使用新的夜景。 | 狭窄窗口、多任务、VoiceOver 或所有配色。 |
| [8f12326 · Android 10](https://github.com/wenqa1/earhaven/actions/runs/49572479854/job/152641469439) | API 29 洁净模拟器验证六种语言与跟随系统，冷启动后保留选择；英国英语和跟随系统另测 2 倍字体。制品 `16897805051` 记录判定，`16897800111` 含九张原图。 | 其他语言的 2 倍字体组合、实声、TalkBack 或真机。 |
| [ae70d66 · Android 未签名 Release](https://github.com/wenqa1/earhaven/actions/runs/49574611892/job/152649110981) | 制品 `16898016333` 核对 APK 为 0.1.0 (1)、最低 API 29、目标 API 37，生产包不可调试、无签名标记。包 SHA-256：`29da07fc57065633b2a027184d1988047e7ebd8d3a42100543cdafad2a7883bf`。 | 安装、真机运行、签名、商店或许可验收。 |
| [ae70d66 · iOS 未签名 Release 与媒体隐私](https://github.com/wenqa1/earhaven/actions/runs/49574611383/job/152649110628) | Debug/Release 模拟器包均为最低 16.0；制品 `16898104225` 记录模拟器媒体元数据在播放、暂停、暂停切曲及继续播放后仍通过隐私检查。 | iOS 16.0 真机运行、签名归档、播放听感、蓝牙或实际锁屏展示。 |
| [dd6d3be · Android 持久视频](https://github.com/wenqa1/earhaven/actions/runs/49579680265/job/152667309670) | 复核制品 `16902030604`：通过系统选择器入库，重开后保留收藏；从仅听切到画面、再切回，时钟连续且青橙画面按时间变化；暂停切换停在 23 秒，原音频停在 12 秒、下一首不变，无音轨样本被拒且原始文件摘要未变。 | 设备重启、撤销授权、后台、实际听感或物理设备；此处新视频测试图使用合成色块，不作 UI 交付。 |
| [b21c206 · Android 改版回归](https://github.com/wenqa1/earhaven/actions/runs/49588121007/job/152697620530) | 制品 `16903452912`：宽屏资料库放入当前封面，显示下一首；视频入库与重开、仅听/画面切换、23 秒暂停位、原队列、静音反例保持通过。 | 不是物理宽屏、多任务或耳机验收。 |
| [6ac9efa · Android 原生观影图](https://github.com/wenqa1/earhaven/actions/runs/49591479523/job/152709782488) | 制品 `16903939035`：系统选择器导入基于应用内《夜泊》合成的 12 秒本地影片，4 秒时原生画面与编码参考匹配，切回仅听保留暂停位置。原图 540×1200。 | 合成测试片，不计实拍视频、真实声路或真机。 |
| [6ac9efa · iPhone 首页和沉浸播放器](https://github.com/wenqa1/earhaven/actions/runs/49591479408/job/152709778100) | 制品 `16906046867`，两张 1320×2868 的 iOS 18.5 原图；真实合成 WAV 导入不自播，显式打开播放器、暂停后拖动位置并退出。三行长标题 OCR 完整；验收抽样文本对比 ≥4.5:1、控件像素 ≥3:1、触控几何 ≥44 pt。 | 英文、浅色、普通大号字体的模拟器条件，不外推至最大辅助字号、VoiceOver、声音或真机。 |
| [77135b6 · iOS Intel 持久视频复验未通过](https://github.com/wenqa1/earhaven/actions/runs/49593401386/job/152717085907) | 合成输入严格核验；原生画面通过暂停初态、青橙切换、扩大画面、仅听和返回画面。探针验证 WAV 已选中且推进再暂停，退出视频层后末张截图仍未满足旧像素规则。只有阶段制品 `16906268486`；最后的独立 FFmpeg 校验未运行。 | 不算本次全链路通过；未取得末张诊断原图，无法区分覆盖层、配色或其他差异。 |

- `6ac9efa` 只对应旧版 iPhone 首页和播放器；新版见下方 `f6ccff2`。[0d9 的 OCR 诊断](https://github.com/wenqa1/earhaven/actions/runs/49565603123/job/152616838121)记录了长标题最后一行边缘，诊断原图不算通过；`8f12326`增加真实内边距，不降低 OCR、对比度和触控判定。
- [Android 10 的 0d9 记录](https://github.com/wenqa1/earhaven/actions/runs/49565603046/job/152616837007)跑到了大字分支，在设置 2 倍字号后发现系统语言存储变化；没有完整的通过制品。`8f12326`只在洁净测试机安装应用前让系统稳定字号配置，不改语言偏好，安装后仍严格比较语言存储。
- [0fb70b8 的未签名 Android Release](https://github.com/wenqa1/earhaven/actions/runs/49551507782/job/152566742505)仅是重做前的打包预检；后续应用源文件变更，旧 APK 摘要不覆盖当前界面。iOS Debug 的部署目标读数也不能代替当前未签名 Release 包或实际的 iOS 16.0 设备。后续候选应核对是否与上表所验收提交的生产源文件一致，并重跑受影响的打包检查。

## 新版首页、资料库与外观：截至 `0e55547`

**NO-GO。** 以下五项只在对应模拟器和提交上通过。原图与制品逐一核对；不代替真机、实声、读屏或签名候选验收。本轮不发起 PR、不合并、不签名、不发布。

| 提交及原始运行 | 已核验 | 仍不能据此推断 |
| --- | --- | --- |
| [f6ccff2 · iOS 18.5 首页与播放器](https://github.com/wenqa1/earhaven/actions/runs/49650990600/job/152923413543) | 制品 `16931902436`：导入一份合成 WAV 后未自播；暂停时定位，退出回到首页。两张 1320×2868 原图的标题 OCR 完整，控件几何 ≥44 pt，文字与控件对比度抽样分别 ≥4.5:1、≥3:1。 | 仅美式英语、浅色、普通大号字体，不代表辅助字号或手指实测。 |
| [7720d75 · Android API 35 首页，第 2 次运行](https://github.com/wenqa1/earhaven/actions/runs/49646186318/job/152944384477) | 制品 `16934784455`：系统文件选择器一次导入两份合成 WAV，首页保持空闲。点击一次 132×56 dp 播放键，进入沉浸页暂停；截图与稍后回读均为 3 秒，原文件未改。 | 不代表首轮通过，也未测实际出声。 |
| [aacc2f3 · iOS 外观](https://github.com/wenqa1/earhaven/actions/runs/49668169232/job/152984794863) | 制品 `16941098829`：用启动参数分别呈现简中设置页的轻雾／松雾浅色、唱片室／琥珀深色、极简／石墨浅色。 | 三张原图只证实渲染，未点选或验证重启保存。 |
| [007e714 · Android API 35 资料库](https://github.com/wenqa1/earhaven/actions/runs/49673462117/job/153003468047) | 制品 `16942499776`：360×900 dp、1 倍字体下核对列表和“更多”中的标签入口；原生界面创建并分配标签，强制停止后重开仍保留，另一首未变。 | 不代表分屏或所有字号。 |
| [479d174 · Android API 35 首页大字](https://github.com/wenqa1/earhaven/actions/runs/49682971487/job/153036870457) | 制品 `16946363270`：360×800 dp、2 倍字体下，对照 [207dcac 旧图](https://github.com/wenqa1/earhaven/actions/runs/49678228383/job/153020227680)（`16943838870`），`imports.png` 中第二首的标题不再截断为“Tone under Ra…”，四行完整显示。实际收藏再取消，播放与导入目标可用且 ≥48 dp。 | 2 倍字号未点击播放或导入；此例不保证任意标题或语言。 |

**iOS 26.5 三项未通过。** 以下提交的 `rebuild/ios` 目录树与 `479d174` 相同（`ae335e8bdc795121dfc3d8372cad6b3e60af7951`），不能把测试改动计为应用修复。

- [3061bdd · 系统文件选择器取消](https://github.com/wenqa1/earhaven/actions/runs/49689297273/job/153058588076)：制品 `16948109927` 记录 `boot / TimeoutExpired`。尚未启动应用，未验证选取器取消或选择 JSON。
- [01c5da2 · 主题与玻璃操作](https://github.com/wenqa1/earhaven/actions/runs/49690679146/job/153063295296)：制品 `16952070783` 记录 `glass / CalledProcessError`。无法确定失败断言，不能认定全部组合已点选、重启后已保存或产品本身出错。
- [0e55547 · 视频返回音频](https://github.com/wenqa1/earhaven/actions/runs/49691073167/job/153065151325)：合成输入与应用编译完成，启动应用前 `simctl ui … appearance light` 等待 25 秒超时。制品 `16951357235` 只有阶段标记，[Linux 独立像素校验](https://github.com/wenqa1/earhaven/actions/runs/49691073167/job/153072851347)跳过，不能关闭旧版末帧问题。

本节原始 ZIP 的 SHA-256（含旧图和三份未通过记录，不是单张 PNG 的摘要）：

- `16931902436`：`6ba023acd8f4805b27dee3f51fe47354170d1cbd2e18ecae3feca8df4156dd83`
- `16934784455`：`be669495f3292ea9be5a5d4d187ffbb496feb0bd66450e33c5a5150d51c4edd4`
- `16941098829`：`1c2abebbfe7f9d5e9c16751efa657d8b85960314c106ef4deed80f4cf770f874`
- `16942499776`：`4b56ce6967eb3e82a3f8d5b0c42f1ed805a2b0559a965f6827d20e514e47848f`
- `16943838870`：`b420f221a24f28f20979dd5976dcf635899065db128fecff58b287fe10de5ea4`
- `16946363270`：`9f55d2c7630a0716cb5210ea89460cc72ec7b550c78f9f0c9f9df9dca908c433`
- `16948109927`：`792fbfec77eee01d75348d1049291158e19b9bd6063db995d5fc05ad1b3642bb`
- `16952070783`：`4d21d25d5cae66404212a632daa5f717764926f227f439812fee6fe788045eb5`
- `16951357235`：`865a0a00ce369a33d90f110baa1cbade04ff1296fca3ab011168ceb3b92c3ef1`

## 播放器、音量与最低系统：分项复核

**仍为 NO-GO。** 以下记录分别对应原提交和自制样本，不是同一候选包的整体验收。

| 提交及原始运行 | 已核验 | 仍不能据此推断 |
| --- | --- | --- |
| [01d8390 · Android API 35 沉浸播放器](https://github.com/wenqa1/earhaven/actions/runs/49707978587/job/153121225153) | 制品 `16958454385` 的 `editorial-02-immersive.png` 中，暂停在 4 秒，`Night Rain over Cedar Woods and an Open Window` 完整显示为两行，第一行止于 `Cedar`。 | 仅限 540×1200、160 dpi、1× 字号的这个标题；不代表大字、窄屏或所有语言均不截断。 |
| [7d028f6 · iOS 18.5 中文空播放器](https://github.com/wenqa1/earhaven/actions/runs/49713764205/job/153140379793) | 制品 `16961363919`：正常启动后实际点入「正在播放」。空库显示「从一段声音或视频开始」和导入入口；向隔离沙盒放入一份合成 WAV 后，未选曲时显示「从音乐库选一首歌」，点「音乐库」可返回列表。 | 两张图验证的是导航和空态。未点导入，未经过系统文件选择器，也未验收播放。 |
| [7997452 · Android API 35 应用音量与 EQ](https://github.com/wenqa1/earhaven/actions/runs/49714859684/job/153143996719) | 制品 `16962426302`：播放中应用音量按 `100% → 99% → 98% → 99%` 变化，冷启动后仍为 99%；各检查点系统媒体音量均为 5/15。四种非原声 EQ 预设在该模拟器上均显示不可用。 | 只验证音量控件、保存和 EQ 不可用时的处理；未证明实际输出增益、滤波效果或真机听感。 |
| [b846cc9 · iOS 16.0 最低版本](https://github.com/wenqa1/earhaven/actions/runs/49701939388/job/153101162625) | 构建日志分别确认 Debug 和 Release 开发用模拟器包的 `MinimumOSVersion=16.0`。 | 仅为打包元数据，非 iOS 16.0 运行、真机兼容或签名候选包证据。 |

**[9581854 · iOS 18.5 主题交互](https://github.com/wenqa1/earhaven/actions/runs/49720220476/job/153161728938) 当次未通过。** 模拟器已启动，制品 `16963931990` 只将失败定位至 `test-without-building / CalledProcessError`。无法确定具体用例、操作或断言，不能据此认定产品故障，也不能确认主题切换、玻璃调节或冷启动保存通过。

**[7380375 · iOS 空播放器小字复测](https://github.com/wenqa1/earhaven/actions/runs/49725809462/job/153179931608) 通过。** iPhone 16 Pro Max 模拟器（iOS 18.5、默认亮色、简体中文）的空库及有一首合成 WAV 但未选曲两态均完成原有点击检查。制品 `16967226708` 的两张原图中，品牌小字对比度由旧版 2.9935:1 提至 6.8574:1，「正在播放」选中标签由 4.3350:1 提至 8.5493:1，均达到 4.5:1。同提交的[标准构建](https://github.com/wenqa1/earhaven/actions/runs/49725809519)两项任务均通过。此结果不覆盖暗色、大字体、VoiceOver 或系统文件导入。

本节五份原始 ZIP 的 SHA-256（含未通过的主题阶段记录，不是 PNG 或应用包的摘要）：

- `16958454385`：`2e74dd3a088f7ed07d6ad24a33089b684949512ac7aab983b83c749d509edd75`
- `16961363919`：`5f172879327ba027c7bc68e1ca82500355c7fac04e8bad5bd7aae44572ea3c2d`
- `16962426302`：`2740bd0d7d574adcd19240ff9b3603e3543804bb5d17f37f850c3c0aa7d3561a`
- `16963931990`：`6ef6b2caa2ecb638316b1f40c6ee42129bad8b68a24f1bc48afbeb21db46670a`
- `16967226708`：`1013946aa8e99ef9d1de1871457484d9540f007c61ff2d1ef9f00b508c3b3213`

## 2026-12-16 · 分项复测至 `266f5ed4`

**NO-GO。** 各行只认可标明的提交和模拟器。早期失败按当次记录保留，不因后来通过而改写。

| 项目 | 本次证据与边界 |
| --- | --- |
| iOS 18.5 布局与主题 | [0db5b36 · 播放布局](https://github.com/wenqa1/earhaven/actions/runs/49548002624/job/152554338684)的三种布局、冷开保留及独立重置通过；[fc2241c · 主题](https://github.com/wenqa1/earhaven/actions/runs/49730022328/job/153193663932)的 18 种组合及玻璃设置保存通过。不覆盖 [iOS 26.5 主题](https://github.com/wenqa1/earhaven/actions/runs/49736525679/job/153214828428)或 [18.5 文件选择器取消](https://github.com/wenqa1/earhaven/actions/runs/49740094593/job/153226460221)，后两项均在启动模拟器时超时。 |
| iOS 播放队列 | [a8a1dd3 · Debug 截图](https://github.com/wenqa1/earhaven/actions/runs/49748853343/job/153255039613)制品 `16976363247` 只证明当前曲目与待播操作的显示。[c53721c · 普通点按](https://github.com/wenqa1/earhaven/actions/runs/49760183591/job/153292884740)在 `confirm-boot-state` 超时，未验证上移后下一首改变、当前曲目与暂停秒数不变。 |
| Android API 35 首页 | [23dff6e · 首页](https://github.com/wenqa1/earhaven/actions/runs/49752681277/job/153267688578)制品 `16977653616`：系统选择器导入两份 WAV 后未自播，主动播放后暂停在 3 秒。制品 `16977312908`：360 dp、2 倍字号下长标题完整，收藏再取消，滚动可见导入入口；未在该字号点播或导入。 |
| Android API 35 播放器 | [bdce1f2 · 大字](https://github.com/wenqa1/earhaven/actions/runs/49758520207/job/153287292138)制品 `16978534849`：360 dp、2 倍字号，样本标题四行完整，收藏再取消仍暂停在 3 秒。[38c2986 · 音量与 EQ](https://github.com/wenqa1/earhaven/actions/runs/49740208257/job/153226829117)：100% → 99% → 98% → 99%，冷开仍为 99%，系统音量未变；四种 EQ 仅验证不可用提示。 |
| iOS 18.5 视频转回音频 | [658207b · 首轮 ARM64](https://github.com/wenqa1/earhaven/actions/runs/49752963777/job/153268977958)制品 `16977024302`：初始 WAV 画面识别框越界，尚未播放 MP4。[266f5ed · 复测](https://github.com/wenqa1/earhaven/actions/runs/49760364063)只有合成输入，原生作业取消，独立像素校验跳过。两次均不能判定视频自然结束后是否接回音频。 |

`266f5ed` 的 [iOS 未签名构建](https://github.com/wenqa1/earhaven/actions/runs/49760363553/job/153293479273)通过；[Android 首次构建](https://github.com/wenqa1/earhaven/actions/runs/49760363553/job/153293483121)在编译前无法解析 Kotlin Gradle 插件 2.5.0。[Android 重跑](https://github.com/wenqa1/earhaven/actions/runs/49760363553/job/153303259334)通过；这不补足外观或视频专项证据。

放行仍需同一候选的真机验收（含 iOS 16.0）、读屏、实声与锁屏、升级迁移、隐私、签名及许可核对。模拟器或单项构建结果不能替代这些检查。

## 2026-12-16 · 分项复测至 `2e61d71`

**仍为 NO-GO。** [4f930b93 标准检查](https://github.com/wenqa1/earhaven/actions/runs/49806899566) Android 构建、单测、Lint 与 iOS 未签名模拟器构建均通过，不代表未运行的专项也通过。

| 项目及精确运行 | 已核验／仍未通过 |
| --- | --- |
| [4f930b9 · Android 资料库迷你播放器](https://github.com/wenqa1/earhaven/actions/runs/49806899566/job/153453292789) | API 35、360 dp、2 倍字号，制品 `17005187427`：进入播放器与播放／暂停的可点区域独立，均至少 48 dp。进入不自播；播放或暂停不跳页，下一首不变。样本标题完整无障碍标签，标题和按钮抽样对比均 13.88:1。不是 TalkBack、真机或实声验收。 |
| [08b061a · Android 队列文字与状态栏](https://github.com/wenqa1/earhaven/actions/runs/49786874928/job/153384099457) | 制品 `16995380994` 的亮／暗原图均可见顶部状态栏图标；队列标签抽样对比为 6.71:1／8.84:1，暂停保持 3 秒。仅 API 35、1 倍字号的样本，不表示其他主题、厂商栏位或后台缩略图通过。 |
| [0729cbf · Android 备份只读预览](https://github.com/wenqa1/earhaven/actions/runs/49778375024/job/153354839124) | API 35 系统选择器打开标为纯文本的 v11 备份，制品 `16988462960`：自建歌单 0、离线歌单 1、收藏曲目 1；无效文件被拒绝，资料库与源文件校验值不变。这不是恢复写入、原位升级或 iOS 文件选择器验收。 |
| 最近任务隐私 | [47fcf5a · 双端标准检查](https://github.com/wenqa1/earhaven/actions/runs/49782710229)通过；Android 13+ 主 Activity 和 iOS 场景已扩大保护范围。[3112b30 第 2 次](https://github.com/wenqa1/earhaven/actions/runs/49790539866/job/153414453261)和 [6448273](https://github.com/wenqa1/earhaven/actions/runs/49802153785/job/153436857607)的探针此前无法识别快照。修正 Android 15 快照格式后，[2e61d71 · API 35 模拟器](https://github.com/wenqa1/earhaven/actions/runs/49812979348/job/153474664037)通过：同一任务生成新鲜主题缩略图，系统最近任务两次观测均为可辨的中性卡片、未见合成封面标记；点回原任务仍是同一首与原暂停进度。制品 `17009535615` 仅含验收结果，不含系统截图。此结果仅覆盖所测启动器、安卓版本和普通 HOME 后打开最近任务的路径，不覆盖直接从前台打开最近任务、iOS 或真机。Android 10–12L 不具备相同系统开关。 |

上节 iOS 队列与视频专项仍未验完：[58e4a80 队列复测](https://github.com/wenqa1/earhaven/actions/runs/49764763034)的原生作业取消；[fe28f91 视频复测](https://github.com/wenqa1/earhaven/actions/runs/49764300229/job/153307365659)停在 `confirm-boot-state`，未到视频自然结束。当前正式候选仍缺 iOS 16.0 和近期系统真机、读屏／音频路由／实际最近任务、同标识签名升级与迁移、隐私、签名、许可与渠道审核；内置扩展证据不代表第三方插件安装或授权，详见下方待验清单。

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
| L · 语言与外观 | 简体中文、繁體中文、English (UK)、English (US)、日本語、한국어、跟随系统逐个切换并冷启动。核 Colour / Color、Favourites / Favorites、旧 English 仍为美式；更改系统语言仅跟随模式切换翻译。覆盖错误、复数、读屏、横竖屏、大字体、真分屏、亮暗色和关玻璃；播放中不丢队列和位置。 |
| F · 文件与存储 | 真正打开 SAF / 文件 App，测试取消、临时与长期授权、撤权后重选、离线提供方、同名异内容、复制时中断和存储不足。Android 95→96→97 不丢旧项；iOS 移走测试源后副本仍可用。确认移除前后原件摘要相同。 |
| V · 视频 | 先播音频并排一首，再选择 MP4。记录临时打开与持久入库的区别；不得擅自出声。点播、前后拖动、切横屏、退回、重启，各核当前项、画面、进度和原队列。异常输入须可恢复，无残缺条目。 |
| P · 路由与隐私 | 扬声器、有线、蓝牙分别验证切曲、暂停、来电、拔线和断连，不突然外放或自行恢复。检查锁屏控制、系统媒体、蓝牙标题及最近任务缩略图，私密标题、封面和画面不得外泄。分别实测定时、播完当前和队尾对循环的优先级、取消淡出、冷开恢复仍暂停。 |
| A · 应用内音量和 EQ | 记播放页显示与系统媒体音量；分别从应用音量 50% 起点测试 −1 和 +1，核读数为 49% 和 51% 且系统值不变。复测 0/100% 端点、用户主动应用和撤回、冷开持久、计时淡出与静音优先级。以同批合成立体声试听并记录采样/路线：原声旁路、预设切换、左右声道、支持与不支持状态、断连与重新绑定；单测和无声模拟器不得充当耳机验收。 |
| U · 升级与恢复 | [旧备份](portable-library-preview.md)分别试 v10/v11、v4 歌单镜像、缺失/重复指纹、未来版、超限与损坏；匿名预览不算写入恢复，取消或失败须无变更。另用同标识兼容签名的前后测试构建原位升级，核 ID、收藏、歌单、授权/副本、语言；新旧应用并存不算升级。 |
| N · 来源与扩展 | 合成响应不算连通。获准后以隔离只读测试源分测 [WebDAV](webdav-read-only.md) 与个人飞牛音乐，覆盖拒绝/恢复授权、离线、证书失败、换号不串库。按[扩展路线](plugin-extension-plan.md)分别记主题预览/撤销、系统文件提供方、授权网络保存、本地视频另存音轨；离线校验不算已开放安装，能播放不代表能提取。 |

**M4–M5 · 真机与候选。** Android API 29 / 35 / 37、红米 K60、小米平板 8 Pro 按实测系统登记；iPhone 分别记录最低 iOS 16.0 和近期系统，iPad 记录其实际可用的最低 iPadOS 和近期系统。若找不到最低版本设备，标记未测，不以 16.2、模拟器或打包值替代。TalkBack / VoiceOver 实操；空库、96/97 和 5,000 首分开测，达不到容量记阻断。按[工程门槛](professional-release-plan.md)验锁屏 8 小时×3、切曲 1,000 次、延迟与稳定性，记样本数及失败，不以模拟器代替。

**逐例复制：** 日期 / 完整提交 / 构建号与包 SHA-256 或归档标识 / 设备与系统 / 语言和输出路由 / 用例与样本摘要 / 操作及预期 / 实际结果与分母 / 通过、失败、阻断或未测 / 脱敏证据 / 复测人及修正提交。不得附私有路径、曲目、账号、地址、凭据或签名材料。

**放行前：** 按[发布验收](release-gates.md)逐渠道复核升级、签名、依赖与许可、隐私、支持与更高构建号修复预案。缺关键证据、数据丢失、隐私泄露或意外外放均阻断；换包须复验。本记录不发起 PR、合并、签名或发布。
