import 'dart:io';

import 'package:drift/native.dart';
import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/app/router.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/data/database/database_provider.dart';
import 'package:earhaven/features/library/application/library_providers.dart';
import 'package:earhaven/features/library/data/drift_audio_library.dart';
import 'package:earhaven/features/library/data/drift_library_repository.dart';
import 'package:earhaven/features/library/domain/library_repository.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:earhaven/features/player/presentation/player_page.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import '../player/fake_playback_engine.dart';

void main() {
  late AppDatabase database;
  late _PlaylistRepository repository;

  setUp(() async {
    database = AppDatabase.forTesting(NativeDatabase.memory());
    repository = _PlaylistRepository(database);
    await repository.createPlaylist('夜晚');
  });
  tearDown(() => database.close());

  Future<void> openLibrary(WidgetTester tester, PlayerController player) async {
    appRouter.go('/library');
    final container = ProviderContainer(
      overrides: [
        appDatabaseProvider.overrideWithValue(database),
        libraryRepositoryProvider.overrideWithValue(repository),
        playerControllerProvider.overrideWithValue(player),
        localPlaybackDirectoryProvider.overrideWithValue(
          () async => Directory('/application-support'),
        ),
      ],
    );
    addTearDown(() async {
      await tester.pumpWidget(const SizedBox.shrink());
      final stopping = container
          .read(localPlaybackCoordinatorProvider)
          .dispose();
      await tester.pump();
      await stopping;
      await tester.runAsync(() async {
        container.dispose();
        await player.dispose();
      });
    });
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp.router(routerConfig: appRouter),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('列表'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('夜晚'));
    await tester.pumpAndSettle();
  }

  testWidgets(
    'library adds imported audio, plays the selected entry in playlist order, and removes only membership',
    (tester) async {
      final audio = DriftAudioLibrary(database);
      await audio.registerAudio(digest: 'a' * 64, title: '海浪', sizeBytes: 120);
      await audio.registerAudio(digest: 'b' * 64, title: '溪流', sizeBytes: 80);
      final player = PlayerController(createEngine: FakeEngine.new);
      await openLibrary(tester, player);
      expect(find.text('列表还没有音频'), findsOneWidget);
      await tester.tap(find.text('添加音频'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('溪流'));
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('添加音频'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('海浪'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('海浪'));
      await tester.pumpAndSettle();
      expect(find.byType(PlayerPage), findsOneWidget);
      expect(player.state.queue.map((track) => track.title), ['溪流', '海浪']);
      expect(player.state.queueIndex, 1);
      appRouter.pop();
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('从列表移除溪流'));
      await tester.pumpAndSettle();
      expect(find.text('溪流'), findsNothing);
      appRouter.pop();
      await tester.pumpAndSettle();
      expect(find.text('1 条音频'), findsOneWidget);
      expect(await database.select(database.tracks).get(), hasLength(2));
    },
  );

  testWidgets(
    'failed detail reads, empty import and failed adds all have actionable recovery',
    (tester) async {
      repository.failRead = true;
      final player = PlayerController(createEngine: FakeEngine.new);
      await openLibrary(tester, player);
      expect(find.text('无法读取播放列表'), findsOneWidget);
      repository.failRead = false;
      await tester.tap(find.text('重试'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('添加音频'));
      await tester.pumpAndSettle();
      expect(find.text('还没有可添加的本机音频'), findsOneWidget);
      await tester.tap(find.text('去导入音频'));
      await tester.pumpAndSettle();
      expect(find.text('选择音频文件'), findsOneWidget);
      await DriftAudioLibrary(database)
          .registerAudio(digest: 'a' * 64, title: '海浪', sizeBytes: 120);
      appRouter.pop();
      await tester.pumpAndSettle();
      repository.failAdd = true;
      await tester.tap(find.text('海浪'));
      await tester.pumpAndSettle();
      expect(find.text('添加失败，请重试。'), findsOneWidget);
      repository.failAdd = false;
      await tester.tap(find.text('重试'));
      await tester.pumpAndSettle();
      expect(find.byTooltip('从列表移除海浪'), findsOneWidget);
    },
  );
}

class _PlaylistRepository extends DriftLibraryRepository {
  _PlaylistRepository(super.database);

  bool failRead = false;
  bool failAdd = false;

  @override
  Stream<PlaylistDetail?> watchPlaylist(String id) => failRead
      ? Stream.error(StateError('test read failure'))
      : super.watchPlaylist(id);

  @override
  Future<void> addLocalTrack(String playlistId, String trackId) async {
    if (failAdd) throw StateError('test write failure');
    await super.addLocalTrack(playlistId, trackId);
  }
}
