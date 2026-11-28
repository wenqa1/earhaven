import 'dart:async';

import 'package:audio_service/audio_service.dart';
import 'package:audio_session/audio_session.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../data/just_audio_engine.dart';
import '../domain/playback.dart';
import 'player_controller.dart';

final playerControllerProvider = Provider<PlayerController>((ref) {
  bool serviceReady = false;
  final controller = PlayerController(
    createEngine: JustAudioEngine.new,
    initialize: (handler) async {
      if (!serviceReady) {
        await AudioService.init(
          builder: () => handler,
          config: const AudioServiceConfig(
            androidNotificationChannelId: 'com.pcxx.earhaven.playback',
            androidNotificationChannelName: '音频播放',
            androidStopForegroundOnPause: false,
          ),
        );
        serviceReady = true;
      }
      final session = await AudioSession.instance;
      await session.configure(const AudioSessionConfiguration.speech());
    },
  );
  ref.onDispose(() => unawaited(controller.dispose()));
  return controller;
});

final playerStateProvider = StreamProvider<PlayerSnapshot>((ref) {
  return ref.watch(playerControllerProvider).states;
});
