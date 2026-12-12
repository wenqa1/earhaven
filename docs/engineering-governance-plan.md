# 静听 / EarHaven 工程治理计划

本计划整理九项待处理问题，定义每项的范围、验收方式和交付批次。执行顺序按依赖关系排布：低风险清理先做，身份迁移和巨型文件拆分在后。

## 背景与已核实的事实

以下结论均来自当前 `main`（`9f81bdc`）的实际代码检查，不是推测。

| 事实 | 证据 |
| --- | --- |
| `applicationId` 仍是 `com.pcxx.earhaven.lastwave` | `native/android/app/build.gradle.kts:238` |
| Kotlin 命名空间仍是 `com.lastwave.app`，873 个文件位于 `com/lastwave/` 路径下 | `native/android/app/build.gradle.kts:191`、`git ls-files` |
| 全仓库 908 个文件含 `lastwave` 字样，其中 903 个在 `native/android/app` | `git grep -il` |
| 31 个文件带 `Copyright (C) 2026 LastWave Authors` GPL 头 | `git grep -l` |
| Discord 模块实际从未启用：`APPLICATION_ID = ""`，`isConfigured()` 恒为 false | `presence/DiscordPresence.kt:79,121` |
| Discord 偏好默认 ON，但设置界面没有任何入口消费 `discordPresenceEnabled` | `SettingsViewModel.kt:252` 无引用方 |
| Lint 门禁形同虚设：`abortOnError = false`、`ignoreWarnings = true`，报告里 1059 条 Error 级诊断 | `app/build.gradle.kts:428-432`、CI 报告 `lint-results-debug.xml` |
| 中文资源曾分裂为 `values-zh` 与 `values-zh-rCN`（后者缺 57 条），PR #59 已删除 `values-zh-rCN`；但两套共有键 1429/1431 取值相同，`values-zh` 本身也是机翻 | `res/values-zh*/strings.xml`、PR #59 |
| 机翻"寻求倒带"存在于两套中文资源中，PR #59 后才在 `values-zh` 修正为"快退" | PR #59 diff、`res/values-zh/strings.xml` |
| Android 会优先命中 `values-zh` 而非 `values-zh-rCN`（`values-zh` 是 `zh` 的通用匹配） | Android 资源限定符规则 |
| 唯一的 0 字节文件：`data/addon/sedXzeBMg`，从上游导入时带入，无任何引用 | `git log` + `git grep` 无命中 |
| Flutter 遗留：根目录 `lib/` `test/` `integration_test/` `ios/` `android/` `tool/` `drift_schemas/` 共 161 个文件 | `git ls-files` |
| CI 规则集迁移未完成：规则集仍要求 `Flutter checks`，`ci.yml` 用一个转交 job 假装兼容 | `.github/workflows/ci.yml` 末段、ruleset `28284004` |
| 仓库无 release、无 tag | `gh release list` / `gh api .../tags` |

## 关键决策

1. **包身份彻底换成 `com.pcxx.earhaven`**（applicationId + namespace + Kotlin 包路径全部重命名）。仓库无 release/tag，覆盖升级风险可接受。
2. **彻底删除 Discord 模块**，而不是关闭开关。设置界面本就没有入口，删除的是死代码。
3. **巨型文件先拆 3000 行以上的**，`MusicPlayer.kt`（10007 行）分批处理。
4. **GPL 版权声明保留**。GPL-3.0 要求保留版权与许可声明，删除上游署名会构成许可证违规。目标是消除"用户能看出是换牌"的**用户可见**痕迹，而不是抹去上游来源。
5. **许可证取舍（T6.5）走"保留上游版权行 + 加修改声明"的折中合规方案**（已定）。31 个带 GPL 头的文件保留 `Copyright (C) 2026 LastWave Authors`，加修改声明，并补齐 GPL-3.0 §5(a)、§5(d) 两项当前缺失的合规要求。**不**走"彻底重做文件头、改版权人"的路线——评审已判定该路线不合规（GPL 是许可不是版权转让；上游有 55 位贡献者，wenqa1 在上游 0 提交，无权把版权人改成自己）。

## 交付批次

每批一个独立 PR，PR 之间不交叉，方便逐个审阅和回退。

| 批次 | 主题 | 依赖 | 风险 |
| --- | --- | --- | --- |
| B1 | 仓库卫生：0 字节文件、Flutter 遗留清理 | 无 | 低 |
| B2 | 中文资源统一 | 无 | 低 |
| B3 | Discord 模块彻底删除 | 无 | 中 |
| B4 | Lint 门禁实装 | B1 | 中 |
| B5 | CI 规则集迁移收尾 | B4 | 中 |
| B6 | 包身份与品牌重命名 | B3 | 高 |
| B7 | 巨型文件拆分 | B6 | 高 |

