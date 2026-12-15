# iOS EQ: Apple SDK 和离线脉冲验证

这是 **Tests/Support** 下的独立候选，不在 App 的 Xcode target，不修改播放或任何工作流。以 `bce7cf2b7d0309b9652d4240137629ffbd25aeb3` 为基线，直接使用该版纯 Swift 核心。应用音量、睡眠淡出、AVPlayer 行为保持不变。

## 一次性在 Apple 主机上跑

```sh
bash rebuild/ios/Tests/Support/run_local_pcm_eq_apple.sh
```

- 脚本先用 **iOS Simulator SDK** 和 iOS **16.0** 部署目标对候选、核心与探针做类型检查，再编译并运行 **macOS AVFoundation 离线**探针。不启动模拟器、不运行 App、不访问声音输出或用户文件。旧版和当前 Xcode 各跑一次；可用 `DEVELOPER_DIR` 选指定的已安装版本。保留每次 SDK 版本、两个 PASS 标签，以及测得的帧数、通道数、采样率和差值。Linux 用退出码 77 明确报告未运行，不把跳过当通过。
- 探针自产一段 12,000 帧、48 kHz、双声道的本地 WAV；左右脉冲时间和正负不同。以相同的 [AVAssetReaderAudioMixOutput](https://developer.apple.com/documentation/avfoundation/avassetreaderaudiomixoutput) 先读原声，再设置 [audioMix](https://developer.apple.com/documentation/avfoundation/avassetreaderaudiomixoutput/audiomix) 读取经同一个 [audioTapProcessor](https://developer.apple.com/documentation/avfoundation/avmutableaudiomixinputparameters/audiotapprocessor) 候选回调处理的信号。按 [CMSampleBuffer](https://developer.apple.com/documentation/coremedia/cmsamplebuffer) 和 [CMBlockBufferCopyDataBytes](https://developer.apple.com/documentation/coremedia/cmblockbuffercopydatabytes) 获取经核对的实际 Float32 帧。
- 输出必须保持合法且帧数不变，相比原声确实变化（最大样本差 > 0.05），与同一离线核心参考的最大误差 < 0.0002，且右声道任意首个右脉冲之前的串音 < 0.000001。假如 Apple 不执行 tap、未交付受支持的格式或实际走旁路，探针明确失败，不伪造有效结果。
- [Create](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtapcreate%28_%3A_%3A_%3A_%3A%29)、[prepare](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtappreparecallback)、[process](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtapprocesscallback) 和 [GetSourceAudio](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtapgetsourceaudio%28_%3A_%3A_%3A_%3A_%3A_%3A%29) 都使用 Apple 原接口。测试访问点只在验证标记下建立同一种 tap，不替换算法或伪造框架回调。

## 证据能说明什么

Apple SDK 通过仅说明源代码与指定 SDK 及部署目标兼容，并不是在 iOS 16.0 真正运行。macOS 离线通过进一步证明该 Apple 解码/混音路径调用了 tap，处理了所测 PCM，保留了帧数和左右独立；不证明 iOS AVPlayer 的真实出声、暂停/寻位/耳机或 AirPlay 路由、后台、AVPlayerItem 争用、电影同步、实际实时分配、峰值或音量叠加。生产接入前仍须在授权的 iOS 16.x 与新系统实测这些路径。无 macOS/iOS SDK 环境时，只能提交语法解析与合成模型证据，不记为原生通过。
