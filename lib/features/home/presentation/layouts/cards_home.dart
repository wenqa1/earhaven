import 'package:flutter/material.dart';

import '../../../../app/theme/tokens.dart';
import '../home_sections.dart';

class CardsHome extends StatelessWidget {
  const CardsHome({required this.featured, required this.recent, super.key});

  final Widget featured;
  final Widget recent;

  @override
  Widget build(BuildContext context) => SafeArea(
    bottom: false,
    child: ListView(
      padding: const EdgeInsets.fromLTRB(
        AppSpacing.lg,
        AppSpacing.sm,
        AppSpacing.lg,
        AppSpacing.xxl,
      ),
      children: [
        const HomeHeader(title: '发现'),
        const SizedBox(height: AppSpacing.md),
        featured,
        const SizedBox(height: AppSpacing.xl),
        recent,
      ],
    ),
  );
}