B6 放在 B3 之后，是因为包路径重命名会重写 873 个文件的路径，同时删掉 Discord 会让重命名后的 diff 更容易审阅。

---

## B1 · 仓库卫生

### 任务

- **T1.1 删除 0 字节文件** `native/android/app/src/main/java/com/lastwave/app/data/addon/sedXzeBMg`。确认 `AddonClient.kt` 不依赖它（同目录下的 `HybridCenc.kt` 等均无引用）。
- **T1.2 删除 Flutter 遗留**。移除根目录 `lib/` `test/` `integration_test/` `ios/` `android/` `tool/` `drift_schemas/`、`pubspec.yaml`、`pubspec.lock`、`analysis_options.yaml`、`build.yaml`（161 个文件）。
  - `assets/branding/app-icon.png` **保留**：`DiscordPresence.kt:116` 与 `docs/rebuild-plan.md` 引用它（Discord 部分在 B3 删除，但 B1 先于 B3，需在 B3 后复查该引用；本次先保留文件避免连带改动）。
  - `CHANGELOG.md` 里的 Flutter 里程碑记录**保留**，那是发布历史不是遗留代码。
- **T1.3 清理 `.gitignore` 的 Flutter 段**（`.dart_tool/`、`ios/Flutter/ephemeral/` 等 10 行）与 `docs/DEVELOPMENT.md`、`docs/README.md`、`CONTRIBUTING.md`、`docs/work-tasks/*` 中指向 Flutter 根目录的表述，改为指向 `native/android` / `native/ios`。
- **T1.4 `docs/work-tasks/` 归档**。`MASTER-TASKLIST.md`、`00-baseline.md` ~ `10-post-release.md` 共 13 个文件首行已自述"历史归档…不作为当前原生工程的执行清单"，但仍以"总任务清单"命名、占据 README 索引。整体迁到 `docs/archive/work-tasks/`，在 `docs/README.md` 注明归档。

### 验收

- `git ls-files` 中不存在 0 字节文件。
- `git ls-files` 中不存在 `pubspec.*`、`analysis_options.yaml`、`build.yaml`、`lib/`、`integration_test/`。
- `grep -rn "flutter" README.md CONTRIBUTING.md docs/*.md` 只剩历史归档目录的显式声明。
- `.github/scripts/review` 的 54 个单测仍然通过。

---

## B2 · 中文资源统一

### 任务

- **T2.1 删除 `res/values-zh-rCN/`**（3 个文件：`strings.xml`、`local_organization.xml`、`moods_screen.xml`）。Android 在 `zh-CN` 设备上会优先匹配更具体的 `values-zh-rCN`，删除后统一回落到完整的 `values-zh`。**已于 PR #59 完成**。
  - **同步改 `app/build.gradle.kts:245` 的 `resourceConfigurations.addAll(listOf("en", "zh", "zh-rCN"))`**：注释写明"Keep packaging and Lint on the same supported locales"，这一列表必须与实际资源目录一致。删掉 `values-zh-rCN` 后要移除 `"zh-rCN"`（改为 `listOf("en", "zh")`），否则资源明确清单里声明了一个已不存在的 locale，Lint 的 `MissingTranslation`/资源检查会与目录状态不一致。`zh-rCN` 仍会被 `zh` 的通配匹配覆盖，不影响简体中文设备的显示。PR #59 已一并改为 `listOf("en", "zh")`（现位于 `build.gradle.kts:246`）。
- **T2.2 校验 `values-zh` 覆盖度**。确认 `values-zh` 相对 `values/strings.xml` 的键集合一致（PR #59 后两者均为 1488 条 `<string>`）。逐条核对，缺的补齐，多余的标注。
- **T2.3 修正 `values-zh` 自身的机翻残留**。PR #59 核实：`values-zh` 与 `values-zh-rCN` 共有的 1431 个键中 1429 个取值逐字相同（含"寻求倒带"/"向前寻求"），且存在"你的/您的"混用等机翻痕迹——**`values-zh` 本身并非人工译本**，需整份抽查（`player_seek_*`、`feed_genre_*`、`autoeq_*`、`ge_*`、`pl_filter_*` 等）并修正。
- **T2.4 加 CI 校验**：新增 `.github/scripts/review/` 下的资源检查，禁止出现 `values-zh-rCN`，并校验各 locale 的键集合与英文基线一致（缺失或多余都报错）。接入 `ci_checks.py scope` 之后的独立 job。
- **T2.5 同步 `AppLanguage`**。`AppLanguage.kt` 里 `CHINESE_SIMPLIFIED("zh-CN")` 保持不变——BCP-47 tag 不变，只是资源目录合并。

