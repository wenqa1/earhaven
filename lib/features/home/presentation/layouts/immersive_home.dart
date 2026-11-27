import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../../../app/theme/tokens.dart';
import '../../../../design/components/cover_art.dart';
import '../../../../design/components/section_header.dart';
import '../../../../design/components/skeleton.dart';

/// 沉浸流：一张大封面占上半屏，适合睡前盲操作。
class ImmersiveHome extends StatelessWidget {
  const ImmersiveHome({super.key});

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);

    return SafeArea(
      bottom: false,
      child: ListView(
        padding: const EdgeInsets.fromLTRB(
          AppSpacing.lg,
          AppSpacing.sm,
          AppSpacing.lg,
          AppSpacing.xxl,
        ),
        children: [
          Row(
            children: [
              Text('耳畔', style: theme.textTheme.headlineSmall),
              const Spacer(),
              IconButton(
                onPressed: () => context.go('/library'),
                icon: const Icon(Icons.library_music_outlined),
                tooltip: '资料库',
              ),
            ],
          ),
          const SizedBox(height: AppSpacing.xl),
          const Center(
            child: CoverArt(
              size: 224,
              radius: AppRadii.md,
              seed: 'immersive-hero',
              icon: Icons.nightlight_round,
            ),
          ),
          const SizedBox(height: AppSpacing.xl),
          Text(
            '今晚还没有开始',
            textAlign: TextAlign.center,
            style: theme.textTheme.titleLarge?.copyWith(
              fontWeight: FontWeight.w600,
            ),
          ),
          const SizedBox(height: AppSpacing.xs),
          Text(
            '挑一段 ASMR，定时 30 分钟后自动渐弱',
            textAlign: TextAlign.center,
            style: theme.textTheme.bodySmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
          const SizedBox(height: AppSpacing.lg),
          Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              FilledButton.icon(
                onPressed: () => context.go('/library'),
                icon: const Icon(Icons.play_arrow_rounded),
                label: const Text('开始播放'),
              ),
              const SizedBox(width: AppSpacing.md),
              OutlinedButton.icon(
                onPressed: () => context.go('/settings'),
                icon: const Icon(Icons.add),
                label: const Text('添加媒体源'),
              ),
            ],
          ),
          const SizedBox(height: AppSpacing.xxl),
          SectionHeader(
            title: '最近',
            actionLabel: '全部',
            onAction: () => context.go('/library'),
          ),
          const SizedBox(height: AppSpacing.md),
          SizedBox(
            height: 150,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: 3,
              separatorBuilder: (BuildContext context, int index) =>
                  const SizedBox(width: AppSpacing.md),
              itemBuilder: (BuildContext context, int index) => SizedBox(
                width: 108,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const SkeletonBar(width: 108, height: 108, radius: 14),
                    const SizedBox(height: AppSpacing.sm),
                    SkeletonBar(width: index.isEven ? 88 : 70),
                    const SizedBox(height: 6),
                    const SkeletonBar(width: 44, height: 6),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
