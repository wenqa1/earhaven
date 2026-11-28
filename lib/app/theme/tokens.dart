import 'package:flutter/material.dart';

/// 设计令牌：颜色、间距、圆角、动效的唯一来源。
/// 页面里禁止出现 `Color(0xFF...)`，新增颜色先加到这里。
@immutable
class AppColors {
  const AppColors._();

  static const Color background = Color(0xFF0A0C10);
  static const Color surface = Color(0xFF12161D);
  static const Color surfaceRaised = Color(0xFF1A2029);
  static const Color border = Color(0x14FFFFFF);

  static const Color textPrimary = Color(0xFFF2F5F9);
  static const Color textSecondary = Color(0xFF9AA4B2);
  static const Color textTertiary = Color(0xFF6B7686);

  static const Color recordEdge = Color(0xFF48454D);
  static const Color coralSeed = Color(0xFFAA3F41);
  static const Color tealSeed = Color(0xFF316B77);
  static const Color brand = Color(0xFF8E86F0);
  static const Color accent = Color(0xFFE8C39E);
  static const Color success = Color(0xFF4ADE80);
  static const Color warning = Color(0xFFFBBF24);
  static const Color error = Color(0xFFF87171);

  static const Color lightBackground = Color(0xFFF7F7FA);
  static const Color lightSurface = Color(0xFFFFFFFF);
  static const Color lightBorder = Color(0x14000000);
  static const Color lightTextPrimary = Color(0xFF14171C);
  static const Color lightTextSecondary = Color(0xFF5B6472);
}

@immutable
class AppSpacing {
  const AppSpacing._();

  static const double xs = 4;
  static const double sm = 8;
  static const double md = 12;
  static const double lg = 16;
  static const double xl = 24;
  static const double xxl = 32;
  static const double huge = 48;
}

@immutable
class AppRadii {
  const AppRadii._();

  static const double xs = 8;
  static const double sm = 14;
  static const double md = 22;
  static const double lg = 32;
  static const double pill = 999;
}

@immutable
class AppDurations {
  const AppDurations._();

  static const Duration state = Duration(milliseconds: 120);
  static const Duration page = Duration(milliseconds: 220);
  static const Duration cover = Duration(milliseconds: 320);
}