### 验收

- `ls native/android/app/src/main/res | grep zh` 只输出 `values-zh`（PR #59 已满足）。
- `app/build.gradle.kts` 的 `resourceConfigurations` 为 `en`、`zh`，与资源目录一致。
- CI 资源检查在故意破坏时失败，在正确时通过。
- 中文界面抽查：设置页、播放器快退/快进按钮显示"快退"/"快进"而非"寻求倒带"/"向前寻求"。

---

## B3 · Discord 模块彻底删除

### 任务

- **T3.1 删除 AIDL 与实现**：
  - `native/android/app/src/main/java/com/discord/socialsdk/rpc/`（3 个文件：`IDiscordRpcCallback.java`、`IDiscordRpcConnection.java`、`IDiscordRpcService.java`）
  - `native/android/app/src/main/java/com/lastwave/app/presence/`（5 个文件：`DiscordPresence.kt`、`DiscordPresenceManager.kt`、`DiscordPresencePreferences.kt`、`DiscordIpcTransport.kt`、`DiscordTransport.kt`）
- **T3.2 删除测试** `native/android/app/src/test/java/com/lastwave/app/presence/DiscordPresenceTest.kt`。
- **T3.3 清理调用方**：
  - `LastWaveApplication.kt:47,145-146`（`discordPresenceManager` 注入与 `start()` 调用）
  - `MainActivity.kt:68,255`（`onAppForegrounded()` 调用）
  - `MusicPlaybackService.kt:133,692-708`（`onTaskRemoved` / `clearOnRemoval` 调用）
  - `SettingsViewModel.kt:144,252-259`（`discordPresencePreferences` 注入与 `setDiscordPresenceEnabled`）
- **T3.4 清理 `AndroidManifest.xml:36-43`** 的 `<queries>` 块（Discord service intent 与 4 个包声明）。
- **T3.5 清理字符串**：17 个 locale 目录里的 `set_discord_title`、`set_discord_on`、`set_discord_off`、`set_discord_support`、`set_discord_support_sub`（共 85 条）。
- **T3.6 清理 `assets/branding/app-icon.png` 引用**：B1 保留了该文件，B3 后需复查 `DiscordPresence.kt:116` 已删除，若无其他引用则删除该图片并同步 `docs/rebuild-plan.md` 的说明。

### 验收

- `git grep -in "discord"` 在 `native/` 下零命中。
- `git grep -n "discordPresence\|DiscordPresence"` 在 `native/` 下零命中。
- 单元测试通过。

---

## B4 · Lint 门禁实装

### 问题

当前 `app/build.gradle.kts:428-432`：

```kotlin
lint {
    checkReleaseBuilds = false
    abortOnError = false
    ignoreWarnings = true
}
```

三者叠加使 Lint 从不阻断构建。CI 里的 `ci_checks.py lint` 只在 Error 级**且分类为 Security** 时失败（`lint_report()` 里的 `security` 判断），而实际报告里 1059 条 Error 中 **0 条**属于 Security 分类——全是 `Correctness`。于是 CI 长期"通过"，实际积压了 1059 条错误级诊断。

诊断分布：

| 规则 | 条数 | 主要位置 |
| --- | --- | --- |
| `UnsafeOptInUsageError` | 693 | Media3 `UnstableApi` 未标注 |
| `RestrictedApi` | 234 | 跨 library group 调用（`androidx.core`、`com.google.android.material`） |
| `UseAppTint` | 47 | `widget_wave_library*.xml` 用 `android:tint` 而非 `app:tint` |
| `LocalContextGetResourceValueCall` | 40 | 主题构建 |
| `NewApi` | 20 | API 30+ 调用，minSdk 29 |
| `Orientation` | 9 | 布局方向锁定 |
| 其他 | 16 | `StateFlowValueCalledInComposition`、`NonObservableLocale`、`MissingQuantity`、`MissingClass` 等 |

### 任务

