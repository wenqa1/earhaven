import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../../../app/theme/tokens.dart';
import '../../../../design/components/cover_art.dart';
import '../../../../design/components/empty_state.dart';
import '../../../../design/components/section_header.dart';
import '../../../../design/components/skeleton.dart';

/// 列表流：默认布局，找东西最快。
class ListHome extends StatelessWidget {
  const ListHome({super.key});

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
              Text('夜语', style: theme.textTheme.headlineSmall),
              const Spacer(),
              IconButton(
                onPressed: () => context.go('/library'),
                icon: const Icon(Icons.search),
                tooltip: '搜索',
              ),
            ],
          ),
          const SizedBox(height: AppSpacing.sm),
          const _ContinueCard(),
          const SizedBox(height: AppSpacing.xl),
          SectionHeader(
            title: '最近添加',
            actionLabel: '全部',
            onAction: () => context.go('/library'),
          ),
          const SizedBox(height: AppSpacing.sm),
          EmptyState(
            compact: true,
            icon: Icons.graphic_eq,
            title: '还没有音频',
            message: '先去设置里添加飞牛 NAS 或本地文件夹，扫描后会自动按博主分好。',
            actionLabel: '去添加媒体源',
            onAction: () => context.go('/settings'),
          ),
          const SizedBox(height: AppSpacing.xl),
          SectionHeader(
            title: '博主',
            actionLabel: '资料库',
            onAction: () => context.go('/library'),
          ),
          const SizedBox(height: AppSpacing.xs),
          Text(
            '扫描完成后，第一层文件夹会自动变成博主',
            style: theme.textTheme.bodySmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
          const SizedBox(height: AppSpacing.md),
          SizedBox(
            height: 112,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: 4,
              separatorBuilder: (BuildContext context, int index) =>
                  const SizedBox(width: AppSpacing.lg),
              itemBuilder: (BuildContext context, int index) => const SizedBox(
                width: 76,
                child: Column(
                  children: [
                    SkeletonCircle(size: 64),
                    SizedBox(height: AppSpacing.sm),
                    SkeletonBar(width: 56),
                    SizedBox(height: 6),
                    SkeletonBar(width: 32, height: 6),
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

class _ContinueCard extends StatelessWidget {
  const _ContinueCard();

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);
    final ColorScheme scheme = theme.colorScheme;

    return Material(
      color: scheme.surface,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(AppRadii.sm),
        side: BorderSide(color: theme.dividerColor),
      ),
      child: InkWell(
        onTap: () => context.push('/player'),
        child: Padding(
          padding: const EdgeInsets.all(AppSpacing.md),
          child: Row(
            children: [
              const CoverArt(size: 76, seed: 'continue'),
              const SizedBox(width: AppSpacing.md),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      '继续收听',
                      style: theme.textTheme.labelSmall?.copyWith(
                        color: scheme.primary,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      '还没有在听的内容',
                      style: theme.textTheme.titleSmall?.copyWith(
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      '挑一段，今晚从这里开始',
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: scheme.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              Icon(
                Icons.play_circle_fill,
                size: 40,
                color: scheme.primary.withValues(alpha: 0.9),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
