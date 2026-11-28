import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../features/settings/application/appearance_controller.dart';
import '../features/settings/domain/appearance.dart';
import 'router.dart';
import 'theme/theme_builder.dart';

class EarhavenApp extends ConsumerWidget {
  const EarhavenApp({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final appearance = ref.watch(appearanceProvider);

    return MaterialApp.router(
      title: '耳畔',
      debugShowCheckedModeBanner: false,
      theme: buildLightTheme(appearance.temperament),
      darkTheme: buildDarkTheme(appearance.temperament),
      themeMode: appearance.themeMode.toMaterial(),
      routerConfig: appRouter,
      locale: const Locale('zh', 'CN'),
      supportedLocales: const [Locale('zh', 'CN'), Locale('en')],
      localizationsDelegates: const [
        GlobalMaterialLocalizations.delegate,
        GlobalWidgetsLocalizations.delegate,
        GlobalCupertinoLocalizations.delegate,
      ],
    );
  }
}

extension on AppThemeMode {
  ThemeMode toMaterial() => switch (this) {
    AppThemeMode.system => ThemeMode.system,
    AppThemeMode.dark => ThemeMode.dark,
    AppThemeMode.light => ThemeMode.light,
  };
}