- **T4.1 修 `lint` 配置**：`abortOnError = true`、`ignoreWarnings = false`、`checkReleaseBuilds = true`，加 `warningsAsErrors = true`。
- **T4.2 逐条清理 1059 条 Error**：
  - `UnsafeOptInUsageError`（693）：在受影响文件加 `@OptIn(UnstableApi::class)`。这一条横跨 `NativeProcessingAudioSink.kt`(273)、`Md3SchemeBuilder.kt`(222)、`NativePcmAudioProcessor.kt`(74)、`Media3WaveformDecoder.kt`(73)、`ChunkedRangeDataSource.kt`(50)、`CapturingAudioSink.kt`(40) 等 20+ 个文件。
  - `RestrictedApi`（234）：`Md3SchemeBuilder.kt` 里对 `com.google.android.material` 动态取色的直接调用改为官方公开 API；`ComponentActivity.dispatchKeyEvent` 的跨 group 调用改为子类覆写。
  - `UseAppTint`（47）：`widget_wave_library.xml`、`widget_wave_library_compact.xml` 等布局的 `android:tint` 改为 `app:tint`。
  - `NewApi`（20）：`ExitReasonReader.kt` 等补 `@RequiresApi` 或加版本分支。
  - `Orientation`（9）：解除布局方向锁定，改用可自适应方案。
  - 其余逐条修或按需 `baseline`。
- **T4.3 用 `lint.xml` 固定例外**：确属误报或无法修复的条目进 `app/lint.xml`，逐条写明理由，禁止整类忽略。
- **T4.4 强化 CI 门禁**：改 `ci_checks.py` 的 `lint_report()`，从"只看 Security 类 Error"改为"**任何 Error 级诊断都失败**"，Security 类另行单独报告。同步更新 `tests/test_ci_checks.py` 的用例。

### 验收

- `./gradlew :app:lintDebug` 在 `abortOnError = true` 下成功。
- CI 上 `lint-results-debug.xml` 的 Error 数为 0。
- 故意引入一个 Error 级诊断，CI 失败。

---

## B5 · CI 规则集迁移收尾

### 问题

`.github/workflows/ci.yml` 末段有一个 `ruleset-compatibility` job，名字叫 `Flutter checks`，实际只是 `test "$RESULT" = success` 转交 `Native checks` 的结论。规则集 `28284004` 仍要求两个 context：`Flutter checks` 和 `Secret scan`。而 `docs/github-pr-policy.md` 写明目标门禁是 `Native checks` + `Secret scan` + `EarHaven / review policy`——第三个已经在产生状态（PR #49 上可见 `EarHaven / review policy` pass），但规则集还没要求它。

### 任务

- **T5.1 删掉 `ruleset-compatibility` job** 和 `ci.yml` 里 `Flutter checks` 这层转交。
- **T5.2 更新规则集**：把 `required_status_checks` 从 `["Flutter checks", "Secret scan"]` 改为 `["Native checks", "Secret scan", "EarHaven / review policy"]`。这属于仓库保护规则变更，需维护者本人操作。
- **T5.3 更新 `docs/github-pr-policy.md` 与 `docs/github-maintenance.md`**：删掉所有"Flutter checks 是兼容状态名""切换前先在测试 PR 上验证"的过渡说明，改为记录迁移已完成。
- **T5.4 核对 `review_paths.py` 与 `ci_checks.py`**：`platform_requested()` 里的 `native/` 前缀判定、`ci_checks.py` 里对 `native/android/gradlew` 的存在性检查已与新结构一致，无需改动，确认即可。
- **T5.5 检查 `dependabot.yml`**：只覆盖 `github-actions` 和 `native/android` 的 gradle 生态。确认 `native/ios` 无包管理依赖（纯 Xcode 工程）后保持现状；Flutter 遗留删除后确认无残留 ecosystem 配置。

### 验收

- `ci.yml` 中不再出现 `Flutter checks`。
- 规则集要求的三个 context 与实际产生的 check 名称完全一致（`gh api repos/wenqa1/earhaven/rulesets/28284004`）。
- 新开测试 PR，三个 check 正常产生并全绿。

---

## B6 · 包身份与品牌重命名

这是风险最高的一批。涉及 873 个文件路径 + 908 处内容。

### 任务

