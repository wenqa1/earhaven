import 'package:earhaven/app/app.dart';
import 'package:earhaven/app/router.dart';
import 'package:earhaven/features/settings/application/appearance_controller.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  testWidgets(
    'settings change the rendered palette and keep the selected tab on resize',
    (tester) async {
      tester.view.devicePixelRatio = 1;
      tester.view.physicalSize = const Size(390, 844);
      addTearDown(tester.view.resetDevicePixelRatio);
      addTearDown(tester.view.resetPhysicalSize);
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      appRouter.go('/settings');
      await tester.pumpWidget(
        ProviderScope(
          overrides: [sharedPreferencesProvider.overrideWithValue(prefs)],
          child: const EarhavenApp(),
        ),
      );
      await tester.pumpAndSettle();
      final cloud = find.text('云村');
      Color accent() => Theme.of(tester.element(cloud)).colorScheme.primary;
      final original = accent();
      await tester.tap(cloud);
      await tester.pumpAndSettle();
      expect(accent(), isNot(original));
      expect(prefs.getString('appearance.temperament'), 'cloud');
      final cloudColor = accent();
      await tester.tap(find.text('夜航'));
      await tester.pumpAndSettle();
      expect(accent(), isNot(cloudColor));
      await tester.ensureVisible(find.text('浅色'));
      await tester.tap(find.text('浅色'));
      await tester.pumpAndSettle();
      expect(
        appRouter.routerDelegate.currentConfiguration.uri.path,
        '/settings',
      );
      expect(
        Theme.of(
          tester.element(find.byKey(const ValueKey('mobile-navigation'))),
        ).brightness,
        Brightness.light,
      );

      tester.view.physicalSize = const Size(960, 720);
      await tester.pumpAndSettle();
      expect(
        tester
            .widget<NavigationRail>(find.byType(NavigationRail))
            .selectedIndex,
        2,
      );
      expect(find.byKey(const ValueKey('mobile-navigation')), findsNothing);
      tester.view.physicalSize = const Size(390, 844);
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('mobile-navigation')), findsOneWidget);
      expect(
        appRouter.routerDelegate.currentConfiguration.uri.path,
        '/settings',
      );
      expect(tester.takeException(), isNull);
    },
  );
}
