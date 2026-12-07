# 参与静听 Android 开发

提交前按仓库贡献流程说明改动与验证结果。Android 工程位于 `native/android`，由 Gradle Wrapper 构建。按开发说明配置 JDK、SDK、NDK 和 CMake，再运行 Debug 构建、JVM 单测和 Lint。[贡献指南](../../CONTRIBUTING.md) · [Android 开发说明](../../docs/DEVELOPMENT.md#android) · [工程说明](README.md#构建与检查)

界面采用 Jetpack Compose、Material 3 和 Navigation Compose。播放使用 Media3 与原生音频处理，依赖注入使用 Hilt，存储使用 Room 与 DataStore，网络使用 Retrofit、OkHttp 和 Kotlinx Serialization。

遵循 Kotlin 编码约定，用 ViewModel 管理复杂界面状态。修改原生 C++ 代码时注意 Android 15 起的 16 KB 内存页对齐要求。凭据保存在本机配置中。参与讨论与提交时请遵守行为准则。[行为准则](CODE_OF_CONDUCT.md) · [可选服务配置](EARHAVEN-CHANGES.md#可选在线服务配置)