- **T6.1 Kotlin 包路径与命名空间重命名** `com.lastwave.app` → `com.pcxx.earhaven`：
  - `git mv native/android/app/src/main/java/com/lastwave/app native/android/app/src/main/java/com/pcxx/earhaven`（test / androidTest 同理）
  - 更新 649 个 `package` 声明与全部 `import com.lastwave.app.*`
  - `app/build.gradle.kts:191` 的 `namespace` 改为 `com.pcxx.earhaven`
  - `app/build.gradle.kts:238` 的 `applicationId` 改为 `com.pcxx.earhaven`
  - `AndroidManifest.xml:65` 的 `.LastWaveApplication` 改为 `.EarHavenApplication`
  - `AndroidManifest.xml:84` 的 `com.lastwave.app.playback.cast.LastWaveCastOptionsProvider` 改为新包路径
  - `AndroidManifest.xml:355-356` 的 `com.lastwave.app.ACTION_CANCEL_DOWNLOAD` / `ACTION_RECONNECT_DOWNLOAD` 改为新包路径
  - `proguard-rules.pro` 的 `com.lastwave.app.**` 规则全部替换
  - **JNI 符号表同步改（易漏，漏了就运行时崩）**：C++ 侧有 **55 处** `Java_com_lastwave_*` 硬编码旧包路径（`git grep -c "Java_com_lastwave_" -- native/android/app/src/main/cpp` 核对：`NativeBridge.cpp` 38、`DirectOutputBridge.cpp` 11、`ParametricEqBridge.cpp` 7、`DsdJniBridge.cpp` 4、`SecretsBridge.cpp` 1，共 5 个文件）。JNI 按 `Java_<包名>_<类名>_<方法名>` 精确匹配 `external fun`，Kotlin 侧包名一改、这些符号不改，调用时即抛 `UnsatisfiedLinkError`（"No implementation found for …"）。必须与包重命名放在**同一个 commit** 里，55 处 `Java_com_lastwave_app_…` 全部改为 `Java_com_pcxx_earhaven_…`。注意 `NativeSecrets.kt` 这类加载点：`System.loadLibrary` 失败被 `catch` 吞掉（`NativeSecrets.kt:41`），而 `loadSecret` 的解密异常同样被 `catch (t: Throwable) { null }`（`NativeSecrets.kt:32-34`）吞成 `null`——`UnsatisfiedLinkError` 不会让应用启动崩溃，而是悄悄退化为"密钥读取失败"，难以发现。验收必须正反双向核对：每条 Kotlin `external fun` 都能在 C++ 里找到对应的新符号名，`git grep "Java_com_lastwave_"` 零命中；并在真机上确认无损播放/密钥读取功能正常，而不只是 CI 编译通过。
  - `cpp/` 的 `namespace lastwave::audio` 等 C++ 命名空间同步调整（纯 C++ 内部命名空间，与 JNI 符号无关，但同批一起改以免残留）
  - **`baseline-prof.txt` 路径为 `native/android/app/src/main/baseline-prof.txt`**，8 行 `com/lastwave/app/...`（`MainActivity`、`MainShellActivity`、`LastWaveApplication`、`ui/**`、`playback/MusicPlayer**`、`playback/MusicPlaybackService**`、`data/artwork/**`、`Lcom/lastwave/app/ui/**;`）全部替换为新包路径。漏改不会崩溃，但 baseline profile 静默失效，启动性能回归。
  - **`native/android/compose_compiler_config.conf`**（注意在 `app/` 之外，与 `build.gradle.kts` 同级）：第 7–11 行 5 个具体类与第 13–17 行 5 个通配条目共 10 行 `com.lastwave.app`，全部替换为新包路径。这是 Compose 编译器的稳定性配置文件，包名对不上时这些类会被当作 unstable，引发多余重组（性能问题，不报错），同样必须同批改。
- **T6.2 类名与常量重命名**：
  - `LastWaveApplication` → `EarHavenApplication`
  - `LastWaveNavHost` → `EarHavenNavHost`、`LastWaveTheme` → `EarHavenTheme`
  - `LastWaveCastOptionsProvider` → `EarHavenCastOptionsProvider`
  - `settings_lastwave_theme` 字符串键 → `settings_earhaven_theme`（17 个 locale 同步）
  - `ThemePreferences` 的 `LASTWAVE_THEME` / `lastWaveTheme` / `setLastWaveTheme` → `EARHAVEN_THEME` / `earHavenTheme` / `setEarHavenTheme`
  - `ThemeRepository` 的 `isLastWaveTheme` → `isEarHavenTheme`
  - DataStore 键 `lw_lastwave_theme` → `lw_earhaven_theme`（**读旧键做一次迁移**，否则升级用户丢设置）
  - `LEGACY_DOWNLOAD_FOLDER = "LastWave"` → `"EarHaven"`，**保留对旧目录名的兼容读取**
- **T6.3 日志与偏好名**：
  - 12 处 `Log.i("LastWaveAddonHttp")` 等日志 tag → `EarHavenAddonHttp` 等
  - `PLAYBACK_PREFERENCES_NAME = "lastwave_playback_session"` → `"earhaven_playback_session"`，同步 `backup_rules.xml` / `data_extraction_rules.xml` 的 3 处 exclude 路径，**保留对旧 prefs 文件的读取**
  - `AppLanguage.SYNC_FILE = "lastwave_locale_prefs"` → `"earhaven_locale_prefs"`，同样保留旧文件读取
