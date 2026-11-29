import 'package:earhaven/app/app.dart';
import 'package:earhaven/features/home/application/home_providers.dart';
import 'package:earhaven/features/home/domain/home_library.dart';
import 'package:earhaven/features/library/application/library_providers.dart';
import 'package:earhaven/features/library/domain/library_repository.dart';
import 'package:earhaven/features/settings/application/appearance_controller.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  testWidgets('手机尺寸下启动、切 Tab、切布局都不崩', (WidgetTester tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    SharedPreferences.setMockInitialValues(<String, Object>{});
    final SharedPreferences prefs = await SharedPreferences.getInstance();

    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          sharedPreferencesProvider.overrideWithValue(prefs),
          homeLibraryProvider.overrideWith(
            (ref) => Stream.value(const HomeLibrarySnapshot()),
          ),
          for (final view in LibraryView.values)
            libraryGroupsProvider(view).overrideWith((ref) => Stream.value([])),
        ],
        child: const EarhavenApp(),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('耳畔'), findsOneWidget);

    Finder navLabel(String label) => find.descendant(
      of: find.byKey(const ValueKey('mobile-navigation')),
      matching: find.text(label),
    );

    await tester.tap(navLabel('资料库'));
    await tester.pumpAndSettle();
    expect(find.text('还没有博主'), findsOneWidget);

    await tester.tap(navLabel('设置'));
    await tester.pumpAndSettle();
    expect(find.text('首页布局'), findsOneWidget);

    await tester.tap(find.text('卡片'));
    await tester.pumpAndSettle();

    await tester.tap(navLabel('首页'));
    await tester.pumpAndSettle();
    expect(find.text('发现'), findsOneWidget);
  });
}
