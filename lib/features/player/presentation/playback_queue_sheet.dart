import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/cover_art.dart';
import '../application/player_controller.dart';
import '../application/player_providers.dart';

Future<void> showPlaybackQueue(
  BuildContext context,
  PlayerController controller,
) => showModalBottomSheet<void>(
  context: context,
  useRootNavigator: true,
  showDragHandle: true,
  isScrollControlled: true,
  sheetAnimationStyle: MediaQuery.disableAnimationsOf(context)
      ? AnimationStyle.noAnimation
      : null,
  builder: (_) => Consumer(
    builder: (context, ref, child) {
      final state = ref.watch(playerStateProvider).value ?? controller.state;
      final theme = Theme.of(context);
      return SafeArea(
        top: false,
        child: ConstrainedBox(
          constraints: BoxConstraints(
            maxHeight: MediaQuery.sizeOf(context).height * 0.67,
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(
                  AppSpacing.lg,
                  0,
                  AppSpacing.sm,
                  AppSpacing.sm,
                ),
                child: Row(
                  children: [
                    Expanded(
                      child: Semantics(
                        header: true,
                        child: Text(
                          '播放队列 · ${state.queue.length}',
                          style: theme.textTheme.titleLarge,
                        ),
                      ),
                    ),
                    IconButton(
                      tooltip: '关闭队列',
                      onPressed: () => Navigator.pop(context),
                      icon: const Icon(Icons.close_rounded),
                    ),
                  ],
                ),
              ),
              Flexible(
                child: ListView.builder(
                  shrinkWrap: true,
                  padding: const EdgeInsets.fromLTRB(
                    AppSpacing.sm,
                    0,
                    AppSpacing.sm,
                    AppSpacing.md,
                  ),
                  itemCount: state.queue.length,
                  itemBuilder: (context, index) {
                    final track = state.queue[index];
                    final current = index == state.queueIndex;
                    return ListTile(
                      selected: current,
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(AppRadii.sm),
                      ),
                      selectedTileColor: theme.colorScheme.secondaryContainer,
                      selectedColor: theme.colorScheme.onSecondaryContainer,
                      leading: CoverArt(seed: track.trackId, size: 40),
                      title: Text(
                        track.title,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                      ),
                      trailing: current
                          ? Icon(
                              Icons.graphic_eq_rounded,
                              semanticLabel: '当前音频',
                              color: theme.colorScheme.onSecondaryContainer,
                            )
                          : null,
                      onTap: () {
                        controller.skipToQueueItem(index);
                        Navigator.pop(context);
                      },
                    );
                  },
                ),
              ),
            ],
          ),
        ),
      );
    },
  ),
);
