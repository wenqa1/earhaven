# 开发指南

面向要改这个项目的人（包括三个月后的你自己）。

## 1. 环境

| 依赖 | 版本 | 说明 |
|---|---|---|
| Flutter | 3.50.1（stable） | 项目锁这个版本，避免布局与 API 漂移 |
| Dart | 3.14.0 | 随 Flutter |
| Android SDK | platforms 35 / 36，build-tools 36.0.0 | `flutter doctor` 需通过 Android 检查 |
| JDK | 21 | Gradle 需要 |

首次准备：

```bash
dart run tool/dev.dart setup
```

它会执行 `flutter pub get` 和 `flutter doctor`。Android SDK 路径可用
`flutter config --android-sdk <路径>` 指定；`android/local.properties` 由本机生成，
**不要提交**。

## 2. 常用命令

| 命令 | 作用 |
|---|---|
| `dart run tool/dev.dart run` | 跑到已连接的真机（需开 USB 调试） |
| `dart run tool/dev.dart preview` | 跑在 Chrome，改布局时最快 |
| `dart run tool/dev.dart check` | 格式 + 分析 + 测试，提交前必跑 |
| `dart run tool/dev.dart build` | 打 release APK 并复制到 `dist/` |
| `dart run tool/dev.dart build --split` | 按 ABI 拆分，单包更小 |
| `dart run tool/dev.dart fmt` | 格式化 `lib` / `test` / `tool` |

不想用脚本时，原始命令是：

```bash
flutter pub get
flutter analyze
flutter test
flutter build apk --release
```

## 3. 目录地图

```
lib/
  main.dart            入口，只做初始化
  app/                 启动、路由、主题、Shell
    bootstrap.dart     拿偏好、装依赖、起界面
    router.dart        go_router：3 Tab + /player
    theme/             tokens.dart 是唯一视觉来源
  core/                跨功能的基础设施
    errors/            类型化错误 + 人话文案
    platform/          5 个平台抽象（iOS 适配只改这里）
    utils/             归一化等纯函数
  design/components/   通用组件（封面、标签、空态、骨架）
  features/<功能>/
    domain/            实体、接口、用例（不依赖 Flutter）
    data/              数据库、网络、协议实现
    presentation/      页面与控制器
  data/                预留：drift 表与仓储实现
test/                  单元测试 + 界面冒烟测试
tool/dev.dart          开发者命令行
docs/                  方案、飞牛指南、ADR、开发指南
```

当前功能目录：`home`、`library`、`player`、`settings`、`sources`。

## 4. 架构约定（改代码前先看）

1. **依赖方向**：`presentation → domain ← data`。页面不直接连数据库或 NAS。
2. **功能之间**只通过 `domain` 接口调用，禁止互相 import `presentation`。
3. **domain 不依赖 Flutter**，保证可单测、以后可原样抽包。
4. **播放器只有一个真相源**（M1 接入的 AudioHandler），页面不许自己算下一首。
5. **颜色字号只写在 `app/theme/tokens.dart`**，页面禁止 `Color(0xFF...)`。
6. **布局只摆插槽，皮肤只换视觉**，都不许碰播放逻辑。
7. **数据库改动必须带迁移与迁移测试**。
8. **错误用类型**，不要用 `e.toString().contains('401')` 判断。

数据流：

```
UI → Riverpod 控制器 → 用例/仓储 → 平台通道 / 协议适配器
                     ↘ AudioHandler（M1）→ 通知栏 / 锁屏
```

## 5. 常见任务

### 加一个页面

1. 在对应 `features/<功能>/presentation/` 新建页面。
2. 路由加在 `lib/app/router.dart`：Tab 内用 `StatefulShellBranch`，全屏用根导航。
3. 文案走 `Theme.of(context).textTheme`，颜色走 token。
4. 加一个冒烟断言，防止以后改崩。

### 加一个协议（WebDAV / SMB / SFTP / FTP / Subsonic）

1. 实现 `features/sources/domain/media_source_adapter.dart` 的接口。
2. 放在 `features/sources/data/adapters/`，不要改播放器与页面。
3. 在源管理里注册，凭据进 `flutter_secure_storage`，不落明文。
4. 单元测试用假服务器或本地 fixture，不打真实 NAS。

### 加一套首页布局 / 皮肤