- **T6.4 用户可见文案中的 LastWave 残留**：遍历 17 个 locale 的 `strings.xml`，把 `settings_lastwave_theme` 的显示值统一为"静听经典配色"/"EarHaven Classic"（已经是了），清除其他 `LastWave` 字样（当前仅 `values-*/strings.xml` 的 `settings_lastwave_theme` 键名）。
- **T6.5 GPL 许可证合规：保留上游版权行 + 加修改声明**（方案已定，为折中合规路线）：
  - **保留**31 个文件（15 个 `cpp/*.cpp|*.h` + 11 个 `playback/*.kt` + 5 个 `presence/*.kt`）的 `Copyright (C) 2026 LastWave Authors` 头**原样不动**。这既是法律要求，也恰好是"来源可追溯"的正面证据。
  - **每个文件加一行修改声明**：`Modifications: <简述> 2026-12`。简述写清对该文件做了什么（如 `Modifications: renamed package to com.pcxx.earhaven 2026-12`；C++ 侧如 `Modifications: renamed JNI entry symbols to Java_com_pcxx_earhaven_* 2026-12`）。
  - **把 `This file is part of LastWave` 改为 `Originally part of LastWave, modified for EarHaven`**（31 个文件全部含这一行）。
  - **补齐 GPL-3.0 §5(a)（修改文件须有显著修改声明及日期）**：当前 31 个文件**0 个**有修改+日期声明，属于不合规，B6 改完即失效，必须同批补上。
  - **补齐 GPL-3.0 §5(d)（分发物须随附许可证副本与法律声明）**：当前只有 `SettingsScreen.kt:2249` 一个 "Source Code" 链接（指向仓库 URL），**缺完整法律声明**——既没有"本程序按 GPL-3.0 分发、不附带任何担保"的声明，也没有指向应用内可读的许可证全文。需在设置页"关于"区块加入：程序名/版本、版权声明（含上游 LastWave Authors）、GPL-3.0 分发声明与无担保声明、指向源码获取处（现有链接即可）、许可证全文入口（把 `LICENSE` 内置为可滚动页面或资源）。
  - **不做的事**：不走"彻底重做文件头 / 改版权人"。评审已判定不合规——GPL 是**许可**不是**版权转让**，改 `Copyright` 行为自己的名字是虚假归属；上游有 55 位贡献者、wenqa1 在上游 0 提交，没有任何权利把版权人改成 EarHaven 相关方。
  - `presence/*.kt` 被 B3（T3.1）整体删除后只剩 26 个文件需要处理；若 B6 在 B3 之后执行，以 `git grep -l "Copyright (C) 2026 LastWave Authors"` 的实际结果为准。
  - **完成状态（PR #__PR_NUMBER__）**：以 B3 后的实际文件集为准，共 **27 个**文件（26 个原有文件 + 新增的 `playback/SleepFade.kt`）。27 个文件均保留 `Copyright (C) 2026 LastWave Authors` 原文，逐文件加入 `Modifications: <实际修改> 2026-12`，并把 `This file is part of LastWave` 改为 `Originally part of LastWave, modified for EarHaven`。设置页「关于」新增版权、GPL-3.0-only 分发与无担保声明，以及 `assets/licenses/GPL-3.0.txt` 的滚动全文入口；README 致谢与上游署名未改动。
- **T6.6 README 与文档的致谢段**：`README.md:66` 的"感谢 LastWave Native 项目及其贡献者"**保留**。GPL-3.0 的归属要求需要它。
- **T6.7 iOS 侧对齐**：iOS 已是 `com.pcxx.earhaven.ios`，与 Android 新的 `com.pcxx.earhaven` 不冲突，无需改动。

### 验收

- `git grep -in "lastwave" -- native/` 只剩 GPL 版权头、C++ 命名空间残留（若 T6.1 未改完）、以及刻意保留的兼容读取常量。
- `git grep -rn "com\.lastwave\." -- .` 零命中（含 `compose_compiler_config.conf`）。
- `git grep -n "Java_com_lastwave_"` 零命中；每条 Kotlin `external fun` 在 C++ 中都有对应新符号。
- 31 个 GPL 文件头保留 `Copyright (C) 2026 LastWave Authors`，且每个都有 `Modifications: … 2026-12` 行、均有 `Originally part of LastWave, modified for EarHaven`；`git grep -L "Modifications:" -- $(git grep -l "Copyright (C) 2026 LastWave Authors" | grep -v docs/)` 为空。
- 设置页可看到 GPL-3.0 法律声明与许可证全文入口（§5(d)）。
- APK 的 `applicationId` 为 `com.pcxx.earhaven`；`aapt dump badging` 确认。
- 全量单测通过。

