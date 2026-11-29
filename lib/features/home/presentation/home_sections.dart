import 'package:flutter/material.dart';
import 'package:flutter/semantics.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/cover_art.dart';
import '../../../design/components/empty_state.dart';
import '../../../design/components/section_header.dart';
import '../../library/domain/audio_library.dart';
import '../../player/domain/playback.dart';
import '../domain/home_library.dart';

class HomeHeader extends StatelessWidget {
  const HomeHeader({required this.title, super.key});

  final String title;

  @override
  Widget build(BuildContext context) => Row(
    children: [
      Expanded(
        child: Text(title, style: Theme.of(context).textTheme.headlineSmall),
      ),
      IconButton(
        onPressed: () => context.push('/import/audio'),
        icon: const Icon(Icons.add),
        tooltip: '导入音频',
      ),
      IconButton(
        onPressed: () => context.go('/library'),
        icon: const Icon(Icons.library_music_outlined),
        tooltip: '打开资料库',
      ),
    ],
  );
}

class HomeFeaturedAudio extends StatelessWidget {
  const HomeFeaturedAudio({
    required this.library,
    required this.player,
    required this.onPlay,
    required this.onResume,
    this.immersive = false,
    super.key,
  });

  final AsyncValue<HomeLibrarySnapshot> library;
  final PlayerSnapshot player;
  final ValueChanged<LibraryAudio> onPlay;
  final VoidCallback onResume;
  final bool immersive;

  @override
  Widget build(BuildContext context) {
    final current = player.currentTrack;
    final saved = library.value?.resume;
    final recent = library.value?.recent ?? const <LibraryAudio>[];
    final selected = saved?.audio ?? (recent.isEmpty ? null : recent.first);
    if (current == null && selected == null) {
      if (!library.hasValue) return const SizedBox.shrink();
      return EmptyState(
        icon: Icons.headphones_outlined,
        title: '从一段音频开始',
        message: '导入本机音频后，可以从这里继续收听。',
        actionLabel: '导入音频',
        onAction: () => context.push('/import/audio'),
      );
    }

    final theme = Theme.of(context);
    final title = current?.title ?? selected!.title;
    final seed = current?.trackId ?? selected!.id;
    final position = current == null
        ? saved?.position ?? Duration.zero
        : player.position;
    final duration = current == null ? saved?.duration : player.duration;
    final active = current != null && player.playing;
    final label = current != null && player.phase == PlaybackPhase.completed
        ? '重新收听'
        : current != null && player.phase == PlaybackPhase.error
        ? '重试播放'
        : active
        ? '打开播放器'
        : position > Duration.zero
        ? '继续收听'
        : '开始收听';
    final action = current != null ? onResume : () => onPlay(selected!);
    final details = Column(
      crossAxisAlignment: immersive
          ? CrossAxisAlignment.center
          : CrossAxisAlignment.start,
      children: [
        Text(
          active
              ? '正在收听'
              : saved != null || current != null
              ? '继续收听'
              : '最近导入',
          style: theme.textTheme.labelMedium?.copyWith(
            color: theme.colorScheme.primary,
          ),
        ),
        const SizedBox(height: AppSpacing.sm),
        Text(
          title,
          textAlign: immersive ? TextAlign.center : TextAlign.start,
          style: theme.textTheme.titleLarge,
        ),
        if (player.isLoading && current != null) ...[
          const SizedBox(height: AppSpacing.sm),
          const Text('正在读取音频…'),
        ] else if (position > Duration.zero) ...[
          const SizedBox(height: AppSpacing.sm),
          Text(
            '已听 ${_time(position)}${duration == null ? '' : ' · 共 ${_time(duration)}'}',
            style: theme.textTheme.bodySmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
        ],
        if (duration != null && duration > Duration.zero) ...[
          const SizedBox(height: AppSpacing.md),
          LinearProgressIndicator(
            value: (position.inMilliseconds / duration.inMilliseconds).clamp(
              0,
              1,
            ),
          ),
        ],
        const SizedBox(height: AppSpacing.lg),
        FilledButton.icon(
          key: const ValueKey('home-featured-play'),
          onPressed: action,
          icon: Icon(active ? Icons.graphic_eq : Icons.play_arrow_rounded),
          label: Text(label),
        ),
      ],
    );

    return Material(
      color: theme.colorScheme.surface,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(AppRadii.md),
        side: BorderSide(color: theme.dividerColor),
      ),
      child: Padding(
        padding: const EdgeInsets.all(AppSpacing.xl),
        child: LayoutBuilder(
          builder: (context, constraints) {
            final textScale = MediaQuery.textScalerOf(context).scale(16) / 16;
            final stacked =
                immersive || textScale >= 1.5 || constraints.maxWidth < 280;
            final cover = CoverArt(
              seed: seed,
              size: immersive
                  ? constraints.maxWidth.clamp(120, 240)
                  : stacked
                  ? 88
                  : constraints.maxWidth < 450
                  ? 96
                  : 128,
              radius: AppRadii.sm,
            );
            if (stacked) {
              return Column(
                crossAxisAlignment: immersive
                    ? CrossAxisAlignment.center
                    : CrossAxisAlignment.start,
                children: [
                  cover,
                  const SizedBox(height: AppSpacing.lg),
                  details,
                ],
              );
            }
            return Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                cover,
                const SizedBox(width: AppSpacing.xl),
                Expanded(child: details),
              ],
            );
          },
        ),
      ),
    );
  }
}

