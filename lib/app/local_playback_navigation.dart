import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../features/library/domain/audio_library.dart';
import 'local_playback_coordinator.dart';

Future<bool> playLocalAudioAndOpen({
  required BuildContext context,
  required LocalPlaybackCoordinator coordinator,
  required List<LibraryAudio> audio,
  required int index,
}) {
  final messenger = ScaffoldMessenger.of(context);
  final router = GoRouter.of(context);
  final pageKey = GoRouterState.of(context).pageKey;
  final route = ModalRoute.of(context);
  final tickerMode = TickerMode.getNotifier(context);
  bool active() =>
      context.mounted &&
      router.routerDelegate.currentConfiguration.lastOrNull?.pageKey ==
          pageKey &&
      route?.isCurrent != false &&
      tickerMode.value;

  return coordinator.playLibraryQueue(
    audio,
    index: index,
    isRequestActive: active,
    onPlaybackStarted: () {
      if (active()) context.push('/player');
    },
    onPersistenceError: (message, retry) {
      if (!messenger.mounted) return;
      messenger.showSnackBar(
        SnackBar(
          content: Text(message),
          action: SnackBarAction(label: '重试', onPressed: retry),
        ),
      );
    },
  );
}
