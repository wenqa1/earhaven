import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/cover_art.dart';
import '../application/player_controller.dart';
import '../application/player_providers.dart';
import '../domain/playback.dart';

class PlayerPage extends ConsumerWidget {
  const PlayerPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final theme = Theme.of(context);
    final controller = ref.watch(playerControllerProvider);
    final state = ref.watch(playerStateProvider).value ?? controller.state;
    final track = state.currentTrack;

    return Scaffold(
      body: Container(
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [
              theme.colorScheme.surfaceContainer,
              theme.scaffoldBackgroundColor,
            ],
          ),
        ),
        child: SafeArea(
          child: Column(
            children: [
              Row(
                children: [
                  IconButton(
                    onPressed: () =>
                        context.canPop() ? context.pop() : context.go('/home'),
                    tooltip: '收起',
                    icon: const Icon(Icons.keyboard_arrow_down),
                  ),
                  Expanded(
                    child: Text(
                      state.playing ? '正在播放' : '播放器',
                      textAlign: TextAlign.center,
                      style: theme.textTheme.labelMedium,
                    ),
                  ),
                  const SizedBox(width: 48),
                ],
              ),
              Expanded(
                child: SingleChildScrollView(
                  padding: const EdgeInsets.all(AppSpacing.xl),
                  child: Column(
                    children: [
                      const SizedBox(height: AppSpacing.lg),
                      LayoutBuilder(
                        builder: (context, constraints) => CoverArt(
                          size: constraints.maxWidth.clamp(160.0, 300.0),
                          radius: AppRadii.md,
                          seed: track?.trackId ?? 'player',
                          icon: Icons.nightlight_round,
                        ),
                      ),
                      const SizedBox(height: AppSpacing.xl),
                      Text(
                        track?.title ?? '还没有正在播放的音频',
                        textAlign: TextAlign.center,
                        style: theme.textTheme.titleLarge?.copyWith(
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                      const SizedBox(height: AppSpacing.sm),
                      Text(
                        track == null
                            ? '从资料库选一段开始'
                            : '${state.queueIndex + 1} / ${state.queue.length} · ${_modeLabel(state.mode)}',
                        style: theme.textTheme.bodySmall?.copyWith(
                          color: theme.colorScheme.onSurfaceVariant,
                        ),
                      ),
                      if (state.isLoading ||
                          state.phase == PlaybackPhase.buffering) ...[
                        const SizedBox(height: AppSpacing.lg),
                        const LinearProgressIndicator(),
                        const SizedBox(height: AppSpacing.sm),
                        Text(state.isLoading ? '正在读取音频…' : '正在缓冲…'),
                      ],
                      if (state.error != null) ...[
                        const SizedBox(height: AppSpacing.lg),
                        Text(
                          state.error!,
                          textAlign: TextAlign.center,
                          style: TextStyle(color: theme.colorScheme.error),
                        ),
                        TextButton.icon(
                          onPressed: controller.play,
                          icon: const Icon(Icons.refresh),
                          label: const Text('重试'),
                        ),
                      ],
                      const SizedBox(height: AppSpacing.lg),
                      _ProgressSlider(state: state, onSeek: controller.seek),
                      const SizedBox(height: AppSpacing.xl),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                        children: [
                          IconButton(
                            onPressed: state.hasPrevious
                                ? controller.skipToPrevious
                                : null,
                            tooltip: '上一条',
                            iconSize: 32,
                            icon: const Icon(Icons.skip_previous_rounded),
                          ),
                          IconButton.filled(
                            onPressed: track == null
                                ? null
                                : controller.togglePlayPause,
                            tooltip: state.playing ? '暂停' : '播放',
                            iconSize: 44,
                            padding: const EdgeInsets.all(AppSpacing.md),
                            icon: Icon(
                              state.playing
                                  ? Icons.pause_rounded
                                  : Icons.play_arrow_rounded,
                            ),
                          ),
                          IconButton(
                            onPressed: state.hasNext
                                ? controller.skipToNext
                                : null,
                            tooltip: '下一条',
                            iconSize: 32,
                            icon: const Icon(Icons.skip_next_rounded),
                          ),
                          IconButton(
                            onPressed: track == null ? null : controller.stop,
                            tooltip: '停止',
                            icon: const Icon(Icons.stop_rounded),
                          ),
                        ],
                      ),
                      const SizedBox(height: AppSpacing.xl),
                      Wrap(
                        alignment: WrapAlignment.center,
                        spacing: AppSpacing.md,
                        runSpacing: AppSpacing.sm,
                        children: [
                          PopupMenuButton<PlaybackMode>(
                            initialValue: state.mode,
                            onSelected: controller.setMode,
                            tooltip: '播放模式',
                            itemBuilder: (_) => [
                              for (final mode in PlaybackMode.values)
                                PopupMenuItem(
                                  value: mode,
                                  child: Text(_modeLabel(mode)),
                                ),
                            ],
                            child: _ActionLabel(
                              icon: state.mode == PlaybackMode.repeatOne
                                  ? Icons.repeat_one
                                  : Icons.repeat,
                              label: _modeLabel(state.mode),
                            ),
                          ),
                          PopupMenuButton<int>(
                            tooltip: '睡眠定时',
                            enabled: track != null,
                            onSelected: (minutes) {
                              switch (minutes) {
                                case -1:
                                  controller.stopAfterCurrent();
                                case 0:
                                  controller.clearSleepTimer();
                                default:
                                  controller.setSleepTimer(
                                    Duration(minutes: minutes),
                                  );
                              }
                            },
                            itemBuilder: (_) => const [
                              PopupMenuItem(value: 15, child: Text('15 分钟后停止')),
                              PopupMenuItem(value: 30, child: Text('30 分钟后停止')),
                              PopupMenuItem(value: 60, child: Text('60 分钟后停止')),
                              PopupMenuItem(value: -1, child: Text('播完本条停止')),
                              PopupMenuItem(value: 0, child: Text('关闭定时')),
                            ],
                            child: _ActionLabel(
                              icon: Icons.timer_outlined,
                              label: _sleepLabel(state),
                            ),
                          ),
                          TextButton.icon(
                            onPressed: track == null
                                ? null
                                : () => _showQueue(context, controller),
                            icon: const Icon(Icons.queue_music),
                            label: const Text('队列'),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _ProgressSlider extends StatefulWidget {
  const _ProgressSlider({required this.state, required this.onSeek});
  final PlayerSnapshot state;
  final Future<void> Function(Duration) onSeek;

  @override
  State<_ProgressSlider> createState() => _ProgressSliderState();
}

class _ProgressSliderState extends State<_ProgressSlider> {
  double? _dragPosition;

  @override
  void didUpdateWidget(_ProgressSlider oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.state.currentTrack?.locationId !=
        widget.state.currentTrack?.locationId) {
      _dragPosition = null;
    }
  }

  @override
  Widget build(BuildContext context) {
    final duration = widget.state.duration;
    final max = (duration?.inMilliseconds ?? 0).toDouble();
    final position =
        (_dragPosition ?? widget.state.position.inMilliseconds.toDouble())
            .clamp(0.0, max);
    return Column(
      children: [
        Slider(
          value: position,
          max: max > 0 ? max : 1,
          onChanged: max <= 0 || widget.state.isLoading
              ? null
              : (value) => setState(() => _dragPosition = value),
          onChangeEnd: (value) {
            widget.onSeek(Duration(milliseconds: value.round()));
            setState(() => _dragPosition = null);
          },
          semanticFormatterCallback: (value) =>
              _time(Duration(milliseconds: value.round())),
        ),
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Text(_time(Duration(milliseconds: position.round()))),
            Text(duration == null ? '--:--' : _time(duration)),
          ],
        ),
      ],
    );
  }
}

class _ActionLabel extends StatelessWidget {
  const _ActionLabel({required this.icon, required this.label});
  final IconData icon;
  final String label;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.symmetric(vertical: AppSpacing.md),
    child: Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Icon(icon, size: 20),
        const SizedBox(width: AppSpacing.xs),
        Text(label),
      ],
    ),
  );
}

String _modeLabel(PlaybackMode mode) => switch (mode) {
  PlaybackMode.stopAfterTrack => '单条播放',
  PlaybackMode.continuous => '连续播放',
  PlaybackMode.repeatOne => '单曲循环',
};

String _sleepLabel(PlayerSnapshot state) {
  if (state.sleepAfterCurrent) return '播完本条停止';
  final deadline = state.sleepDeadline;
  if (deadline == null) return '睡眠定时';
  return '${deadline.hour.toString().padLeft(2, '0')}:${deadline.minute.toString().padLeft(2, '0')} 停止';
}

String _time(Duration value) {
  final seconds = value.inSeconds.remainder(60).toString().padLeft(2, '0');
  final minutes = value.inMinutes.remainder(60).toString().padLeft(2, '0');
  return value.inHours > 0
      ? '${value.inHours}:$minutes:$seconds'
      : '$minutes:$seconds';
}

Future<void> _showQueue(
  BuildContext context,
  PlayerController controller,
) => showModalBottomSheet<void>(
  context: context,
  isScrollControlled: true,
  builder: (_) => Consumer(
    builder: (context, ref, child) {
      final state = ref.watch(playerStateProvider).value ?? controller.state;
      return SafeArea(
        child: SizedBox(
          height: MediaQuery.sizeOf(context).height * 0.55,
          child: ListView.builder(
            itemCount: state.queue.length,
            itemBuilder: (context, index) => ListTile(
              selected: index == state.queueIndex,
              leading: Icon(
                index == state.queueIndex ? Icons.graphic_eq : Icons.audiotrack,
              ),
              title: Text(
                state.queue[index].title,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
              ),
              onTap: () {
                controller.skipToQueueItem(index);
                Navigator.pop(context);
              },
            ),
          ),
        ),
      );
    },
  ),
);
