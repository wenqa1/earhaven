# Android 第三方许可

静听 Android 按 GPL-3.0-only 分发。第三方权利人保有各自的权利，第三方组件适用各自的许可。[项目许可证](../../LICENSE) · [Android 许可证](LICENSE)

| 组件 | 许可与来源 |
| --- | --- |
| Kyant Backdrop `2.0.1` | [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) 提供 Compose 背景采样与折射效果，采用 [Apache-2.0](https://github.com/Kyant0/AndroidLiquidGlass/blob/kmp/LICENSE)。 |
| Decent USB Audio Driver | [MIT](audio/decent-usb-audio-driver/LICENSE)。版权所有者为 Marcelo Silva。 |
| Google Sans Flex | [SIL Open Font License 1.1](docs/licenses/google-sans-flex-OFL.txt)。字体标注 `4.004;[ec96fb33c]`，许可文本来自该版本的[上游提交](https://github.com/googlefonts/googlesans-flex/blob/ec96fb33cf6f1443e708f339849f02e145d6dd6b/OFL.txt)。 |
| NewPipeExtractor `v0.26.5` · InnerTubeX `v0.11.2` | GPLv3。见 [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.26.5/LICENSE) 与 [InnerTubeX](https://github.com/MetrolistGroup/innertubex/blob/v0.11.2/LICENSE)。 |
| Jellyfin Media3 FFmpeg decoder `1.2.1+1` | [Maven POM 声明 GPLv3](https://repo.maven.apache.org/maven2/org/jellyfin/media3/media3-ffmpeg-decoder/1.2.1%2B1/media3-ffmpeg-decoder-1.2.1%2B1.pom)。[对应上游版本](https://github.com/jellyfin/jellyfin-androidx-media/tree/v1.2.1%2B1)随发行核对。 |
| Jump3r `1.0.5` | Sciss 发布的 Java LAME 编码库，采用 [LGPL-2.1-or-later](docs/licenses/jump3r-LGPL-2.1.txt)。对应 [Maven POM](https://repo.maven.apache.org/maven2/de/sciss/jump3r/1.0.5/jump3r-1.0.5.pom) 和[源码包](https://repo.maven.apache.org/maven2/de/sciss/jump3r/1.0.5/jump3r-1.0.5-sources.jar)。 |
| libsoxr `0.1.3` | CMake 从[固定版本](https://github.com/chirlu/soxr/tree/0.1.3)构建共享库。[上游 LGPL 文本](https://github.com/chirlu/soxr/blob/0.1.3/COPYING.LGPL)随发行保留。 |
| material-color-utilities（内嵌源码） | 取自 [Material Components for Android 1.14.0](https://github.com/material-components/material-components-android/tree/66c334b7946dabf33adfe1a2b7cad6bcaa4ea3ad/lib/java/com/google/android/material/color/utilities) 的 Apache-2.0 动态配色工具类源码，固定提交 `66c334b7946dabf33adfe1a2b7cad6bcaa4ea3ad`，内嵌于 `app/src/main/java/com/lastwave/app/materialcolor`；仅修改包名、移除 `@RestrictTo` 与仅编译期生效的 Error Prone 注解。[Apache-2.0 许可文本](docs/licenses/material-color-utilities-Apache-2.0.txt) · [来源、SHA-256 与修改说明](docs/licenses/material-color-utilities-UPSTREAM.md)。 |

公开发行前，按最终 APK 核对第三方许可、版权署名、许可文本和对应源码。若发行包保留 Google Cast Framework，应先确认随 GPLv3 应用分发的授权。该依赖的 [Maven POM](https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-cast-framework/23.0.0/play-services-cast-framework-23.0.0.pom)指向 [Android SDK 许可](https://developer.android.com/studio/terms)，其中第 3.4 节对再分发有约束。发行包使用有明确授权的依赖组合。

## 第三方项目致谢

- [Metrolist](https://github.com/MetrolistGroup/Metrolist)：InnerTubeX 和播放流解析。
- [SimpMusic](https://github.com/maxrave-dev/SimpMusic)：动态画布提取与液态玻璃设计参考。
- [InnerTune](https://github.com/z-huang/InnerTune)：InnerTube 提取架构。
- Decent USB Audio Driver 提供 USB DAC 音频引擎，由 Marcelo Silva 创作。[随库源码](audio/decent-usb-audio-driver)
- [AutoEQ](https://github.com/jaakkopasanen/AutoEq)：耳机频响校准数据。
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)：播放流与媒体地址解析。
- [SponsorBlock](https://sponsor.ajay.app/)：视频片段识别。
- [LRCLIB](https://lrclib.net/)：同步歌词数据。
- [Kyant](https://github.com/kyant0)：Compose 背景折射与形状着色器。
