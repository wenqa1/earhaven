# Android 第三方许可

静听主项目按 [GPL-3.0-only](../../LICENSE) 分发。以下组件保留各自许可，不因根目录协议更新而改变。

| 组件 | 许可与来源 |
| --- | --- |
| LastWave Native 5.3.0 | [GPL-3.0-only](LICENSE)。保留源文件中的 LastWave 和 Metrolist 版权声明及 [5.3.0 贡献者署名](docs/releases/5.3.0/CREDITS.md)。 |
| Kyant Backdrop `2.0.1` | [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) 提供 Compose 背景采样与折射效果，采用 [Apache-2.0](https://github.com/Kyant0/AndroidLiquidGlass/blob/kmp/LICENSE)。 |
| Decent USB Audio Driver | [MIT](audio/decent-usb-audio-driver/LICENSE)。版权所有者为 Marcelo Silva。 |
| Google Sans Flex | [SIL Open Font License 1.1](docs/licenses/google-sans-flex-OFL.txt)。字体标注 `4.004;[ec96fb33c]`，许可文本来自该版本的[上游提交](https://github.com/googlefonts/googlesans-flex/blob/ec96fb33cf6f1443e708f339849f02e145d6dd6b/OFL.txt)。 |
| NewPipeExtractor `v0.26.5` · InnerTubeX `v0.11.2` | GPLv3。见 [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.26.5/LICENSE) 与 [InnerTubeX](https://github.com/MetrolistGroup/innertubex/blob/v0.11.2/LICENSE)。 |
| Jellyfin Media3 FFmpeg decoder `1.2.1+1` | [Maven POM 声明 GPLv3](https://repo.maven.apache.org/maven2/org/jellyfin/media3/media3-ffmpeg-decoder/1.2.1%2B1/media3-ffmpeg-decoder-1.2.1%2B1.pom)。[对应上游版本](https://github.com/jellyfin/jellyfin-androidx-media/tree/v1.2.1%2B1)随发行核对。 |
| Jump3r `1.0.5` | Sciss 发布的 Java LAME 编码库，采用 [LGPL-2.1-or-later](docs/licenses/jump3r-LGPL-2.1.txt)。对应 [Maven POM](https://repo.maven.apache.org/maven2/de/sciss/jump3r/1.0.5/jump3r-1.0.5.pom) 和[源码包](https://repo.maven.apache.org/maven2/de/sciss/jump3r/1.0.5/jump3r-1.0.5-sources.jar)。 |
| libsoxr `0.1.3` | CMake 从[固定版本](https://github.com/chirlu/soxr/tree/0.1.3)构建共享库。[上游 LGPL 文本](https://github.com/chirlu/soxr/blob/0.1.3/COPYING.LGPL)随发行保留。 |

公开发行前，按最终 APK 核对第三方许可、版权署名、许可文本和对应源码。若发行包保留 Google Cast Framework，应先确认随 GPLv3 应用分发的授权。该依赖的 [Maven POM](https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-cast-framework/22.3.1/play-services-cast-framework-22.3.1.pom)指向 [Android SDK 许可](https://developer.android.com/studio/terms)，其中第 3.4 节对再分发有约束。发行包使用有明确授权的依赖组合。

## 上游致谢

保留 LastWave 原说明中的项目致谢：

- [Metrolist](https://github.com/MetrolistGroup/Metrolist)：InnerTubeX 和播放流解析。
- [SimpMusic](https://github.com/maxrave-dev/SimpMusic)：动态画布提取与液态玻璃设计参考。
- [InnerTune](https://github.com/z-huang/InnerTune)：InnerTube 提取架构。
- [Decent USB Audio Driver](https://github.com/silva96/decent-usb-audio-driver)：USB DAC 音频引擎。
- [AutoEQ](https://github.com/jaakkopasanen/AutoEq)：耳机频响校准数据。
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)：播放流与媒体地址解析。
- [SponsorBlock](https://sponsor.ajay.app/)：视频片段识别。
- [LRCLIB](https://lrclib.net/)：同步歌词数据。
- [Kyant](https://github.com/kyant0)：Compose 背景折射与形状着色器。

上游作者与贡献者名单见 [LastWave 5.3.0 署名](docs/releases/5.3.0/CREDITS.md)。源文件中的版权与许可声明继续保留。
