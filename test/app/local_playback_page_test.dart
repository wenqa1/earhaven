import 'dart:io';

import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/features/importing/application/audio_import_controller.dart';
import 'package:earhaven/features/importing/presentation/audio_import_page.dart';
import 'package:earhaven/features/library/domain/audio_library.dart';
import 'package:earhaven/features/library/domain/playback_progress_store.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:earhaven/features/player/presentation/player_page.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';

import '../features/player/fake_playback_engine.dart';

void main() {
  testWidgets(
    'tapping local audio opens the player and closing the list keeps progress saving alive',
    (tester) async {
      final engine = FakeEngine();
      final player = PlayerController(createEngine: () => engine);
      final store = _ProgressStore();
      final container = ProviderContainer(
        overrides: [
          playerControllerProvider.overrideWithValue(player),
          playbackProgressStoreProvider.overrideWithValue(store),
          localPlaybackDirectoryProvider.overrideWithValue(
            () async => Directory('/application-support'),
          ),
          importedAudioProvider.overrideWith(
            (ref) => Stream.value([
              LibraryAudio(
                id: 'rain',
                locationId: 'rain-location',
                title: '雨声',
                locator: 'a' * 64,
                sizeBytes: 1024,
              ),
            ]),
          ),
        ],
      );
      final router = GoRouter(
        initialLocation: '/import/audio',
        routes: [
          GoRoute(
            path: '/import/audio',
            builder: (_, _) => const AudioImportPage(),
          ),
          GoRoute(path: '/player', builder: (_, _) => const PlayerPage()),
          GoRoute(
            path: '/other',
            builder: (_, _) => const Scaffold(body: Text('其他页面')),
          ),
        ],
      );
      addTearDown(() async {
        await tester.pumpWidget(const SizedBox.shrink());
        final disposing = container
            .read(localPlaybackCoordinatorProvider)
            .dispose();
        await tester.pump();
        await disposing;
        await tester.runAsync(() async {
          container.dispose();
          router.dispose();
          await player.dispose();
        });
      });
      await tester.pumpWidget(
        UncontrolledProviderScope(
          container: container,
          child: MaterialApp.router(routerConfig: router),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('雨声'));
      await tester.pumpAndSettle();
      expect(find.byType(PlayerPage), findsOneWidget);
      expect(player.state.currentTrack?.locationId, 'rain-location');
      expect(player.state.position, const Duration(seconds: 19));
      expect(player.state.playing, isTrue);

      router.go('/other');
      await tester.pumpAndSettle();
      expect(find.byType(AudioImportPage), findsNothing);
      expect(find.text('其他页面'), findsOneWidget);
      await player.seek(const Duration(seconds: 41));
      await player.pause();
      await tester.pumpAndSettle();
      expect(store.position, const Duration(seconds: 41));
      expect(tester.takeException(), isNull);
    },
  );
}

class _ProgressStore implements PlaybackProgressStore {
  Duration position = const Duration(seconds: 19);

  @override
  Future<Duration> readPosition(String locationId) async => position;

  @override
  Future<bool> save(SavedPlaybackProgress progress) async {
    position = progress.position;
    return true;
  }
}
