import 'dart:io';

import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/app/theme/theme_builder.dart';
import 'package:earhaven/features/home/application/home_providers.dart';
import 'package:earhaven/features/home/domain/home_library.dart';
import 'package:earhaven/features/home/presentation/home_page.dart';
import 'package:earhaven/features/library/domain/audio_library.dart';
import 'package:earhaven/features/library/domain/playback_progress_store.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:earhaven/features/settings/application/appearance_controller.dart';
import 'package:earhaven/features/settings/domain/appearance.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../player/fake_playback_engine.dart';

void main() {
  for (final layout in HomeLayout.values) {
    testWidgets(
      '${layout.name} plays a recent import through the shared queue',
      (tester) async {
        final data = HomeLibrarySnapshot(recent: [audio('a'), audio('b')]);
        final harness = await _Harness.create(
          tester,
          layout: layout,
          data: data,
        );
        final row = find.byKey(const ValueKey('home-audio-location-b'));
        await tester.ensureVisible(row);
        await tester.tap(row);
        await tester.pumpAndSettle();
        expect(find.text('播放页面'), findsOneWidget);
        expect(harness.player.state.currentTrack?.trackId, 'b');
        expect(harness.player.state.queue.map((track) => track.trackId), [
          'a',
          'b',
        ]);
        expect(harness.player.state.playing, isTrue);
        expect(tester.takeException(), isNull);
      },
    );
  }

  testWidgets(
    'saved audio outside recent imports resumes without duplicating its track',
    (tester) async {
      final selected = audio('old');
      final data = HomeLibrarySnapshot(
        recent: [audio('a'), audio('b')],
        resume: HomeResumeAudio(
          audio: selected,
          position: const Duration(seconds: 42),
          duration: const Duration(minutes: 2),
        ),
      );
      final harness = await _Harness.create(tester, data: data);
      await tester.tap(find.byKey(const ValueKey('home-featured-play')));
      await tester.pumpAndSettle();
      expect(harness.player.state.currentTrack?.trackId, 'old');
      expect(harness.player.state.position, const Duration(seconds: 42));
      expect(harness.player.state.queue.map((track) => track.trackId), [
        'old',
        'a',
        'b',
      ]);
    },
  );

  testWidgets(
    'changing home layouts keeps the current session and resumes it in place',
    (tester) async {
      final harness = await _Harness.create(
        tester,
        data: HomeLibrarySnapshot(recent: [audio('a')]),
      );
      await tester.tap(find.byKey(const ValueKey('home-featured-play')));
      await tester.pumpAndSettle();
      await harness.player.seek(const Duration(seconds: 23));
      await harness.player.pause();
      harness.router.go('/home');
      await tester.pumpAndSettle();
      for (final layout in HomeLayout.values) {
        harness.container
            .read(appearanceProvider.notifier)
            .setHomeLayout(layout);
        await tester.pumpAndSettle();
        expect(harness.player.state.position, const Duration(seconds: 23));
        expect(find.textContaining('已听 00:23'), findsOneWidget);
      }
      final play = find.byKey(const ValueKey('home-featured-play'));
      await tester.ensureVisible(play);
      await tester.tap(play);
      await tester.pumpAndSettle();
      expect(harness.player.state.playing, isTrue);
      expect(harness.engine.loaded, ['a']);
    },
  );

  testWidgets(
    'empty library opens import and database errors offer a working retry',
    (tester) async {
      var attempts = 0;
      final harness = await _Harness.create(
        tester,
        watch: () {
          attempts++;
          return attempts == 1
              ? Stream.error(StateError('Internal storage error'))
              : Stream.value(const HomeLibrarySnapshot());
        },
      );
      expect(find.text('首页内容暂时无法读取'), findsOneWidget);
      expect(find.text('Internal storage error'), findsNothing);
      await tester.tap(find.text('重试'));
      await tester.pumpAndSettle();
      expect(attempts, 2);
      expect(find.text('从一段音频开始'), findsOneWidget);
      expect(find.byKey(const ValueKey('home-featured-play')), findsNothing);
      await tester.tap(find.widgetWithText(FilledButton, '导入音频'));
      await tester.pumpAndSettle();
      expect(find.text('导入页面'), findsOneWidget);
      expect(harness.engine.loaded, isEmpty);
    },
  );

  testWidgets('all layouts fit phone and tablet widths at double text scale', (
    tester,
  ) async {
    final long = audio('a', title: '雨夜森林与轻声耳语的完整录音以及适合睡前收听的自然环境声音');
    final harness = await _Harness.create(
      tester,
      data: HomeLibrarySnapshot(
        recent: [long, audio('b')],
        resume: HomeResumeAudio(
          audio: long,
          position: const Duration(seconds: 42),
          duration: const Duration(minutes: 2),
        ),
      ),
      textScale: 2,
    );
    for (final viewport in [const Size(390, 844), const Size(960, 720)]) {
      tester.view.physicalSize = viewport;
      for (final layout in HomeLayout.values) {
        harness.container
            .read(appearanceProvider.notifier)
            .setHomeLayout(layout);
        await tester.pumpAndSettle();
        final play = find.byKey(const ValueKey('home-featured-play'));
        await tester.ensureVisible(play);
        await tester.pumpAndSettle();
        expect(
          play.hitTestable(),
          findsOneWidget,
          reason: '${layout.name} at $viewport',
        );
        final recent = find.byKey(const ValueKey('home-audio-location-b'));
        await tester.ensureVisible(recent);
        await tester.pumpAndSettle();
        expect(
          recent.hitTestable(),
          findsOneWidget,
          reason: '${layout.name} at $viewport',
        );
        expect(
          tester.takeException(),
          isNull,
          reason: '${layout.name} at $viewport',
        );
      }
    }
  });
}

