import 'package:flutter/material.dart';

import '../../../../app/theme/tokens.dart';
import '../home_sections.dart';

class ImmersiveHome extends StatelessWidget {
  const ImmersiveHome({
    required this.featured,
    required this.recent,
    super.key,
  });

  final Widget featured;
  final Widget recent;

  @override
  Widget build(BuildContext context) => SafeArea(
    bottom: false,
    child: LayoutBuilder(
      builder: (context, constraints) => ListView(
        padding: const EdgeInsets.fromLTRB(
          AppSpacing.lg,
          AppSpacing.sm,
          AppSpacing.lg,
          AppSpacing.xxl,
        ),
        children: [
          const HomeHeader(title: '耳畔'),
          const SizedBox(height: AppSpacing.xl),
          if (constraints.maxWidth >= 840)
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(child: featured),
                const SizedBox(width: AppSpacing.xl),
                Expanded(child: recent),
              ],
            )
          else ...[
            featured,
            const SizedBox(height: AppSpacing.xl),
            recent,
          ],
        ],
      ),
    ),
  );
}
