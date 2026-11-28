import 'dart:async';
import 'dart:io';

import 'package:drift/native.dart';
import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/data/database/database_provider.dart';
import 'package:earhaven/features/library/domain/audio_library.dart';
import 'package:earhaven/features/library/domain/playback_progress_store.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import '../features/player/fake_playback_engine.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late PlayerController player;
  late ProviderContainer container;
  late LocalPlaybackCoordinator coordinator;
  late List<_ProgressStore> stores;
  final audio = [
    LibraryAudio(
      id: 'a',
      locationId: 'location-a',
      title: '雨声',
      locator: 'a' * 64,
      sizeBytes: 1024,
    ),
  ];

  setUp(() {
    player = PlayerController(createEngine: FakeEngine.new);
    stores = [_ProgressStore(), _ProgressStore()];
    var createdStores = 0;
    container = ProviderContainer(
      overrides: [
        playerControllerProvider.overrideWithValue(player),
        localPlaybackDirectoryProvider.overrideWithValue(
          () async => Directory('/application-support'),
        ),
        appDatabaseProvider.overrideWith((ref) {
          final database = AppDatabase.forTesting(NativeDatabase.memory());
          ref.onDispose(() => unawaited(database.close()));
          return database;
        }),
        playbackProgressStoreProvider.overrideWith((ref) {
          ref.watch(appDatabaseProvider);
          final store = stores[createdStores++];
          ref.onDispose(() => store.closed = true);
          return store;
        }),
      ],
    );
    // This matches the list page: read once, with no persistent provider listener.
    coordinator = container.read(localPlaybackCoordinatorProvider);
  });

  tearDown(() async {
    await coordinator.dispose();
    container.dispose();
    await player.dispose();
  });

  test(
    'read-only coordinator obtains a rebuilt store after database invalidation',
    () async {
      await coordinator.playLibraryQueue(audio, index: 0);
      await drain();
      await player.seek(const Duration(seconds: 33));
      container.invalidate(appDatabaseProvider);
      await container.pump();
      await player.pause();
      await drain();
      expect(stores[1].positions['location-a'], const Duration(seconds: 33));
      expect(stores[0].closed, isTrue);
      expect(stores[0].closedWrites, 0);
      expect(
        container.read(localPlaybackCoordinatorProvider),
        same(coordinator),
      );
    },
  );

  test('pending writes survive database reconstruction and retry into its new store', () async {
    stores[0].failWrites = true;
    final messages = <String>[];
    await coordinator.playLibraryQueue(
      audio,
      index: 0,
      onPersistenceError: (message, _) => messages.add(message),
    );
    await drain();
    await player.seek(const Duration(seconds: 18));
    await player.pause();
    await drain();
    expect(messages, ['播放进度暂未保存，请重试。']);
    container.invalidate(appDatabaseProvider);
    await container.pump();
    await coordinator.retryPending();
    expect(stores[1].positions['location-a'], const Duration(seconds: 18));
    expect(stores[0].closedWrites, 0);
    expect(container.read(localPlaybackCoordinatorProvider), same(coordinator));
  });
}

Future<void> drain() => Future<void>.delayed(Duration.zero);

class _ProgressStore implements PlaybackProgressStore {
  final positions = <String, Duration>{};
  bool closed = false;
  bool failWrites = false;
  int closedWrites = 0;

  @override
  Future<Duration> readPosition(String locationId) async {
    if (closed) throw StateError('Closed storage');
    return positions[locationId] ?? Duration.zero;
  }

  @override
  Future<bool> save(SavedPlaybackProgress progress) async {
    if (closed) closedWrites++;
    if (closed || failWrites) throw StateError('Unavailable storage');
    positions[progress.locationId] = progress.position;
    return true;
  }
}