---

## B7 · 巨型文件拆分

### 目标

先拆 3000 行以上的文件；`MusicPlayer.kt` 分批处理。

| 文件 | 行数 | 目标 |
| --- | --- | --- |
| `playback/MusicPlayer.kt` | 10007 | 分批降到 3000 行以内 |
| `ui/settings/SettingsScreen.kt` | 3266 | 拆成多个 section 文件 |
| `data/music/InnerTubeMusicApi.kt` | 3246 | 按 API 域拆分 |
| `ui/playlist/LocalMusicHub.kt` | 3129 | 按子组件拆分 |
| `ui/player/FullPlayer.kt` | 2154 | 保持（<3000） |
| `data/download/TrackDownloadManager.kt` | 1979 | 保持（<3000） |
| `ui/settings/SettingsSearchIndex.kt` | 1877 | 保持（<3000） |

### 任务

- **T7.1 `MusicPlayer.kt` 分批拆分**（建议顺序，每批一个 PR）：
  1. 队列操作（`playNext` / `addToQueue` / `appendTracksToQueue` / `replaceUpcoming` / `removeQueueItem` / `moveQueueItem` / `clearUpcoming` / `clearQueueKeepCurrent`）→ `MusicPlayerQueue.kt`
  2. 会话恢复（`restoreSessionIfNeeded`，9434 行起）→ `MusicPlayerSession.kt`
  3. 缓存预热（`warmLikelyPlays` / `cancelSearchResultWarm`）→ `MusicPlayerWarmup.kt`
  4. 播放控制（`play` / `playQueue` / `resume` / `pause` / `seekTo` / `previous` / `next`）→ `MusicPlayerControl.kt`
  5. 音量与音效（`setAppVolume` / `setPlaybackParameters` / `setSpeed` / `setPitch`）→ `MusicPlayerAudioParams.kt`
  - 每步用扩展函数或内部委托保持 `MusicPlayer` 的公开 API 不变，避免调用方（`MusicPlaybackService.kt`、`FullPlayer.kt`、各类 ViewModel）大面积改动。
- **T7.2 `SettingsScreen.kt` 拆分**：已是单个 `@Composable fun SettingsScreen`（391 行起），内部按设置分区拆成 `SettingsAppearanceSection.kt`（已存在）、`SettingsAccountSection.kt`、`SettingsPlaybackSection.kt`、`SettingsStorageSection.kt` 等独立文件。
- **T7.3 `InnerTubeMusicApi.kt` 拆分**：按职责拆成 `InnerTubeSearchApi.kt`、`InnerTubePlaylistApi.kt`、`InnerTubeStreamApi.kt`、`InnerTubeLibraryApi.kt`，共享 `InnerTubeMusicModels.kt`。
- **T7.4 `LocalMusicHub.kt` 拆分**：把 `LocalHeroHeader`、`LocalTabPillsRow`、`LocalTrackListRow`、`LocalSongGridRow`、`LocalSquareGridCard`、`LocalSourcesBottomSheet`、`BatchOfflinePlaylistSheet` 等独立 `@Composable`（文件内已有清晰边界，2027 行起）搬到 `ui/playlist/local/` 子目录。

### 验收

- 上述 4 个文件均 < 3000 行。
- 每批拆分后全量单测通过，且**行为不变**——拆分 PR 不夹带逻辑修改。
- 补充测试：拆分过程中发现的可测逻辑（如 `MusicPlayer` 队列排序、设置分区渲染）补单测。

---

## 风险与注意事项

1. **B6 无法在本地验证 Android 构建**。本机没有 JDK / Android SDK / Flutter（`java`、`flutter`、`dart` 均不在 PATH，`find` 也未找到 `java.exe`）。B6、B7 的验证依赖 GitHub CI。提交前应尽量做静态核对（`git grep` 零残留、包声明与目录一致）。
2. **B2 的资源合并需要真机或模拟器验证**。删除 `values-zh-rCN` 后简体中文设备上的实际显示效果必须在模拟器确认，不能只看 XML。
3. **B4 工作量最大**。1059 条诊断不是机械修复：`RestrictedApi` 的 234 条涉及跨 library group 访问 Google Material 的动态取色 API，需要换实现方式。建议单独开一个 PR 专攻这一类。
4. **B6 的 DataStore / SharedPreferences 键名迁移**是最容易出静默 bug 的地方。改名必须双读旧键，否则升级用户丢设置或丢播放位置。旧下载目录 `LastWave/` 同理。
5. **规则集变更（B5）需要维护者本人操作**，脚本无法代劳。
6. **Discord 删除后 `assets/branding/app-icon.png` 可能变成孤儿**，B3 结束时要复查。

