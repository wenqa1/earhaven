# 夜语 NightWhisper

一个**只播你自己文件**的 ASMR 播放器。按博主和标签整理几千条内容，连家里的飞牛 NAS，息屏整夜播放，定时渐弱关闭，视频一键转成音频并自动配封面。

- 平台：Android 手机 / 平板（首发）→ iOS
- 技术栈：Flutter 3.50.1 / Dart 3.14 / Riverpod / go_router
- 设计：网易云的信息骨架 + 文库的排版质感 + Folia 的沉浸播放页
- 不接入任何在线曲库，不做社交，不收集内容

## 当前进度

M0 · 工程骨架（已完成）

- [x] 三层 + 按功能分包的目录结构
- [x] 设计令牌与明暗主题
- [x] 3 Tab + 迷你播放条 + 全屏播放页占位
- [x] 三套首页布局切换（设置 → 外观）
- [x] 5 个平台抽象接口（元数据 / 转码 / 本地文件 / 后台任务 / 平台能力）
- [x] 静态分析零告警、11 个测试通过、debug APK 可构建
- [ ] 播放内核（M1）
- [ ] 媒体库、博主识别、标签（M2）
- [ ] 视频转音频（M3）
- [ ] 飞牛 WebDAV（M4）

## 构建

```bash
flutter pub get
flutter analyze
flutter build apk --debug
```

Windows 上构建 Android 需要 Flutter 3.50.1+ 与 Android SDK 36。

## 文档

- [最终方案 v2.1](docs/final-plan-v2.md)
- [飞牛 NAS 连接指南](docs/fnos-connection-guide.md)
- [UI 与架构方案对比](docs/ui-and-architecture-options.md)
- [iOS 适配与开源说明](docs/ios-and-opensource.md)

## 许可证

Apache-2.0。第三方组件许可见应用内「关于 → 开源许可」。