LibraryAudio audio(String id, {String? title}) => LibraryAudio(
  id: id,
  locationId: 'location-$id',
  title: title ?? '音频 $id',
  locator: id.codeUnitAt(0).toRadixString(16).padLeft(64, '0'),
  sizeBytes: 1024,
);

class _Harness {
  _Harness(this.tester, this.engine, this.player, this.container, this.router);

  final WidgetTester tester;
  final FakeEngine engine;
  final PlayerController player;
  final ProviderContainer container;
  final GoRouter router;

  static Future<_Harness> create(
    WidgetTester tester, {
    HomeLayout layout = HomeLayout.list,
    HomeLibrarySnapshot data = const HomeLibrarySnapshot(),
    Stream<HomeLibrarySnapshot> Function()? watch,
    double textScale = 1,
  }) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1;
    SharedPreferences.setMockInitialValues({
      'appearance.homeLayout': layout.name,
    });
    final prefs = await SharedPreferences.getInstance();
    final engine = FakeEngine();
    final player = PlayerController(createEngine: () => engine);
    final container = ProviderContainer(
      overrides: [
        sharedPreferencesProvider.overrideWithValue(prefs),
        homeLibraryProvider.overrideWith(
          (ref) => watch?.call() ?? Stream.value(data),
        ),
        playerControllerProvider.overrideWithValue(player),
        playbackProgressStoreProvider.overrideWithValue(
          _ProgressStore(data.resume),
        ),
        localPlaybackDirectoryProvider.overrideWithValue(
          () async => Directory('/test-owned-audio'),
        ),
      ],
    );
    final router = GoRouter(
      initialLocation: '/home',
      routes: [
        GoRoute(
          path: '/home',
          builder: (_, _) => const Scaffold(body: HomePage()),
        ),
        GoRoute(
          path: '/player',
          builder: (_, _) => const Scaffold(body: Text('播放页面')),
        ),
        GoRoute(
          path: '/import/audio',
          builder: (_, _) => const Scaffold(body: Text('导入页面')),
        ),
        GoRoute(
          path: '/library',
          builder: (_, _) => const Scaffold(body: Text('资料库页面')),
        ),
      ],
    );
    final harness = _Harness(tester, engine, player, container, router);
    addTearDown(harness.dispose);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp.router(
          theme: buildDarkTheme(),
          routerConfig: router,
          builder: (context, child) => MediaQuery(
            data: MediaQuery.of(context)
                .copyWith(textScaler: TextScaler.linear(textScale)),
            child: child!,
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    return harness;
  }

  Future<void> dispose() async {
    await tester.pumpWidget(const SizedBox.shrink());
    final disposing = container
        .read(localPlaybackCoordinatorProvider)
        .dispose();
    await tester.pump();
    await disposing;
    container.dispose();
    router.dispose();
    await tester.runAsync(player.dispose);
    tester.view.resetPhysicalSize();
    tester.view.resetDevicePixelRatio();
  }
}

class _ProgressStore implements PlaybackProgressStore {
  _ProgressStore(this.resume);
  final HomeResumeAudio? resume;

  @override
  Future<Duration> readPosition(String locationId) async =>
      locationId == resume?.audio.locationId ? resume!.position : Duration.zero;
  @override
  Future<bool> save(SavedPlaybackProgress progress) async => true;
}
