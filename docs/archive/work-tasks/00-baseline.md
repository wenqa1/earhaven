# T0 工程基线与唯一工程根

> **历史归档**：本文保留早期 Flutter 方案及当时的任务、设计状态，供历史查阅，不作为当前原生工程的执行清单。当前架构与开发命令见[原生开发说明](../../DEVELOPMENT.md)，功能进度和验收结果见 [Android 路线图](../../native-android-roadmap.md)。

## 目标

让项目只有一个 Flutter 工程入口，并确保依赖、工具链、构建、测试和临时数据都在 E 盘工作区内运行。

## 当前状态

| ID | 任务 | 状态 | 验收依据 |
|---|---|---|---|
| T0-01 | 确定唯一 Flutter 工程根并整合有效原型 | 完成 | 仓库根目录是唯一 Flutter 工程入口，`rebuild/` 重复工程已移除 |
| T0-02 | 清理旧 WorkBuddy 来源和重复构建产物，保留必要归档 | 进行中 | 旧来源归档及仓库个人媒体、凭据排查尚未全部完成 |
| T0-03 | 固定 E 盘工具链、缓存、临时目录和依赖路径 | 完成 | `.local/env.ps1` 固定 Flutter、Android SDK、JDK、Pub、Gradle 路径 |
| T0-04 | 锁定 Android v1.0 首发范围和设备矩阵 | 完成 | [Android v1.0 首发范围](../android-v1-scope.md)，真实设备与 NAS 仍待实测 |
| T0-05 | 建立 CI 与 PR 检查门禁 | 完成 | main 分支检查工作流已通过，PR 自动检查与合并门禁已配置 |

## 工程约定

- 唯一 Flutter 工程根为仓库根目录，页面和功能按 [重建方案](../rebuild-plan.md) 组织。
- Flutter SDK、Android SDK、JDK、依赖缓存、模拟器数据、临时文件和构建产物都放在仓库的 `.local/` 或 `build/` 下。
- 加载 `.local/env.ps1` 后再运行 Flutter、Gradle、ADB 等命令。工具路径不得通过目录联接指向工作区外。
- `.local/` 中的本机配置、个人媒体、NAS 凭据、签名文件和会话记录不得进入 Git。

## 已验证结果

- Flutter 分析、11 项测试、Dart 格式检查和 Android Debug APK 构建均通过。Debug APK 位于工作区 `build/`。
- 修正 `.local/env.ps1` 的 PATH 过滤后，`adb.exe` 只解析到工作区 Android SDK 的 `platform-tools`，`flutter doctor` 不再报告重复 ADB。
- GitHub Actions 的 API 29 x86_64 模拟器已运行 Android 原生测试，验证音频解码、暂停、拖动、SQLite 进度保存和系统安全存储。

## 尚未完成

- 旧 WorkBuddy 已跟踪源码已归档到本地 `.local/archive/` 并通过 ZIP 完整性检查。旧目录的未跟踪输出与本机状态尚待整理，清单中的 T0-02 继续保留为进行中。
- 飞牛的根目录认证与一级目录浏览已通过。红米 K60、小米平板 8 Pro 的后台播放与设备交互按 [Android v1.0 首发范围](../android-v1-scope.md) 完成实测。
- 为后续里程碑建立验证记录，并保存命令结果、截图和真机/NAS 测试证据。
