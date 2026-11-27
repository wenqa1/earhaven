import 'package:flutter_test/flutter_test.dart';
import 'package:nightwhisper/features/settings/domain/appearance.dart';

void main() {
  group('AppearanceState', () {
    test('默认是列表流、文库气质、深色', () {
      const AppearanceState state = AppearanceState();

      expect(state.homeLayout, HomeLayout.list);
      expect(state.temperament, AppTemperament.library);
      expect(state.themeMode, AppThemeMode.dark);
    });

    test('copyWith 只改指定字段', () {
      const AppearanceState state = AppearanceState();
      final AppearanceState next = state.copyWith(
        homeLayout: HomeLayout.cards,
      );

      expect(next.homeLayout, HomeLayout.cards);
      expect(next.temperament, state.temperament);
      expect(next.themeMode, state.themeMode);
    });

    test('值相同则相等，可被 Riverpod 正确去重', () {
      const AppearanceState a = AppearanceState(homeLayout: HomeLayout.cards);
      const AppearanceState b = AppearanceState(homeLayout: HomeLayout.cards);

      expect(a, b);
      expect(a.hashCode, b.hashCode);
    });
  });
}
