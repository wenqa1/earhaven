import 'dart:async';
import 'dart:io';

import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/features/home/application/home_providers.dart';
import 'package:earhaven/features/home/domain/home_library.dart';
import 'package:earhaven/features/home/presentation/home_page.dart';
import 'package:earhaven/features/importing/application/audio_import_controller.dart';
import 'package:earhaven/features/importing/presentation/audio_import_page.dart';
import 'package:earhaven/features/library/application/library_providers.dart';
import 'package:earhaven/features/library/domain/audio_library.dart';
import 'package:earhaven/features/library/domain/library_repository.dart';
import 'package:earhaven/features/library/domain/playback_progress_store.dart';
import 'package:earhaven/features/library/presentation/playlist_detail_page.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:earhaven/features/settings/application/appearance_controller.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../features/player/fake_playback_engine.dart';

enum _Entry { home, imports, playlist }

void main() {
  for (final entry in _Entry.values) {
    testWidgets(
      '${entry.name} opens the player once after a failed read is retried',
      (tester) async {
        final harness = await _Harness.create(tester, entry);
        harness.store.failReads = true;
        await harness.tapAudio('a');
        expect(find.text('暂时无法读取这段音频或播放进度，请重试。'), findsOneWidget);
        expect(harness.navigation.playerPushes, 0);
        expect(harness.engine.loaded, isEmpty);

        harness.store.failReads = false;
        await tester.tap(find.text('重试'));
        await tester.pumpAndSettle();
        expect(find.text('全屏播放器'), findsOneWidget);
        expect(harness.navigation.playerPushes, 1);
        expect(harness.player.state.currentTrack?.trackId, 'a');
        expect(harness.player.state.position, const Duration(seconds: 17));
        expect(tester.takeException(), isNull);
      },
    );
  }

  testWidgets(
    'retrying a failed progress write leaves playback navigation unchanged',
    (tester) async {
      final harness = await _Harness.create(tester, _Entry.imports);
      await harness.tapAudio('a');
      expect(harness.navigation.playerPushes, 1);
      harness.store.failWrites = true;
      await harness.player.seek(const Duration(seconds: 30));
      await harness.player.pause();
      await tester.pumpAndSettle();
      expect(find.text('播放进度暂未保存，请重试。'), findsOneWidget);

      harness.store.failWrites = false;
      await tester.tap(find.text('重试'));
      await tester.pumpAndSettle();
      expect(harness.store.saved['location-a'], const Duration(seconds: 30));
      expect(harness.navigation.playerPushes, 1);
      expect(harness.engine.loaded, ['a']);
      expect(harness.player.state.playing, isFalse);
    },
  );

  testWidgets(
    'an unloaded page cannot start or navigate after a delayed read returns',
    (tester) async {
      final harness = await _Harness.create(tester, _Entry.imports);
      final read = Completer<Duration>();
      harness.store.readGates['location-a'] = read.future;
      await harness.tapAudio('a');
      harness.router.go('/other');
      await tester.pumpAndSettle();
      read.complete(const Duration(seconds: 17));
      await tester.pumpAndSettle();
      expect(find.text('其他页面'), findsOneWidget);
      expect(harness.engine.loaded, isEmpty);
      expect(harness.navigation.playerPushes, 0);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('a retry belonging to an unloaded page cannot reopen it', (
    tester,
  ) async {
    final harness = await _Harness.create(tester, _Entry.playlist);
    harness.store.failReads = true;
    await harness.tapAudio('a');
    final retry = tester
        .widget<SnackBarAction>(find.byType(SnackBarAction))
        .onPressed;
    harness.router.go('/other');
    await tester.pumpAndSettle();
    harness.store.failReads = false;
    retry();
    await tester.pumpAndSettle();
    expect(find.text('其他页面'), findsOneWidget);
    expect(harness.engine.loaded, isEmpty);
    expect(harness.navigation.playerPushes, 0);
  });

  testWidgets(
    'a later selection wins over both a delayed read and an old retry',
    (tester) async {
      final harness = await _Harness.create(tester, _Entry.home);
      harness.store.failReads = true;
      await harness.tapAudio('a');
      final retry = tester
          .widget<SnackBarAction>(find.byType(SnackBarAction))
          .onPressed;
      harness.store.failReads = false;
      final delayed = Completer<Duration>();
      harness.store.readGates['location-a'] = delayed.future;
      await harness.tapAudio('a');
      await harness.tapAudio('b');
      delayed.complete(const Duration(seconds: 17));
      await tester.pumpAndSettle();
      expect(harness.player.state.currentTrack?.trackId, 'b');
      expect(harness.navigation.playerPushes, 1);
      harness.router.pop();
      await tester.pumpAndSettle();
      retry();
      await tester.pumpAndSettle();
      expect(harness.engine.loaded, ['b']);
      expect(harness.navigation.playerPushes, 1);
    },
  );

  testWidgets(
    'a retained but inactive page does not navigate on a late completion',
    (tester) async {
      final harness = await _Harness.create(tester, _Entry.home);
      final delayed = Completer<Duration>();
      harness.store.readGates['location-a'] = delayed.future;
      await harness.tapAudio('a');
      harness.router.push('/other');
      await tester.pumpAndSettle();
      expect(find.byType(HomePage, skipOffstage: false), findsOneWidget);
      delayed.complete(const Duration(seconds: 17));
      await tester.pumpAndSettle();
      expect(find.text('其他页面'), findsOneWidget);
      expect(harness.engine.loaded, isEmpty);
      expect(harness.navigation.playerPushes, 0);
    },
  );

  testWidgets(
    'a nested home request yields when a root page starts its first transition frame',
    (tester) async {
      final harness = await _Harness.create(
        tester,
        _Entry.home,
        nestedShell: true,
      );
      final delayed = Completer<Duration>();
      harness.store.readGates['location-a'] = delayed.future;
      await harness.tapAudio('a');
      final homeContext = tester.element(find.byType(HomePage));
      var reachedBeforeFirstFrame = false;
      void finishReadOnRouteChange() {
        if (delayed.isCompleted ||
            harness
                    .router
                    .routerDelegate
                    .currentConfiguration
                    .lastOrNull
                    ?.route
                    .path !=
                '/import/audio') {
          return;
        }
        reachedBeforeFirstFrame =
            ModalRoute.of(homeContext)?.isCurrent == true &&
            TickerMode.getNotifier(homeContext).value;
        delayed.complete(const Duration(seconds: 17));
      }

      harness.router.routerDelegate.addListener(finishReadOnRouteChange);
      harness.router.push('/import/audio');
      await tester.pump();
      await tester.pumpAndSettle();
      harness.router.routerDelegate.removeListener(finishReadOnRouteChange);
      expect(reachedBeforeFirstFrame, isTrue);
      expect(find.byType(AudioImportPage), findsOneWidget);
      expect(harness.engine.loaded, isEmpty);
      expect(harness.navigation.playerPushes, 0);
    },
  );
}

class _Harness {
  _Harness(
    this.tester,
    this.entry,
    this.store,
    this.engine,
    this.player,
    this.container,
    this.router,
    this.navigation,
  );

  final WidgetTester tester;
  final _Entry entry;
  final _ProgressStore store;
  final FakeEngine engine;
  final PlayerController player;
  final ProviderContainer container;
  final GoRouter router;
  final _NavigationCounter navigation;

  static Future<_Harness> create(
    WidgetTester tester,
    _Entry entry, {
    bool nestedShell = false,
  }) async {
    SharedPreferences.setMockInitialValues({});
    final preferences = await SharedPreferences.getInstance();
    final audio = [
      for (final id in ['a', 'b'])
        LibraryAudio(
          id: id,
          locationId: 'location-$id',
          title: '音频 $id',
          locator: id * 64,
          sizeBytes: 1024,
        ),
    ];
    final store = _ProgressStore();
    final engine = FakeEngine();
    final player = PlayerController(createEngine: () => engine);
    final container = ProviderContainer(
      overrides: [
        sharedPreferencesProvider.overrideWithValue(preferences),
        playerControllerProvider.overrideWithValue(player),
        playbackProgressStoreProvider.overrideWithValue(store),
        localPlaybackDirectoryProvider.overrideWithValue(
          () async => Directory('/application-support'),
        ),
        homeLibraryProvider.overrideWith(
          (ref) => Stream.value(HomeLibrarySnapshot(recent: audio)),
        ),
        importedAudioProvider.overrideWith((ref) => Stream.value(audio)),
        playlistDetailProvider('night').overrideWith(
          (ref) => Stream.value(
            PlaylistDetail(
              name: '夜晚',
              members: [
                for (final track in audio)
                  PlaylistMember(
                    id: track.id,
                    title: track.title,
                    audio: track,
                  ),
              ],
            ),
          ),
        ),
      ],
    );
    final navigation = _NavigationCounter();
    final rootNavigator = GlobalKey<NavigatorState>();
    final homeRoute = GoRoute(
      path: '/home',
      builder: (_, _) => const Scaffold(body: HomePage()),
    );
    final router = GoRouter(
      navigatorKey: rootNavigator,
      initialLocation: switch (entry) {
        _Entry.home => '/home',
        _Entry.imports => '/import/audio',
        _Entry.playlist => '/playlist/night',
      },
      observers: [navigation],
      routes: [
        if (nestedShell)
          StatefulShellRoute.indexedStack(
            builder: (_, _, shell) => shell,
            branches: [
              StatefulShellBranch(routes: [homeRoute]),
            ],
          )
        else
          homeRoute,
        GoRoute(
          path: '/import/audio',
          parentNavigatorKey: rootNavigator,
          builder: (_, _) => const AudioImportPage(),
        ),
        GoRoute(
          path: '/playlist/night',
          builder: (_, _) => const PlaylistDetailPage(id: 'night'),
        ),
        GoRoute(
          path: '/player',
          pageBuilder: (_, state) => MaterialPage(
            key: state.pageKey,
            name: 'player',
            child: const Scaffold(body: Text('全屏播放器')),
          ),
        ),
        GoRoute(
          path: '/other',
          builder: (_, _) => const Scaffold(body: Text('其他页面')),
        ),
      ],
    );
    final harness = _Harness(
      tester,
      entry,
      store,
      engine,
      player,
      container,
      router,
      navigation,
    );
    addTearDown(harness.dispose);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp.router(routerConfig: router),
      ),
    );
    await tester.pumpAndSettle();
    return harness;
  }

  Future<void> tapAudio(String id) async {
    final key = entry == _Entry.home ? 'home-audio-location-$id' : id;
    final tile = find.byKey(ValueKey(key));
    await tester.ensureVisible(tile);
    await tester.pumpAndSettle();
    await tester.tap(tile);
    await tester.pumpAndSettle();
  }

  Future<void> dispose() async {
    await tester.pumpWidget(const SizedBox.shrink());
    final disposing = container
        .read(localPlaybackCoordinatorProvider)
        .dispose();
    var completed = false;
    disposing.then((_) => completed = true);
    for (var attempt = 0; !completed && attempt < 20; attempt++) {
      await tester.pump(const Duration(milliseconds: 1));
    }
    expect(completed, isTrue, reason: 'Coordinator disposal must finish');
    await disposing;
    container.dispose();
    router.dispose();
    await tester.runAsync(player.dispose);
  }
}

class _ProgressStore implements PlaybackProgressStore {
  bool failReads = false;
  bool failWrites = false;
  final readGates = <String, Future<Duration>>{};
  final saved = <String, Duration>{};

  @override
  Future<Duration> readPosition(String locationId) async {
    if (failReads) throw StateError('Fixture read failure');
    final gate = readGates[locationId];
    if (gate != null) return gate;
    return saved[locationId] ?? const Duration(seconds: 17);
  }

  @override
  Future<bool> save(SavedPlaybackProgress progress) async {
    if (failWrites) throw StateError('Fixture write failure');
    saved[progress.locationId] = progress.position;
    return true;
  }
}

class _NavigationCounter extends NavigatorObserver {
  int playerPushes = 0;

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (route.settings.name == 'player') playerPushes++;
  }
}
