import 'package:flutter/material.dart';

import '../../../../app/theme/tokens.dart';
import '../home_sections.dart';

class ListHome extends StatelessWidget {
  const ListHome({required this.featured, required this.recent, super.key});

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
        const HomeHeader(title: '耳畔'),
        const SizedBox(height: AppSpacing.md),
        featured,
        const SizedBox(height: AppSpacing.xl),
        recent,
      ],
    ),
  );
}