1. 布局放在 `features/home/presentation/layouts/`，只组合现有组件，不新造卡片。
2. 在 `HomeLayout` 枚举与 `HomePage` 的 switch 里注册。
3. 设置页会自动出现新选项（`SegmentedButton` 的 segments 需要补一项）。
4. 皮肤放 `features/theme/`（M5），只读播放快照，不改播放器。

### 改颜色 / 字体

只改 `lib/app/theme/tokens.dart` 和 `theme_builder.dart`。不要在页面里写十六进制。

### 加一个平台能力（iOS 前置）

在 `lib/core/platform/` 加接口 → Android 实现 → iOS 实现。业务层只依赖接口，
禁止在页面里写 `Platform.isAndroid`。

## 6. 调试

- **真机**：手机开开发者选项 → USB 调试，`adb devices` 能看到设备后
  `dart run tool/dev.dart run`。
- **无设备**：`dart run tool/dev.dart preview` 用 Chrome 看布局；播放器相关功能
  仍然需要真机。
- **日志**：`flutter logs` 或在 IDE 的 Run 面板；错误统一走 `AppException.userMessage`。
- **界面溢出**：`flutter test` 会在 390×844 的手机尺寸下跑冒烟测试，溢出会直接失败。

### 常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 首次构建十几分钟 | Gradle 下载 AGP / SDK 组件 | 正常，第二次会快；保持网络稳定 |
| `Multiple adb binaries found` | 机器上有两份 platform-tools | 统一用 `flutter config --android-sdk` 指定的那份 |
| 分析提示 material.dart 已废弃 | Flutter 3.50 过渡期 | 已在 `analysis_options.yaml` 屏蔽，等官方迁移 |
| 装 APK 提示未知来源 | 侧载 | 手机设置里允许该来源安装 |
| 中文显示成方块 | 模拟器缺中文字体 | 用真机，或换带中文字体的系统镜像 |

## 7. 构建与发布

### 生成签名（只做一次）

```bash
keytool -genkey -v -keystore android/earhaven-release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 -alias earhaven
```

在 `android/key.properties` 写入（**该文件已被 gitignore**）：

```properties
storeFile=earhaven-release.jks
storePassword=***
keyAlias=earhaven
keyPassword=***
```

`android/app/build.gradle.kts` 里读取它并配置 `signingConfigs.release`。
仓库里只保留 `key.properties.example`。

### 打包

```bash
dart run tool/dev.dart build --split
```

产物在 `dist/`，命名带版本号。

### 发版

1. 更新 `pubspec.yaml` 的 `version` 与 `CHANGELOG.md`。
2. 提交并打 tag：`git tag v0.1.0 && git push --tags`。
3. GitHub Release 上传 `dist/` 里的 APK。
4. iOS 需要 macOS + Xcode，另行处理。

## 8. 仓库卫生

### 已经在 `.gitignore` 里屏蔽

- 签名与密钥：`android/key.properties`、`*.jks`、`*.keystore`、`*.p12`、`*.mobileprovision`、`.env*`
- 本机配置：`local.properties`、`android/.gradle/`、`ios/Pods/`、`ios/Flutter/ephemeral/`
- 构建产物：`build/`、`dist/`、`*.apk`、`*.aab`、`*.ipa`、`coverage/`
- 生成物：`.dart_tool/`、`.metadata`、`.flutter-plugins*`
- 编辑器与系统：`.idea/`、`*.iml`、`.vscode/`、`.DS_Store`
- 项目内部数据：`.workbuddy/`、`*.log`

`.metadata` 已移出版本控制：它记录本机的 Flutter 迁移状态，每台机器各自生成，提交上来只会在升级时制造无意义 diff。

### 提交前自查

```bash
git ls-files | grep -Ei '\.apk$|\.aab$|\.jks$|\.keystore$|local\.properties|^\.env|\.metadata$'
```

没有输出才干净。

### 已经误提交了怎么办

```bash
git rm --cached <文件>
git commit -m "chore: 移除不应提交的 <文件>"
```

文件仍留在本地，只是不再被 Git 跟踪。**如果提交过密钥，必须立即作废并重新生成**——光删文件没用，历史里还能翻到。

## 9. 提交规范

- 前缀：`feat:` / `fix:` / `refactor:` / `docs:` / `chore:` / `test:`。
- 一个 PR 只做一件事；提交前跑 `dart run tool/dev.dart check`。
- 不提交：签名文件、`local.properties`、NAS 地址、账号密码、个人音频。
- 大改在 `docs/adr/` 记半页“为什么”。
