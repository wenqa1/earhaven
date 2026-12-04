# EarHaven 工作任务目录

> **历史归档**：本文保留早期 Flutter 方案及当时的任务、设计状态，供历史查阅，不作为当前原生工程的执行清单。当前架构与开发命令见[原生开发说明](../DEVELOPMENT.md)，功能进度和验收结果见 [Android 路线图](../native-android-roadmap.md)。

本目录把 EarHaven 从当前工程状态推进到 Android 首发、功能完整和上线后的维护工作拆成可执行任务。任务依据当前代码、`docs/rebuild-plan.md` 和已确认的产品方向整理。

## 先看哪一份

1. [MASTER-TASKLIST.md](MASTER-TASKLIST.md) 查看全部任务、优先级和状态。
2. [00-baseline.md](00-baseline.md) 处理当前最先要解决的工程边界。
3. [Android v1.0 首发范围](../android-v1-scope.md) 明确 Android 首发边界和设备矩阵。
4. [01-architecture.md](01-architecture.md) 到 [08-quality.md](08-quality.md) 按阶段执行功能和验证。
5. [06-visual-direction.md](06-visual-direction.md) 查看用户截图、Apple Music/Spotify 交互参考如何转化为 EarHaven 规范。
6. [09-release.md](09-release.md) 作为正式发布闸门。
7. [10-post-release.md](10-post-release.md) 作为上线后的持续维护清单。

## 当前基线

- 产品方向是 Android 手机和平板优先的本地优先 ASMR 播放器，内容来自用户主动选择的本机文件或自有 NAS。
- UI 方向沿用已选的「静听」图标和暖白、珊瑚红、蓝黑、雾紫的视觉基调。交互可参考 Apple Music 与 Spotify 的迷你播放器、队列和资料库筛选，结合用户提供的深色播放器截图与此前确认的网易云音乐、Wenku8、Folia 方向，形成适配手机和平板的 EarHaven 原创界面。参考功能组织和通用交互，不复制品牌、专属素材或像素级界面。详细说明见 [视觉方向](06-visual-direction.md)。
- 仓库根目录的 `lib/` 是已跟踪的 feature-first 工程骨架。
- `rebuild/` 重复工程已在 T0 清理中移除。后续功能只在仓库根目录实现。
- 已有静态规划、平台抽象、三套首页布局和设置等基础，但数据库、真正的后台播放链路、NAS、应用内视频转换、正式签名和真机验收仍未形成上线闭环。

## 状态定义

- `完成` 已有代码或文档，并通过对应验收。
- `原型` 有可运行示范，但缺少生产数据、错误处理或平台验收。
- `进行中` 已开始实现，仍有明确缺口。
- `待执行` 尚未开始。
- `待验证` 代码可能已存在，但必须在真实设备、真实 NAS 或发布流程中验证。
- `阻塞` 依赖外部条件。记录解除条件，不把它当作完成。

## 执行顺序

```text
T0 工程基线与唯一工程根
  ↓
T1 数据、平台和架构基础
  ↓
T2 本地资料库       T3 播放内核
  ↓                    ↓
T4 视频与封面导入   T5 NAS 与远程来源
  ↓                    ↓
T6 页面、平板和可访问性
  ↓
T7 测试、性能、安全和隐私
  ↓
T8 签名、商店材料和发布
  ↓
T9 上线后监控与迭代
```

Android 首发的最低完整范围是总清单中标记为 `P0` 的任务。SMB、SFTP、FTP、Navidrome、iOS 和桌面扩展属于 `P1/P2`，不阻塞 Android 首发，但接口和数据模型要预留兼容边界。

## 每个任务完成时必须留下

- 代码或文档交付物的路径。
- 自动化检查结果。
- 需要真实设备、真实文件或真实 NAS 的验收记录。
- 失败场景和恢复方式。
- 若修改数据结构、平台协议、依赖或发布配置，补充迁移说明或 ADR。

## 工作区约定

所有 Flutter、Android SDK、JDK、依赖缓存、临时文件和构建产物都留在 仓库根目录 及其 `.local/` 子目录。运行命令前加载 `.local/env.ps1`，不得把依赖或构建输出写回 C 盘来源目录。
