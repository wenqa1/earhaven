import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/cover_art.dart';
import '../application/player_providers.dart';
import '../domain/playback.dart';

class MiniPlayer extends ConsumerWidget {
  const MiniPlayer({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final theme = Theme.of(context);
    final controller = ref.watch(playerControllerProvider);
    final state = ref.watch(playerStateProvider).value ?? controller.state;
    final track = state.currentTrack;
    final subtitle = switch (state.phase) {
      PlaybackPhase.loading => '正在读取音频…',
      PlaybackPhase.buffering => '正在缓冲…',
      PlaybackPhase.error => '播放失败，点这里重试',
      PlaybackPhase.completed => '本条已播完',
      PlaybackPhase.idle => track == null ? '从资料库选一段开始' : '已停止',
      _ =>
        track == null
            ? '从资料库选一段开始'
            : state.playing
            ? '正在播放'
            : '已暂停',
    };
    return Material(
      color: theme.colorScheme.surface,
      child: InkWell(
        onTap: () => context.push('/player'),
        child: Container(
          height: 60,
          padding: const EdgeInsets.symmetric(horizontal: AppSpacing.md),
          decoration: BoxDecoration(
            border: Border(top: BorderSide(color: theme.dividerColor)),
          ),
          child: Row(
            children: [
              CoverArt(size: 36, radius: 6, seed: track?.trackId ?? 'mini'),
              const SizedBox(width: AppSpacing.md),
              Expanded(
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      track?.title ?? '还没有播放',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.bodyMedium?.copyWith(
                        fontWeight: FontWeight.w500,
                      ),
                    ),
                    Text(
                      subtitle,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.labelSmall?.copyWith(
                        color: theme.colorScheme.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              IconButton(
                onPressed: track == null ? null : controller.togglePlayPause,
                icon: Icon(
                  state.playing
                      ? Icons.pause_rounded
                      : Icons.play_arrow_rounded,
                ),
                tooltip: state.playing ? '暂停' : '播放',
              ),
            ],
          ),
        ),
      ),
    );
  }
}
