import 'dart:async';
import 'dart:io';

import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/features/library/domain/audio_library.dart';
import 'package:earhaven/features/library/domain/playback_progress_store.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/domain/playback.dart';
import 'package:flutter_test/flutter_test.dart';

import '../features/player/fake_playback_engine.dart';

void main() {
  late FakeEngine engine;
  late PlayerController player;
  late MemoryProgressStore store;
  late LocalPlaybackCoordinator coordinator;
  late DateTime now;
  final audio = [libraryTrack('a'), libraryTrack('b')];

  setUp(() {
    engine = FakeEngine();
    player = PlayerController(createEngine: () => engine);
    store = MemoryProgressStore();
    now = DateTime(2026, 11, 28, 12);
    coordinator = LocalPlaybackCoordinator(
      player: player,
      getProgressStore: () => store,
      storageDirectory: () async => Directory('/application-support'),
      now: () => now,
    );
  });
  tearDown(() async {
    await coordinator.dispose();
    await player.dispose();
  });

  test('restores location progress and builds the ordered queue from owned storage', () async {
    store.positions['location-b'] = const Duration(seconds: 45);
    expect(await coordinator.playLibraryQueue(audio, index: 1), isTrue);
    await drain();
    expect(player.state.currentTrack?.trackId, 'b');
    expect(player.state.currentTrack?.locationId, 'location-b');
    expect(player.state.position, const Duration(seconds: 45));
    expect(player.state.queue.map((track) => track.trackId), ['a', 'b']);
    expect(player.state.currentTrack!.uri.path, endsWith('/audio/${'b' * 64}'));
    expect(player.state.currentTrack!.uri.path, isNot(contains('pending-')));
  });

  test('loading, failed loads and stopping an unready load preserve the old progress', () async {
    store.positions['location-a'] = const Duration(seconds: 32);
    final gate = Completer<void>();
    engine.nextLoadGate = gate.future;
    await coordinator.playLibraryQueue(audio, index: 0);
    await drain();
    expect(player.state.phase, PlaybackPhase.loading);
    await coordinator.flush();
    expect(store.writes, isEmpty);
    engine.failNextLoad = true;
    gate.complete();
    await drain();
    expect(player.state.phase, PlaybackPhase.error);
    await player.stop();
    await coordinator.flush();
    expect(store.positions['location-a'], const Duration(seconds: 32));
    expect(store.writes, isEmpty);
  });

  test(
    'saves a valid position every five seconds, on pause and on stop',
    () async {
      await coordinator.playLibraryQueue(audio, index: 0);
      await drain();
      engine.position = const Duration(seconds: 4);
      now = now.add(const Duration(seconds: 4));
      engine.emit();
      await drain();
      expect(store.writes, isEmpty);
      engine.position = const Duration(seconds: 5);
      now = now.add(const Duration(seconds: 1));
      engine.emit();
      await drain();
      expect(store.positions['location-a'], const Duration(seconds: 5));
      engine.position = const Duration(seconds: 9);
      engine.emit();
      await player.pause();
      await drain();
      expect(store.positions['location-a'], const Duration(seconds: 9));
      await player.play();
      engine.position = const Duration(seconds: 13);
      engine.emit();
      await drain();
      await player.stop();
      await drain();
      expect(store.positions['location-a'], const Duration(seconds: 13));
    },
  );

  test(
    'switching through player controls saves the previous location',
    () async {
      await coordinator.playLibraryQueue(audio, index: 0);
      await drain();
      await player.seek(const Duration(seconds: 21));
      await player.skipToNext();
      await drain();
      expect(store.positions['location-a'], const Duration(seconds: 21));
      expect(player.state.currentTrack?.trackId, 'b');
    },
  );

  test(
    'completion clears the resume position and stores the learned duration',
    () async {
      await coordinator.playLibraryQueue(audio, index: 0);
      await drain();
      await player.seek(const Duration(seconds: 33));
      await coordinator.flush();
      engine.complete();
      await drain();
      expect(store.positions['location-a'], Duration.zero);
      expect(store.writes.last.duration, engine.duration);
      await coordinator.playLibraryQueue(audio, index: 0);
      await drain();
      expect(player.state.position, Duration.zero);
    },
  );

  test(
    'disposal captures completion even before its queued state event arrives',
    () async {
      await coordinator.playLibraryQueue(audio, index: 0);
      await drain();
      await player.seek(const Duration(seconds: 33));
      await coordinator.flush();
      engine.complete();
      await coordinator.dispose();
      expect(store.positions['location-a'], Duration.zero);
    },
  );

  test(
    'write failures expose a retry and retain the latest unsaved progress',
    () async {
      final messages = <String>[];
      final retries = <void Function()>[];
      await coordinator.playLibraryQueue(
        audio,
        index: 0,
        onPersistenceError: (message, retry) {
          messages.add(message);
          retries.add(retry);
        },
      );
      await drain();
      store.failWrites = true;
      await player.seek(const Duration(seconds: 18));
      await player.pause();
      await drain();
      expect(messages, ['播放进度暂未保存，请重试。']);
      expect(store.positions['location-a'], isNull);
      store.failWrites = false;
      retries.single();
      await drain();
      expect(store.positions['location-a'], const Duration(seconds: 18));
      expect(messages.join(), isNot(contains('/private/')));
    },
  );

  test(
    'a slower old resume read never replaces a newer requested audio',
    () async {
      final oldRead = Completer<Duration>();
      store.readGates['location-a'] = oldRead.future;
      final first = coordinator.playLibraryQueue(audio, index: 0);
      await drain();
      expect(await coordinator.playLibraryQueue(audio, index: 1), isTrue);
      await drain();
      oldRead.complete(const Duration(seconds: 90));
      expect(await first, isFalse);
      await drain();
      expect(engine.played, ['b']);
      expect(player.state.currentTrack?.trackId, 'b');
    },
  );

  test('a read failure does not start from zero and can be retried', () async {
    final retries = <void Function()>[];
    store.positions['location-a'] = const Duration(seconds: 27);
    store.failReads = true;
    expect(
      await coordinator.playLibraryQueue(
        audio,
        index: 0,
        onPersistenceError: (_, retry) => retries.add(retry),
      ),
      isFalse,
    );
    expect(engine.loaded, isEmpty);
    store.failReads = false;
    retries.single();
    await drain();
    expect(player.state.position, const Duration(seconds: 27));
  });

  for (final pause in [false, true]) {
    test(
      '${pause ? 'pause' : 'stop'} from the player cancels an outstanding queue lookup',
      () async {
        await coordinator.playLibraryQueue(audio, index: 0);
        await drain();
        final pendingRead = Completer<Duration>();
        store.readGates['location-b'] = pendingRead.future;
        final next = coordinator.playLibraryQueue(audio, index: 1);
        await drain();
        if (pause) {
          await player.pause();
        } else {
          await player.stop();
        }
        pendingRead.complete(const Duration(seconds: 40));
        expect(await next, isFalse);
        await drain();
        expect(player.state.currentTrack?.trackId, 'a');
        expect(player.state.playing, isFalse);
        expect(engine.loaded, ['a']);
      },
    );
  }

  test(
    'invalid imported locators cannot escape the owned audio directory',
    () async {
      final result = await coordinator.playLibraryQueue([
        const LibraryAudio(
          id: 'a',
          locationId: 'location-a',
          title: 'audio',
          locator: '../private',
          sizeBytes: 1,
        ),
      ], index: 0);
      expect(result, isFalse);
      expect(engine.loaded, isEmpty);
    },
  );
}

LibraryAudio libraryTrack(String id) => LibraryAudio(
  id: id,
  locationId: 'location-$id',
  title: '音频 $id',
  locator: id * 64,
  sizeBytes: 1024,
);

Future<void> drain() => Future<void>.delayed(Duration.zero);

class MemoryProgressStore implements PlaybackProgressStore {
  final positions = <String, Duration>{};
  final readGates = <String, Future<Duration>>{};
  final writes = <SavedPlaybackProgress>[];
  bool failWrites = false;
  bool failReads = false;

  @override
  Future<Duration> readPosition(String locationId) async {
    if (failReads) throw StateError('Cannot read /private/database');
    final gate = readGates[locationId];
    if (gate != null) return gate;
    return positions[locationId] ?? Duration.zero;
  }

  @override
  Future<bool> save(SavedPlaybackProgress progress) async {
    if (failWrites) throw StateError('Cannot write /private/database');
    positions[progress.locationId] = progress.position;
    writes.add(progress);
    return true;
  }
}