class HomeRecentAudio extends StatelessWidget {
  const HomeRecentAudio({
    required this.library,
    required this.onPlay,
    required this.onRetry,
    this.cards = false,
    super.key,
  });

  final AsyncValue<HomeLibrarySnapshot> library;
  final ValueChanged<LibraryAudio> onPlay;
  final VoidCallback onRetry;
  final bool cards;

  @override
  Widget build(BuildContext context) => library.when(
    loading: () => const Padding(
      padding: EdgeInsets.all(AppSpacing.xl),
      child: Center(child: CircularProgressIndicator()),
    ),
    error: (_, _) => EmptyState(
      icon: Icons.error_outline,
      title: '首页内容暂时无法读取',
      message: '请重试读取资料库。',
      actionLabel: '重试',
      onAction: onRetry,
    ),
    data: (data) {
      if (data.recent.isEmpty) return const SizedBox.shrink();
      return Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SectionHeader(
            title: '最近导入',
            actionLabel: '全部音频',
            onAction: () => context.push('/import/audio'),
          ),
          const SizedBox(height: AppSpacing.md),
          if (cards)
            LayoutBuilder(
              builder: (context, constraints) {
                final textScale =
                    MediaQuery.textScalerOf(context).scale(16) / 16;
                final minimumWidth = 160 * textScale.clamp(1.0, 2.0);
                final columns =
                    ((constraints.maxWidth + AppSpacing.md) /
                            (minimumWidth + AppSpacing.md))
                        .floor()
                        .clamp(1, 4);
                final tracks = data.recent.take(12).toList(growable: false);
                return Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    for (var column = 0; column < columns; column++) ...[
                      if (column > 0) const SizedBox(width: AppSpacing.md),
                      Expanded(
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            for (
                              var index = column;
                              index < tracks.length;
                              index += columns
                            )
                              Padding(
                                padding: const EdgeInsets.only(
                                  bottom: AppSpacing.md,
                                ),
                                child: _AudioCard(
                                  track: tracks[index],
                                  order: index,
                                  onTap: () => onPlay(tracks[index]),
                                ),
                              ),
                          ],
                        ),
                      ),
                    ],
                  ],
                );
              },
            )
          else
            for (final track in data.recent)
              ListTile(
                key: ValueKey('home-audio-${track.locationId}'),
                contentPadding: const EdgeInsets.symmetric(
                  vertical: AppSpacing.sm,
                ),
                leading: CoverArt(seed: track.id, size: 48),
                title: Text(track.title),
                trailing: const Icon(Icons.play_arrow_rounded),
                onTap: () => onPlay(track),
              ),
        ],
      );
    },
  );
}

class _AudioCard extends StatelessWidget {
  const _AudioCard({
    required this.track,
    required this.order,
    required this.onTap,
  });
  final LibraryAudio track;
  final int order;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) => Semantics(
    button: true,
    label: '播放${track.title}',
    sortKey: OrdinalSortKey(order.toDouble()),
    onTap: onTap,
    excludeSemantics: true,
    child: Card(
      margin: EdgeInsets.zero,
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        key: ValueKey('home-audio-${track.locationId}'),
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.all(AppSpacing.md),
          child: LayoutBuilder(
            builder: (context, constraints) => Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Stack(
                  children: [
                    CoverArt(
                      seed: track.id,
                      size: constraints.maxWidth,
                      radius: AppRadii.sm,
                    ),
                    Positioned(
                      right: AppSpacing.sm,
                      bottom: AppSpacing.sm,
                      child: DecoratedBox(
                        decoration: BoxDecoration(
                          color: Theme.of(context).colorScheme.surface
                              .withValues(alpha: 0.9),
                          shape: BoxShape.circle,
                        ),
                        child: const Padding(
                          padding: EdgeInsets.all(6),
                          child: Icon(Icons.play_arrow_rounded, size: 20),
                        ),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: AppSpacing.md),
                Text(
                  track.title,
                  style: Theme.of(context).textTheme.titleMedium,
                ),
              ],
            ),
          ),
        ),
      ),
    ),
  );
}

String _time(Duration duration) {
  final minutes = duration.inMinutes.toString().padLeft(2, '0');
  final seconds = duration.inSeconds.remainder(60).toString().padLeft(2, '0');
  return '$minutes:$seconds';
}
