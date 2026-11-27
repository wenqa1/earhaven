import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/cover_art.dart';
import '../../../design/components/tag_chip.dart';

class PlayerPage extends StatelessWidget {
  const PlayerPage({super.key});

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);

    return Scaffold(
      body: Container(
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: <Color>[
              AppColors.surfaceRaised,
              theme.scaffoldBackgroundColor,
            ],
          ),
        ),
        child: SafeArea(
          child: LayoutBuilder(
            builder: (BuildContext context, BoxConstraints constraints) {
              final double coverSize = (constraints.maxWidth - 96).clamp(
                180.0,
                320.0,
              );

              return Column(
                children: [
                  Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: AppSpacing.sm,
                      vertical: AppSpacing.xs,
                    ),
                    child: Row(
                      children: [
                        IconButton(
                          onPressed: () => context.pop(),
                          icon: const Icon(Icons.keyboard_arrow_down),
                          tooltip: '收起',
                        ),
                        Expanded(
                          child: Text(
                            '正在播放',
                            textAlign: TextAlign.center,
                            style: theme.textTheme.labelMedium?.copyWith(
                              color: theme.colorScheme.onSurfaceVariant,
                            ),
                          ),
                        ),
                        IconButton(
                          onPressed: () {},
                          icon: const Icon(Icons.more_horiz),
                          tooltip: '更多',
                        ),
                      ],
                    ),
                  ),
                  const Spacer(),
                  CoverArt(
                    size: coverSize,
                    radius: AppRadii.md,
                    seed: 'player',
                    icon: Icons.nightlight_round,
                  ),
                  const SizedBox(height: AppSpacing.xl),
                  Text(
                    '还没有正在播放的音频',
                    textAlign: TextAlign.center,
                    style: theme.textTheme.titleLarge?.copyWith(
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  const SizedBox(height: AppSpacing.xs),
                  Text(
                    '从资料库选一段开始',
                    textAlign: TextAlign.center,
                    style: theme.textTheme.bodySmall?.copyWith(
                      color: theme.colorScheme.onSurfaceVariant,
                    ),
                  ),
                  const SizedBox(height: AppSpacing.md),
                  const Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      TagChip(label: '#舔耳'),
                      SizedBox(width: AppSpacing.sm),
                      TagChip(label: '#触发音'),
                    ],
                  ),
                  const SizedBox(height: AppSpacing.lg),
                  Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: AppSpacing.lg,
                    ),
                    child: Column(
                      children: [
                        Slider(
                          value: 0,
                          onChanged: null,
                          activeColor: theme.colorScheme.primary,
                        ),
                        Padding(
                          padding: const EdgeInsets.symmetric(
                            horizontal: AppSpacing.sm,
                          ),
                          child: Row(
                            mainAxisAlignment: MainAxisAlignment.spaceBetween,
                            children: [
                              Text(
                                '00:00',
                                style: theme.textTheme.labelSmall?.copyWith(
                                  color: theme.colorScheme.onSurfaceVariant,
                                ),
                              ),
                              Text(
                                '--:--',
                                style: theme.textTheme.labelSmall?.copyWith(
                                  color: theme.colorScheme.onSurfaceVariant,
                                ),
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                  ),
                  const Spacer(),
                  Row(
                    mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                    children: [
                      const _ControlButton(
                        icon: Icons.shuffle,
                        label: '随机',
                        onTap: null,
                      ),
                      const _ControlButton(
                        icon: Icons.skip_previous_rounded,
                        label: '上一首',
                        onTap: null,
                      ),
                      Container(
                        width: 68,
                        height: 68,
                        decoration: BoxDecoration(
                          color: theme.colorScheme.primary,
                          shape: BoxShape.circle,
                        ),
                        child: Icon(
                          Icons.play_arrow_rounded,
                          size: 36,
                          color: theme.colorScheme.onPrimary,
                        ),
                      ),
                      const _ControlButton(
                        icon: Icons.skip_next_rounded,
                        label: '下一首',
                        onTap: null,
                      ),
                      const _ControlButton(
                        icon: Icons.repeat,
                        label: '循环',
                        onTap: null,
                      ),
                    ],
                  ),
                  const SizedBox(height: AppSpacing.xl),
                  const Padding(
                    padding: EdgeInsets.symmetric(
                      horizontal: AppSpacing.lg,
                    ),
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: <Widget>[
                        _SecondaryAction(icon: Icons.timer_outlined, label: '定时'),
                        _SecondaryAction(
                          icon: Icons.speed_rounded,
                          label: '倍速',
                        ),
                        _SecondaryAction(
                          icon: Icons.favorite_border,
                          label: '收藏',
                        ),
                        _SecondaryAction(
                          icon: Icons.queue_music,
                          label: '队列',
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: AppSpacing.xl),
                ],
              );
            },
          ),
        ),
      ),
    );
  }
}

class _ControlButton extends StatelessWidget {
  const _ControlButton({
    required this.icon,
    required this.label,
    required this.onTap,
  });

  final IconData icon;
  final String label;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);

    return IconButton(
      onPressed: onTap,
      tooltip: label,
      iconSize: 28,
      color: theme.colorScheme.onSurface.withValues(alpha: 0.65),
      icon: Icon(icon),
    );
  }
}

class _SecondaryAction extends StatelessWidget {
  const _SecondaryAction({required this.icon, required this.label});

  final IconData icon;
  final String label;

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);
    final Color color = theme.colorScheme.onSurfaceVariant;

    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Icon(icon, size: 22, color: color),
        const SizedBox(height: 4),
        Text(
          label,
          style: theme.textTheme.labelSmall?.copyWith(color: color),
        ),
      ],
    );
  }
}
