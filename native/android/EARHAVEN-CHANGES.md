# 静听 Android 源码说明

本文档记录静听 Android 的修改与发行要求，最近更新于 2026 年 12 月 8 日。静听使用自己的应用名称、桌面图标、应用内标志和项目链接。关于页展示静听版本、问题反馈和源代码入口。标准版保留安装身份，覆盖升级时需使用相同签名。Last.fm 使用静听的回调地址。

静听 Android 按 GPL-3.0-only 分发。源文件中的版权与许可声明、第三方组件及早期版本的单独许可继续有效。[项目许可证](../../LICENSE) · [Android 许可证](LICENSE) · [第三方声明](THIRD-PARTY-NOTICES.md) · [历史许可证](../../docs/licenses/apache-2.0-legacy.txt)

## 本地播放与首次启动

本地歌曲增加博主、标签、标签筛选和歌单排序，分类与歌单在设备上保存。首页不再弹出连接油管音乐的提示，用户可从设置主动连接。版本记录与下载在应用内打开，问题反馈链接至静听仓库的议题页。「一起听」的房间、协议和播放同步源码保留，默认服务地址为空。

应用默认跟随手机首选语言，中文使用简体中文，其他不受支持的语言回退为英语。设置中可手动选择简体中文或英语。统计、下载、队列、定时、视频转换与 WebDAV 等界面使用对应语言资源；曲名、文件名、歌词和第三方内容保留原文。

静听支持 WebDAV 浏览和远程音频、本地视频转 MP3 与封面选择、统一睡眠定时面板，以及按音频内容重新关联备份资料。备份导出前提示缺失的音频指纹，提醒用户相关条目可能无法自动恢复。详细改动与每轮验证范围见 [Android 路线图](../../docs/native-android-roadmap.md)。

「下载」页接受 HTTPS 音视频文件直链，由 Android 系统下载服务执行后台传输。任务支持进度、取消、重试、媒体校验和另存。下载的音频复制到应用托管资料库，下载的视频可选取封面后在后台转为 MP3。每次重试使用独立导入身份，旧歌单仍可引用原录音。私有链接及下载文件排除在系统备份之外。

## 构建与检查

- Gradle Wrapper `9.3.1`，JDK 21 启动 Gradle，GitHub CI 使用 JDK 17 启动 JVM 测试。
- Android SDK `platforms;android-37.0`、Build Tools `36.0.0`、NDK `28.2.13676358`、CMake `3.22.1`。标准版最低 API 29，目标 API 35。
- Windows 本地工具和构建缓存放在项目工作区。先加载本机 `.local/env.ps1`，在 `native/android` 运行 `gradlew.bat`。其他平台改用 `./gradlew`。
- 发行签名与可选服务配置见 [`local.properties.example`](local.properties.example)。复制为 `local.properties` 后填入真实值，该文件不入库。留空签名时 Release 变体直接失败，不回退到调试密钥。

```sh
./gradlew --no-daemon --console=plain --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

全量单测失败会使检查失败。`lintDebug` 会生成含底座错误级诊断的报告，安全类错误会阻止 CI 通过。运行结果见 [Android 路线图](../../docs/native-android-roadmap.md)。

## 可选在线服务配置

公开源码通过现有 Gradle 配置读取可选服务参数。获得服务方授权后，可通过构建环境变量或 `native/android/local.properties` 提供对应的值。配置会进入 APK，发行构建请使用服务方允许随应用分发的客户端配置。调试版可直接体验本地资料库和播放。

| 功能 | 构建配置 |
| --- | --- |
| TIDAL 封面和动态画布 | `EARHAVEN_TIDAL_CLIENT_TOKEN` |
| Musixmatch 歌词来源 | `EARHAVEN_MUSIXMATCH_SIGNING_SECRET` |
| 自定义歌词 | `EARHAVEN_LYRICS_URL`、`EARHAVEN_LYRICS_TOKEN`，配置后使用 HTTPS 歌词端点 |
| 油管音乐客户端接口 | `EARHAVEN_YTM_WEB_API_KEY`、`EARHAVEN_YTM_ANDROID_VR_API_KEY`、`EARHAVEN_YTM_ANDROID_API_KEY`、`EARHAVEN_YTM_IOS_API_KEY`、`EARHAVEN_YTM_TV_API_KEY` |
| 油管音乐可选会话校验 | `EARHAVEN_YTM_BOTGUARD_REQUEST_KEY`、`EARHAVEN_YTM_BOTGUARD_API_KEY` |

## 发行

发布 APK 时同时提供对应的完整源码、适用的构建与安装脚本和必要的许可证。公开发行前核对第三方二进制依赖和服务授权，使用静听自己的签名、更新资产和对应的构建配置。个人音频、NAS 连接配置、签名材料和真实账户数据留在本地。发行检查逐项确认在线服务的登录、播放和回调。Android 更新 APK 资产名使用 `earhaven-android-` 前缀，更新时校验安装包变体、包名和摘要。
