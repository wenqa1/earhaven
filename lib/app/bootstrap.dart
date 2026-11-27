import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../features/settings/application/appearance_controller.dart';
import 'app.dart';

/// 启动入口：只做三件事——拿偏好、装依赖、起界面。
/// 任何耗时初始化（数据库、播放器）都在 M1 之后按需延迟，避免拖慢首帧。
Future<void> bootstrap() async {
  final prefs = await SharedPreferences.getInstance();

  runApp(
    ProviderScope(
      overrides: [sharedPreferencesProvider.overrideWithValue(prefs)],
      child: const NightWhisperApp(),
    ),
  );
}
