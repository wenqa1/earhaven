import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../domain/appearance.dart';

/// 由 bootstrap 覆盖为真实实例；测试里可覆盖为 mock。
final Provider<SharedPreferences> sharedPreferencesProvider =
    Provider<SharedPreferences>((Ref ref) {
      throw UnimplementedError('sharedPreferencesProvider 必须在启动时覆盖');
    });

final NotifierProvider<AppearanceController, AppearanceState>
appearanceProvider =
    NotifierProvider<AppearanceController, AppearanceState>(
      AppearanceController.new,
    );

class AppearanceController extends Notifier<AppearanceState> {
  static const String _kLayout = 'appearance.homeLayout';
  static const String _kTemperament = 'appearance.temperament';
  static const String _kThemeMode = 'appearance.themeMode';

  SharedPreferences get _prefs => ref.read(sharedPreferencesProvider);

  @override
  AppearanceState build() {
    return AppearanceState(
      homeLayout: _readEnum(
        HomeLayout.values,
        _prefs.getString(_kLayout),
        HomeLayout.list,
      ),
      temperament: _readEnum(
        AppTemperament.values,
        _prefs.getString(_kTemperament),
        AppTemperament.library,
      ),
      themeMode: _readEnum(
        AppThemeMode.values,
        _prefs.getString(_kThemeMode),
        AppThemeMode.dark,
      ),
    );
  }

  void setHomeLayout(HomeLayout layout) {
    if (layout == state.homeLayout) {
      return;
    }
    state = state.copyWith(homeLayout: layout);
    _prefs.setString(_kLayout, layout.name);
  }

  void setTemperament(AppTemperament temperament) {
    if (temperament == state.temperament) {
      return;
    }
    state = state.copyWith(temperament: temperament);
    _prefs.setString(_kTemperament, temperament.name);
  }

  void setThemeMode(AppThemeMode mode) {
    if (mode == state.themeMode) {
      return;
    }
    state = state.copyWith(themeMode: mode);
    _prefs.setString(_kThemeMode, mode.name);
  }
}

T _readEnum<T extends Enum>(List<T> values, String? stored, T fallback) {
  if (stored == null) {
    return fallback;
  }
  for (final T value in values) {
    if (value.name == stored) {
      return value;
    }
  }
  return fallback;
}
