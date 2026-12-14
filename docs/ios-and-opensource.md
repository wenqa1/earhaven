# 原生客户端与开源说明

## 原生工程

| 工程 | 用途 |
| --- | --- |
| [重构 Android](../rebuild/android/) 与 [重构 iOS／iPadOS](../rebuild/ios/) | 新一代静听，使用独立的应用标识。本地播放、队列和媒体控制已接入，发布、真机与迁移另行验收。 |
| [旧版原生源码](../native/) | 保留功能对照、历史维护和第三方出处；不能把旧版能力写成重构交付。 |
| [早期 Flutter 文档](archive/README.md) | 已归档；旧 Flutter 工程不再包含在当前目录。 |

构建与验收见[开发说明](DEVELOPMENT.md)和[重构发布门槛](../rebuild/docs/professional-release-plan.md)。

## 当前开源协议

静听及 Android 派生代码按 GNU GPL 第三版（GPL-3.0-only）分发。[项目许可证](../LICENSE) · [开源与致谢](../README.md#开源与致谢) · [Android 源码说明](../native/android/EARHAVEN-CHANGES.md)

- 保留源文件中的版权、许可说明和贡献者署名。
- 第三方代码、字体和原生库继续适用各自许可，见 [Android 第三方声明](../native/android/THIRD-PARTY-NOTICES.md)。
- 分发应用时，按适用的 GPL 条款提供对应源码、必要的构建和安装材料及许可证；第三方组件所需的材料一并保留。
- 早期已按 Apache 2.0 发布的版本保留原有授权，[原许可证文本](licenses/apache-2.0-legacy.txt)仅作历史记录，不是当前主项目的许可证。

本说明以当前原生工程及已确定的 GPLv3 方案为准。后续 iOS 分发需结合实际使用的代码、依赖许可证和渠道条款核对，不能仅凭框架或最低系统版本判断是否具备发行条件。

## 发布前核对

源码、APK 或后续 iOS 产物发布前，核对第三方许可、版权署名、对应源码、隐私说明、签名与升级流程。公开文档和测试只使用合成媒体及示例配置；令牌、NAS 凭据、私人音频、签名文件和本机路径配置保留在本地。发布与审核流程见 [GitHub 维护手册](github-maintenance.md)。
