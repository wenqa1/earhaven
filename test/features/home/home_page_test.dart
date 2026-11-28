import 'dart:io';

import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/app/theme/theme_builder.dart';
import 'package:earhaven/design/components/cover_art.dart';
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

  testWidgets(
    'record shelf changes actual columns with width and text size then resumes the tapped audio',
    (tester) async {
      final tracks = List.generate(12, (index) {
        final id = String.fromCharCode(97 + index);
        return audio(
          id,
          title: index == 0 ? '雨夜森林与轻声耳语的完整录音以及适合睡前收听的自然环境声音' : '音频 $id',
        );
      });
      final harness = await _Harness.create(
        tester,
        layout: HomeLayout.cards,
        data: HomeLibrarySnapshot(
          recent: tracks,
          resume: HomeResumeAudio(
            audio: tracks[1],
            position: const Duration(seconds: 42),
            duration: const Duration(minutes: 2),
          ),
        ),
      );
      final featuredCover = find.byType(CoverArt).first;
      final featuredTitle = find.text(tracks[1].title).first;
      expect(
        tester.getTopLeft(featuredTitle).dx,
        greaterThan(tester.getBottomRight(featuredCover).dx),
      );
      Finder card(String id) => find.byKey(ValueKey('home-audio-location-$id'));
      Future<void> showShelf() async {
        tester
            .state<ScrollableState>(find.byType(Scrollable).first)
            .position
            .jumpTo(0);
        await tester.pumpAndSettle();
        await tester.scrollUntilVisible(card('a'), 300, maxScrolls: 20);
        await tester.pumpAndSettle();
      }

      await showShelf();
      final first = tester.getRect(card('a'));
      final second = tester.getRect(card('b'));
      expect(first.top, closeTo(second.top, 1));
      expect(second.left, greaterThan(first.right));
      final cover = find.descendant(
        of: card('a'),
        matching: find.byType(CoverArt),
      );
      final title = find.descendant(
        of: card('a'),
        matching: find.text(tracks.first.title),
      );
      expect(
        tester.getTopLeft(title).dy,
        greaterThan(tester.getBottomLeft(cover).dy),
      );
      expect(
        tester.getTopLeft(card('d')).dy,
        lessThan(tester.getTopLeft(card('c')).dy),
      );
      final semantics = tester.ensureSemantics();
      try {
        await tester.pump();
        expect(find.bySemanticsLabel('播放音频 b'), findsOneWidget);
      } finally {
        semantics.dispose();
      }

      harness.textScale.value = 2;
      tester
          .state<ScrollableState>(find.byType(Scrollable).first)
          .position
          .jumpTo(0);
      await tester.pumpAndSettle();
      expect(
        tester.getTopLeft(featuredTitle).dy,
        greaterThan(tester.getBottomLeft(featuredCover).dy),
      );
      await showShelf();
      expect(
        tester.getTopLeft(card('b')).dx,
        closeTo(tester.getTopLeft(card('a')).dx, 1),
      );
      expect(
        tester.getTopLeft(card('b')).dy,
        greaterThan(tester.getBottomLeft(card('a')).dy),
      );

      tester.view.physicalSize = const Size(960, 720);
      harness.textScale.value = 1;
      await showShelf();
      expect(
        tester.getTopLeft(card('d')).dy,
        closeTo(tester.getTopLeft(card('a')).dy, 1),
      );
      expect(
        tester.getTopLeft(card('d')).dx,
        greaterThan(tester.getTopLeft(card('c')).dx),
      );
      expect(
        tester.getTopLeft(card('e')).dx,
        closeTo(tester.getTopLeft(card('a')).dx, 1),
      );
      await tester.tap(card('b'));
      await tester.pumpAndSettle();
      expect(find.text('播放页面'), findsOneWidget);
      expect(harness.player.state.currentTrack?.trackId, 'b');
      expect(harness.player.state.position, const Duration(seconds: 42));
      expect(harness.player.state.queue, hasLength(12));
      expect(tester.takeException(), isNull);
    },
  );
}

LibraryAudio audio(String id, {String? title}) => LibraryAudio(
  id: id,
  locationId: 'location-$id',
  title: title ?? '音频 $id',
  locator: id.codeUnitAt(0).toRadixString(16).padLeft(64, '0'),
  sizeBytes: 1024,
);

class _Harness {
  _Harness(
    this.tester,
    this.engine,
    this.player,
    this.container,
    this.router,
    this.textScale,
  );

  final WidgetTester tester;
  final FakeEngine engine;
  final PlayerController player;
  final ProviderContainer container;
  final GoRouter router;
  final ValueNotifier<double> textScale;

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
    final scale = ValueNotifier(textScale);
    final harness = _Harness(tester, engine, player, container, router, scale);
    addTearDown(harness.dispose);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp.router(
          theme: buildDarkTheme(),
          routerConfig: router,
          builder: (context, child) => ValueListenableBuilder<double>(
            valueListenable: scale,
            builder: (context, value, child) => MediaQuery(
              data: MediaQuery.of(context)
                  .copyWith(textScaler: TextScaler.linear(value)),
              child: child!,
            ),
            child: child,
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
    textScale.dispose();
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
