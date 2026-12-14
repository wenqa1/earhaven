# 静听历史归档

本目录保留早期 Flutter 方案时期的设计决策、任务拆分与验收清单，供查阅历史实现时参考。**这些文档不代表当前原生工程已经实现或验收。**

当前架构、开发命令、功能进度和验收结果以以下文档为准：

- [原生开发说明](../DEVELOPMENT.md)
- [Android 路线图](../native-android-roadmap.md)
- [Android 源码说明](../../native/android/EARHAVEN-CHANGES.md)

## 历史原生预览

旧版 Android 的[音乐库](../assets/readme/android-library.webp)、[歌单](../assets/readme/android-playlist.webp)、[播放器](../assets/readme/android-player.webp)、[直链下载](../assets/readme/android-direct-download.webp)和[当时的横幅](../assets/readme/earhaven-banner.webp)保留作参考，不是重构截图。旧 Flutter 版本的[变更记录](flutter-changelog.md)保留历史用语。

## 目录内容

| 路径 | 内容 |
| --- | --- |
| `adr/` | 早期 ADR：单包工程结构、五个平台抽象、资料库持久化、播放会话与 WebDAV 凭据 |
| `work-tasks/` | 早期任务与验收清单，含总任务清单、分阶段任务表与视觉方向 |
| `rebuild-plan.md` | 早期重建方案 |
| `android-v1-scope.md` | 早期 Android 首发范围与设备矩阵 |

对应的 Flutter 工程根（`lib/` `test/` `integration_test/` `ios/` `android/` `tool/` `drift_schemas/`）已从仓库删除，不再可构建。文档中提到的 `lib/core/platform/`、`drift_schemas/app_database/`、`pubspec.lock` 等路径只用于说明当时的结构。
