import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/cover_art.dart';
import '../application/player_providers.dart';
import '../domain/playback.dart';
import 'playback_queue_sheet.dart';

class MiniPlayer extends ConsumerWidget {
  const MiniPlayer({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final theme = Theme.of(context);
    final controller = ref.watch(playerControllerProvider);
    final state = ref.watch(playerStateProvider).value ?? controller.state;
    final track = state.currentTrack;
    if (track == null) return const SizedBox.shrink();
    final subtitle = switch (state.phase) {
      PlaybackPhase.loading => '正在读取音频…',
      PlaybackPhase.buffering => '正在缓冲…',
      PlaybackPhase.error => '播放失败，打开播放器重试',
      _ => null,
    };
    final scheme = theme.colorScheme;
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        AppSpacing.md,
        AppSpacing.sm,
        AppSpacing.md,
        2,
      ),
      child: Material(
        color: scheme.surfaceContainerHigh,
        shape: StadiumBorder(
          side: BorderSide(
            color: scheme.outlineVariant.withValues(alpha: 0.45),
          ),
        ),
        clipBehavior: Clip.antiAlias,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 4),
          child: Row(
            children: [
              Expanded(
                child: InkWell(
                  onTap: () => context.push('/player'),
                  child: Semantics(
                    button: true,
                    hint: '打开播放器',
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(minHeight: 50),
                      child: Row(
                        children: [
                          Container(
                            width: 44,
                            height: 44,
                            alignment: Alignment.center,
                            decoration: const BoxDecoration(
                              shape: BoxShape.circle,
                              gradient: LinearGradient(
                                begin: Alignment.topLeft,
                                end: Alignment.bottomRight,
                                colors: [
                                  AppColors.recordEdge,
                                  AppColors.background,
                                  AppColors.recordEdge,
                                ],
                              ),
                            ),
                            child: ClipOval(
                              child: CoverArt(
                                seed: track.trackId,
                                size: 30,
                                radius: 0,
                              ),
                            ),
                          ),
                          const SizedBox(width: AppSpacing.sm),
                          Expanded(
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  track.title,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: theme.textTheme.bodyMedium?.copyWith(
                                    fontWeight: FontWeight.w600,
                                  ),
                                ),
                                if (subtitle != null)
                                  Text(
                                    subtitle,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: theme.textTheme.labelSmall,
                                  ),
                              ],
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
              ),
              IconButton(
                constraints: const BoxConstraints.tightFor(
                  width: 48,
                  height: 48,
                ),
                tooltip: state.playing ? '暂停' : '播放',
                onPressed: controller.togglePlayPause,
                icon: AnimatedSwitcher(
                  duration: MediaQuery.disableAnimationsOf(context)
                      ? Duration.zero
                      : AppDurations.state,
                  child: Icon(
                    state.playing
                        ? Icons.pause_circle_outline_rounded
                        : Icons.play_circle_outline_rounded,
                    key: ValueKey(state.playing),
                  ),
                ),
              ),
              IconButton(
                constraints: const BoxConstraints.tightFor(
                  width: 48,
                  height: 48,
                ),
                tooltip: '播放队列',
                onPressed: () => showPlaybackQueue(context, controller),
                icon: const Icon(Icons.queue_music_rounded),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
