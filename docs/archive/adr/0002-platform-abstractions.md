# ADR 0002：五个平台抽象

> **历史归档**：本文保留早期 Flutter 方案及当时的任务、设计状态，供历史查阅，不作为当前原生工程的执行清单。当前架构与开发命令见[原生开发说明](../../DEVELOPMENT.md)，功能进度和验收结果见 [Android 路线图](../../native-android-roadmap.md)。

- 状态：采纳
- 日期：2026-11-27

## 背景

首发 Android，但明确要上 iOS。以下五处平台 API 在两端完全不同，如果直接写在业务代码里，iOS 适配会动半个项目：

| 能力 | Android | iOS |
|---|---|---|
| 元数据 / 内嵌封面 | MediaMetadataRetriever | AVAsset |
| 视频转音频 | MediaExtractor + MediaMuxer | AVAssetReader + AVAssetWriter |
| 本地文件 | SAF / 全盘 | 文档选择器 + bookmark |
| 后台长任务 | 前台服务 | 退后台会被挂起 |
| 能力判断 | Platform.isAndroid | 同左，但不能散落各处 |

## 决定

在 `lib/core/platform/` 定义五个接口，Android 先实现，iOS 后续补：

- `MediaProbe`
- `AudioExtractor`
- `LocalFiles`
- `BackgroundTasks`
- `PlatformInfo`

业务层只依赖接口，不 import `dart:io` 的平台判断，也不直接调 MethodChannel。

## 后果

- M0 多写 5 个接口文件；M6 做 iOS 时只补实现，不动播放器、资料库、UI。
- iOS 不用 ffmpeg：`AudioExtractor` 的 iOS 实现走 AVFoundation，规避 LGPL 与包体积问题。
- 后台转码在 iOS 上只能前台执行，UI 需要按 `BackgroundTasks.supportsBackgroundWork` 给提示。
