# 耳畔原生客户端

## 客户端边界

Android 使用 Kotlin 和 Jetpack Compose，独立 Gradle 工程位于 `native/android/`。iOS 使用 Swift 和 SwiftUI，工程位于 `native/ios/`，最低部署版本为 iOS 和 iPadOS 16.2。最低版本启动与功能回归见[路线图](native-android-roadmap.md)。两个平台约定媒体条目、播放队列和断点的行为，各自接入系统选择器、播放器与媒体控制。

Android 首版提供本机资料导入、首页续听、全屏播放器和队列。采用独立应用标识，可与原 Flutter 体验版并存。Android 会为两个应用分配独立的数据目录。体验原生版时，从系统选择器导入原始音频。原生版的 WebDAV、歌单迁移、视频转 MP3、自选视频帧、系统通知及后台长播分别验收后再更新功能清单。

## 视觉依据

| 参考 | 落到耳畔的交互 |
|---|---|
| 用户选定的网易云移动底栏 | 手机底部保留最常用的页面切换，播放条上放当前曲名、播放或暂停与队列。两处入口分开点按。 |
| Apple Music 的播放队列 | 可以留在浏览上下文里查看当前播放顺序，点选条目后继续收听。 |
| Retro Music Player 的本机音乐浏览 | 用真实音频封面和标题组织资料库。内容不足时展示选取文件的入口。 |

首页以音频封面作为主视觉，继续收听卡展示当前内容和进度，迷你播放条与底部导航分层排列。全局采用暖黑背景和珊瑚暖橘强调色，播放页按封面生成低亮氛围并提供左右切曲、下拉收起和轻触反馈。关闭系统动画时，页面过渡和按压动效同步降级。缺少音频封面时使用随包分发的唱片插画。用户音频、私人服务器配置和本机屏幕记录均保存在本地。

[网易云音乐](https://apps.apple.com/cn/app/id590338362) · [Apple Music 播放队列](https://support.apple.com/guide/iphone/queue-up-your-music-ipha4521ef7d/ios) · [Retro Music Player](https://github.com/RetroMusicPlayer/RetroMusicPlayer) · [摄影来源](../native/android/ARTWORK.md)