## 任务清单（可直接转为 Issue）

| ID | 任务 | 批次 | 类型 | 规模 |
| --- | --- | --- | --- | --- |
| T1.1 | 删除 0 字节文件 `sedXzeBMg` | B1 | 清理 | XS |
| T1.2 | 删除 Flutter 遗留（161 个文件） | B1 | 清理 | M |
| T1.3 | 清理 `.gitignore` 与文档中的 Flutter 引用 | B1 | 清理 | S |
| T1.4 | `docs/work-tasks/` 归档到 `docs/archive/` | B1 | 清理 | S |
| T2.1 | 删除 `res/values-zh-rCN/` 并同步 `resourceConfigurations`（PR #59 已完成） | B2 | 修复 | S |
| T2.2 | 校验 `values-zh` 对英文基线的覆盖度 | B2 | 修复 | S |
| T2.3 | 修正 `values-zh` 的机翻残留 | B2 | 修复 | M |
| T2.4 | CI 增加资源一致性校验 | B2 | 增强 | M |
| T2.5 | 核对 `AppLanguage` 与资源合并的一致性 | B2 | 核对 | XS |
| T3.1 | 删除 Discord AIDL（3）与 presence（5）文件 | B3 | 清理 | S |
| T3.2 | 删除 Discord 单测 | B3 | 清理 | XS |
| T3.3 | 清理 4 个调用方（Application/Activity/Service/ViewModel） | B3 | 清理 | S |
| T3.4 | 清理 manifest 的 Discord `<queries>` 块 | B3 | 清理 | XS |
| T3.5 | 清理 17 个 locale 的 85 条 Discord 字符串 | B3 | 清理 | M |
| T3.6 | 复查并清理 `app-icon.png` 孤儿引用 | B3 | 清理 | XS |
| T4.1 | 修正 `lint {}` 配置为真门禁 | B4 | 增强 | XS |
| T4.2 | 清理 1059 条 Error 级诊断 | B4 | 修复 | XL |
| T4.3 | 建立 `lint.xml` 例外清单 | B4 | 增强 | S |
| T4.4 | `ci_checks.py` 门禁改为拒绝一切 Error | B4 | 增强 | S |
| T5.1 | 删除 `ruleset-compatibility` job | B5 | 清理 | XS |
| T5.2 | 更新规则集要求的三项 check | B5 | 增强 | S |
| T5.3 | 更新 PR 策略与维护文档 | B5 | 文档 | S |
| T5.4 | 核对 `review_paths.py` / `ci_checks.py` 与新结构一致 | B5 | 核对 | XS |
| T5.5 | 核对 `dependabot.yml` 覆盖范围 | B5 | 核对 | XS |
| T6.1 | `com.lastwave.app` → `com.pcxx.earhaven` 全量重命名（含 55 处 JNI 符号、baseline-prof、compose_compiler_config） | B6 | 重构 | XL |
| T6.2 | 类名 / 常量 / 字符串键去 LastWave 化 | B6 | 重构 | L |
| T6.3 | 日志 tag 与偏好文件名去 LastWave 化（含旧值兼容读） | B6 | 重构 | M |
| T6.4 | 清理用户可见文案中的 LastWave 残留 | B6 | 修复 | S |
| T6.5 | GPL 合规：保留上游版权行 + 修改声明 + §5(a)/§5(d) 补齐（PR #__PR_NUMBER__ 已完成） | B6 | 合规 | M |
| T6.6 | 保留 README 致谢（不改） | B6 | 合规 | XS |
| T6.7 | 核对 iOS 包名无需改动 | B6 | 核对 | XS |
| T7.1 | `MusicPlayer.kt` 分 5 批拆分 | B7 | 重构 | XL |
| T7.2 | `SettingsScreen.kt` 按设置分区拆分 | B7 | 重构 | L |
| T7.3 | `InnerTubeMusicApi.kt` 按 API 域拆分 | B7 | 重构 | L |
| T7.4 | `LocalMusicHub.kt` 按子组件拆分 | B7 | 重构 | L |
