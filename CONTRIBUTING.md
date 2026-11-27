# 参与贡献

## 开发环境

- Flutter 3.50.1（Dart 3.14）
- Android SDK 36 / build-tools 36.0.0
- JDK 21

```bash
flutter pub get
flutter analyze
flutter test
flutter run
```

## 代码约定

1. **按功能分包**：新功能加在 `lib/features/<name>/`，内部再分 `domain / data / presentation`。
2. **依赖方向**：`presentation → domain ← data`。功能之间只通过 `domain` 接口调用。
3. **domain 不依赖 Flutter**（不可变注解除外），保证可单测、可抽包。
4. **颜色字号只来自 `app/theme/tokens.dart`**，页面禁止硬编码颜色。
5. **错误用类型**：不要用 `e.toString().contains('401')` 判断。
6. **数据库改动必须带迁移和迁移测试**。
7. **布局只摆插槽，皮肤只换视觉**，都不许碰播放逻辑。

## 提交

- 提交信息用中文或英文均可，建议 `feat:` / `fix:` / `refactor:` / `docs:` 前缀。
- 一个 PR 只做一件事。
- 提交前必须通过 `flutter analyze` 与 `flutter test`。

## 不做什么

- 不接入任何在线音乐平台或内容源
- 不做社交、评论、会员
- 不提交签名文件、NAS 地址、账号密码
