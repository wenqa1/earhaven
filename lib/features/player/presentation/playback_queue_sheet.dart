import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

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
