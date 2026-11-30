# 静听 Android 源码说明

2026 年 11 月 30 日，静听以 [LastWave Native 5.3.0](https://github.com/Clash-Projects/LastWave-Native/releases/tag/5.3.0) 为 Android 源码底座。导入提交为 [`b34ff3a46d7546df1ceb03b4002e5e05d942bb51`](https://github.com/Clash-Projects/LastWave-Native/commit/b34ff3a46d7546df1ceb03b4002e5e05d942bb51)。作者名单见 [上游 5.3.0 署名](docs/releases/5.3.0/CREDITS.md)，源码中的版权声明继续有效。

本次衍生修改包括静听应用名、四种桌面图标、应用内品牌标志、关于页和支持链接。标准安装 ID 为 `com.pcxx.earhaven.lastwave`，更新和反馈指向静听自己的 GitHub 仓库。关于页保留上游桌面版与作者来源。静听使用独立的 Last.fm 回调地址，Jam 和 Sync 的邀请链接沿用上游协议。首页、原版本地与在线流程、界面布局和动效沿用上游。Android 派生代码适用 [GPL-3.0-only](LICENSE)，其他组件见 [第三方声明](THIRD-PARTY-NOTICES.md)。

## 本地播放与首次启动

本地歌曲增加博主、标签、标签筛选和歌单排序。分类与歌单在设备上保存。首次启动保留原版弹窗顺序，「更新与支持」链接至静听仓库的发布页与问题页，油管音乐登录提示使用简体中文。简体中文是当前启用的应用语言，英语和语言切换列入后续路线图。

## 构建与检查

- Gradle Wrapper `9.3.1`，JDK 21 启动 Gradle，GitHub CI 使用 JDK 17 启动 JVM 测试。
- Android SDK `platforms;android-37.0`、Build Tools `36.0.0`、NDK `28.2.13676358`、CMake `3.22.1`。标准版最低 API 29，目标 API 35，沿用上游版本可选参数。
- Windows 本地工具和构建缓存放在项目工作区。先加载本机 `.local/env.ps1`，在 `native/android` 运行 `gradlew.bat`。其他平台改用 `./gradlew`。

```sh
./gradlew --no-daemon --console=plain --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

全量单测失败会使检查失败。上游 `lintDebug` 会生成含错误级诊断的报告，当前设置仍允许它完成。运行结果见 [Android 路线图](../../docs/native-android-roadmap.md)。

## 可选在线服务配置

公开源码通过现有 Gradle 配置读取可选服务参数。获得服务方授权后，可通过构建环境变量或 `native/android/local.properties` 提供对应的值。配置会进入 APK，发行构建请使用服务方允许随应用分发的客户端配置。调试版可直接体验本地资料库和播放。

| 功能 | 构建配置 |
| --- | --- |
| TIDAL 封面和动态画布 | `EARHAVEN_TIDAL_CLIENT_TOKEN` |
| Musixmatch 歌词来源 | `EARHAVEN_MUSIXMATCH_SIGNING_SECRET` |
| 油管音乐客户端接口 | `EARHAVEN_YTM_WEB_API_KEY`、`EARHAVEN_YTM_ANDROID_VR_API_KEY`、`EARHAVEN_YTM_ANDROID_API_KEY`、`EARHAVEN_YTM_IOS_API_KEY`、`EARHAVEN_YTM_TV_API_KEY` |
| 油管音乐可选会话校验 | `EARHAVEN_YTM_BOTGUARD_REQUEST_KEY`、`EARHAVEN_YTM_BOTGUARD_API_KEY` |

## 发行

发布 APK 时同时提供对应的完整源码、适用的构建与安装脚本和必要的许可证。公开发行前核对第三方二进制依赖和服务授权，使用静听自己的签名、更新资产和对应的构建配置。个人音频、NAS 连接配置、签名材料和真实账户数据留在本地。发行检查逐项确认在线服务的登录、播放和回调。Android 更新 APK 资产名使用 `earhaven-android-` 前缀，保留上游的变体选择、包名和摘要验证。
