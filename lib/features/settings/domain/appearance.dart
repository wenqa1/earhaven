import 'package:flutter/foundation.dart';

/// 首页排版。三套共用同一份数据与组件，只决定"先看到什么"。
enum HomeLayout { list, immersive, cards }

/// 视觉气质。只换令牌，不改布局。
enum AppTemperament { library, cloud, night }

enum AppThemeMode { system, dark, light }

@immutable
class AppearanceState {
  const AppearanceState({
    this.homeLayout = HomeLayout.list,
    this.temperament = AppTemperament.library,
    this.themeMode = AppThemeMode.dark,
  });

  final HomeLayout homeLayout;
  final AppTemperament temperament;
  final AppThemeMode themeMode;

  AppearanceState copyWith({
    HomeLayout? homeLayout,
    AppTemperament? temperament,
    AppThemeMode? themeMode,
  }) {
    return AppearanceState(
      homeLayout: homeLayout ?? this.homeLayout,
      temperament: temperament ?? this.temperament,
      themeMode: themeMode ?? this.themeMode,
    );
  }

  @override
  bool operator ==(Object other) =>
      other is AppearanceState &&
      other.homeLayout == homeLayout &&
      other.temperament == temperament &&
      other.themeMode == themeMode;

  @override
  int get hashCode => Object.hash(homeLayout, temperament, themeMode);
}
