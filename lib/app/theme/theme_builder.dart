import 'package:flutter/material.dart';

import '../../features/settings/domain/appearance.dart';
import 'tokens.dart';

ThemeData buildDarkTheme([
  AppTemperament temperament = AppTemperament.library,
]) => _appearanceTheme(temperament, Brightness.dark);

ThemeData buildLightTheme([
  AppTemperament temperament = AppTemperament.library,
]) => _appearanceTheme(temperament, Brightness.light);

ThemeData _appearanceTheme(AppTemperament temperament, Brightness brightness) {
  final dark = brightness == Brightness.dark;
  final seed = switch (temperament) {
    AppTemperament.library => AppColors.brand,
    AppTemperament.cloud => AppColors.coralSeed,
    AppTemperament.night => AppColors.tealSeed,
  };
  var scheme = ColorScheme.fromSeed(seedColor: seed, brightness: brightness);
  if (temperament == AppTemperament.library) {
    scheme = scheme.copyWith(
      primary: dark ? AppColors.brand : scheme.primary,
      onPrimary: dark ? AppColors.background : scheme.onPrimary,
      secondary: dark ? AppColors.accent : scheme.secondary,
      surface: dark ? AppColors.surface : AppColors.lightSurface,
      onSurface: dark ? AppColors.textPrimary : AppColors.lightTextPrimary,
      error: dark ? AppColors.error : scheme.error,
    );
  }
  return _build(
    scheme: scheme,
    background: temperament == AppTemperament.library
        ? (dark ? AppColors.background : AppColors.lightBackground)
        : scheme.surfaceContainerLowest,
    border: dark ? AppColors.border : AppColors.lightBorder,
  );
}

ThemeData _build({
  required ColorScheme scheme,
  required Color background,
  required Color border,
}) {
  final ThemeData base = ThemeData(colorScheme: scheme, useMaterial3: true);
  final TextTheme text = base.textTheme
      .apply(bodyColor: scheme.onSurface, displayColor: scheme.onSurface)
      .copyWith(
        headlineSmall: base.textTheme.headlineSmall?.copyWith(
          fontWeight: FontWeight.w600,
          height: 1.25,
        ),
        titleMedium: base.textTheme.titleMedium?.copyWith(
          fontWeight: FontWeight.w500,
        ),
        bodyMedium: base.textTheme.bodyMedium?.copyWith(height: 1.55),
        labelSmall: base.textTheme.labelSmall?.copyWith(letterSpacing: 0.2),
      );

  return base.copyWith(
    scaffoldBackgroundColor: background,
    textTheme: text,
    dividerColor: border,
    appBarTheme: AppBarTheme(
      backgroundColor: Colors.transparent,
      surfaceTintColor: Colors.transparent,
      elevation: 0,
      scrolledUnderElevation: 0,
      centerTitle: false,
      titleTextStyle: text.titleLarge?.copyWith(
        fontWeight: FontWeight.w600,
        color: scheme.onSurface,
      ),
    ),
    navigationBarTheme: NavigationBarThemeData(
      backgroundColor: scheme.surface,
      surfaceTintColor: Colors.transparent,
      indicatorColor: scheme.primary.withValues(alpha: 0.18),
      labelTextStyle: WidgetStatePropertyAll<TextStyle>(
        text.labelSmall ?? const TextStyle(fontSize: 11),
      ),
      iconTheme: WidgetStateProperty.resolveWith<IconThemeData>((
        Set<WidgetState> states,
      ) {
        final bool selected = states.contains(WidgetState.selected);
        return IconThemeData(
          size: 22,
          color: selected ? scheme.primary : scheme.onSurfaceVariant,
        );
      }),
    ),
    snackBarTheme: SnackBarThemeData(
      behavior: SnackBarBehavior.floating,
      backgroundColor: scheme.surfaceContainerHighest,
      contentTextStyle: text.bodyMedium,
    ),
  );
}
