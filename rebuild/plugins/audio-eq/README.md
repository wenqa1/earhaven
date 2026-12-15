# 声明式均衡器预设 · v1 离线开发包

预设是一小份 **EQ 数据**，不带程序、不接管解码或播放。仓库提供校验、系数参考和五种示例。当前未接线到 App 或扩展目录，不会播放、读取媒体或安装任何东西。

| 示例 | 想调到的听感 | 数字预衰减 |
| --- | --- | ---: |
| [原声](flat.json) | 零滤镜、单位增益，静听 EQ 真旁路 | 0 dB |
| [ASMR 近耳细节](asmr-near-ear-detail.json) | 少一点低频杂响，轻提靠近耳边的纹理 | −9.5 dB |
| [柔化齿音](soft-sibilance.json) | 压低一段偏尖的高频，不是动态去齿音 | −3 dB |
| [深夜低频](late-night-warm-bass.json) | 约 130 Hz 更厚，收一点尖亮；不是响度补偿 | −9 dB |
| [清晰人声](vocal-clarity.json) | 收掉低中频闷感，把人声中高频往前提 | −9 dB |

听感取决于素材、耳机和音频路径；预设刻意保留余量，不通过把整段放大来制造“效果”。首次使用者默认原声，不自动打开预设或拉高音量。

## 运行

在仓库根目录，用 Python 3.9+ 标准库：

```sh
python3 -B rebuild/plugins/audio-eq/validate_audio_eq.py < rebuild/plugins/audio-eq/flat.json
python3 -B -m unittest discover -s rebuild/plugins/audio-eq -v
```

只读 stdin，输出包标识、修订号和原始字节的 SHA-256。可用 `--expect-sha256` 校对从可信渠道另外取得的固定摘要；不能把包自报的哈希当签名。错误是非零退出，不是“有效的平直包”。未来经独立策略校验签名的目录可以绑定精确字节、发布者、包 ID、修订和宿主能力，再调用本校验；本目录未修改现有目录或签名流程。

## 清单和手动调节

只能是一个严格 UTF-8、无 BOM 的 JSON 对象，1–4096 字节。各层拒绝未知、缺项及重复键，转义后同名也拒绝。不接受浮点、NaN、Infinity、布尔值冒充数字或字符串转型。

- 根字段为 `schemaVersion: 1`、`kind: "audioEq"`、`id`、`revision`、`name`、`eq`。ID 形如 `audioeq.<发布者>.<名称>`：两段以小写英文字母开头，后可用小写字母和数字，名称段还可有连字符，两段上限 24、32 字符。`earhaven`、`builtin` 命名空间留给宿主，外部包不能占用。修订号是 1–2,147,483,647 的整数。
- `name` 精确含 `zh-Hans`、`zh-Hant`、`en-GB`、`en-US`、`ja`、`ko`。每项为 1–32 字符的纯短名，可用英文字母、数字、基本汉字、假名、韩文音节、空格和连字符，不能以空格/连字符开头，不留尾空格。宿主按钮文案继续由 App 提供。
- `eq` 只含整数 `preampDbTenths`（−240 至 0，即 −24 至 0 dB）及 `filters`（0–6 项）。每个滤镜只含 `type: "peak"`、`frequencyHz`（20–16000）、`gainDbTenths`（−120 至 90）和 `qMilli`（400–5000，即 Q 0.4–5.0）。频率严格递增；先验证所有字段，再将 0 dB 带移出运行计划。不接受外部系数、滤镜代码、文件、远程地址、权限、媒体、账号或凭据。
- 加总所有正增益（**不减去其它频率的衰减**），不得超过 12 dB。有任何非零滤镜时，预衰减至少是「正增益总和 + 3 dB」；只削不提也至少预衰减 3 dB。手动编辑使用相同边界，过量时应提示减小增益或接受明确的预衰减调整，不自动提升系统音量。这是稳态频响余量，不保证真实峰值、瞬态、耳机音量或无削波。

## 原生宿主接入边界

- `validate()` 只做数据准入。宿主可用 `resolve_package()` / `resolve_manual()` 一类的纯计划，在**实际解码 PCM** 采样率明确时再判断。参考范围 8–192 kHz，最高中心频率不超过采样率的 45%；超出则整份旁路，不静默移频、丢带或重采样。未选中、撤回、无效、无法回读、系数不稳或宿主不支持时用原声，显示具体未启用原因。校验失败的更新不覆盖之前已验证的包。
- `ready` 仅代表可交宿主验证的参考计划，不代表已启用。按 [W3C Audio EQ Cookbook](https://www.w3.org/TR/audio-eq-cookbook/) 的 peaking biquad 方案生成定点输入对应的浮点系数，先预衰减再串联滤镜，各声道各自维护状态。宿主在受控试音中验证稳定性、余量、优先级、暂停、短间隔切曲、采样率变化、切换淡变、声音路由及音视频同步，再宣布可用。不得因 EQ 操作重新打开媒体或改变进度、队列、焦点和睡眠定时。
- Android 的宿主点在 `audio/AudioController.kt` 当前拥有的 `MediaPlayer` 上。可用 [Android 平台 Equalizer](https://developer.android.com/reference/android/media/audiofx/Equalizer) 时只能挂**当前音频会话**，随当前播放器代次释放，不能挂全局会话；平台暴露的固定频段不是这个精确中心频率、Q 与播放前衰减的 DSP 契约。不能完整实现的后端旁路外部配置，不能把普通 app 音量或睡眠淡出当预衰减，也不能把 OEM 内置体验标为参数化包已应用。
- iOS 的宿主点在 `Playback.swift` 新建本地 `AVPlayerItem` 与 `replaceCurrentItem(with:)` 之间，由宿主为当前项目绑定一条已支持的 PCM 处理路径。可评估 [AVMutableAudioMixInputParameters.audioTapProcessor](https://developer.apple.com/documentation/avfoundation/avmutableaudiomixinputparameters/audiotapprocessor)；它不是已接入或所有媒体都兼容的证明。切换配置在已验证的原生路径中更新完整计划，不另开播放会话；原有 `applyCurrentGain()` 与定时淡出保留。未知/受保护媒体或未验的路由保持原声。本包从不接触 PCM、媒体路径或播放权限。
- 真峰值限制器、响度标准化、双耳/空间处理是将来另行评估的**宿主**能力，不是插件字段，也不随本包开启。EQ 采用原声旁路不等于独占、位完美、Hi-Res 或系统音量安全认证。

测试验证的是包规则、采样率保护和数学响应，不是耳机输出、设备音质或原生播放实测。
