# iOS 本地均衡器：离线 PCM 核心

这是可独立编译的 DSP 候选，不在 EarHaven App 的 Xcode target 内，未接入播放、界面或偏好。没有网络、插件载入器、外部滤镜代码、自动试听、系统音量或路由更改。不得在 UI 上将其标成已支持的均衡器。

- 仅有源码内固定的五个首方 ID，参数与 [离线参考清单](../plugins/audio-eq/README.md) 对齐。默认、原声、未知 ID 和不支持的采样格式都不应用预衰减或滤镜。旁路逐位保留有限的 Float32 输入（含负零），只将 NaN/Infinity 置零。
- 处理已核对的单声道或双声道原生端序 Float32 PCM；支持交织和独立平面。活动配置限 8–192 kHz 的整数采样率且中心频率不高于其 45%。任何一带超限则整个配置旁路，不移频、不丢带、不跨声道混音、不重采样。
- 系数采用 [W3C Audio EQ Cookbook](https://www.w3.org/TR/audio-eq-cookbook/) 的 peaking biquad，提前计算并核验。配置先做预衰减；不抵扣其他频段的衰减后计算正增益预算，再留 3 dB 稳态余量。滤波对有符号样本进行；仅活动配置在输入/输出使用 ±1 样本安全线。这个硬边界不是限制器，不保证真实峰值或听感。
- 每声道独立、固定大小的延迟状态。处理函数只用调用者的可变缓冲和当前实例状态，无数组变长、锁、日志、资源访问或实时系数计算。不并发调用同一实例。确切的原生回调仍需 Instruments 和设备测量。

## 将来接入同一个播放器的约束

1. 在现有本地项目路径、且音轨已验证时，由宿主将 [`AVMutableAudioMixInputParameters.audioTapProcessor`](https://developer.apple.com/documentation/avfoundation/avmutableaudiomixinputparameters/audiotapprocessor) 绑定当前音轨，并在当前 [`AVPlayerItem.audioMix`](https://developer.apple.com/documentation/avfoundation/avplayeritem/audiomix) 上设置完整 mix。不能在 mix 已使用时原地改动它的 input parameters。iOS 16 首轮只支持已核验的单音轨本地文件，不依据新版系统的 HLS 能力推论 iOS 16 支持；受保护、多音轨、远程和未经验证的外放路由保持原声。
2. 在 [prepare 契约](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtappreparecallback) 下校验实际 ASBD（LPCM、native-endian Float32、声道、stride、每个平面字节数及 maxFrames），预建处理器及所需存储。在 [process](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtapprocesscallback) 内先调用 [`MTAudioProcessingTapGetSourceAudio`](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtapgetsourceaudio%28_%3A_%3A_%3A_%3A_%3A_%3A%29)，只消费实际交付且校验过的帧，保留源 flags 及部分/零帧行为。以 [StartOfStream](https://developer.apple.com/documentation/mediatoolbox/mtaudioprocessingtapflags) 和项目代次识别断点，seek、切歌、格式变化必须清空尾音。只由音频回调接触其私有固定状态，未通过格式检查时保持源数据。
3. 后续要验证不中断转场与销毁。不得为修改 EQ 重开媒体、另建 AVPlayer、改变播放权限、重新开始播放或绕过系统媒体隐私。UI 不直接写回调状态；只能通过新的宿主协议安全切换完整配置，使用预分配状态，确认平滑过渡及前一代释放。应用内音量与睡眠淡出仍按当前播放器自身的增益计算，EQ 预衰减不可冒充它。
4. 核验门槛：精确提交的 iOS 16.x 和较新系统、原生有声与立体声哨兵、不同采样率、本地 ASMR 视频画面/声音同步、暂停/恢复/来电/耳机路由、快切/快寻、调音及定时叠加、变格式、原声撤销、回调分配和性能。未有这些证据前只称「纯 PCM 回归」，不能称真机 EQ。

## 本地回归

```sh
swiftc -swift-version 5 -O -warnings-as-errors -parse-as-library \
  rebuild/ios/Tests/Support/LocalPCMEqualizer.swift \
  rebuild/ios/Tests/LocalPCMEqualizerSanity.swift -o /tmp/eh-pcm-eq
/tmp/eh-pcm-eq
```

合成样本涵盖五个固定预设、精确原声、错误配置、边界采样率、非有限样本、负样本、左右互串、分块一致性、重置，以及 48 kHz 下八个独立参考频响点。没有设备、音频框架或实际输出参与。
