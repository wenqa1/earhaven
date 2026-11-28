import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:earhaven/features/player/domain/playback.dart';
import 'package:earhaven/features/player/presentation/mini_player.dart';
import 'package:earhaven/features/player/presentation/player_page.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'fake_playback_engine.dart';

void main() {
  testWidgets(
    'mini player and full player share pause, resume and seek state',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final engine = FakeEngine();
      final controller = PlayerController(createEngine: () => engine);
      addTearDown(() async {
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.runAsync(controller.dispose);
      });
      await controller.playQueue([
        PlaybackTrack(
          trackId: 'a',
          locationId: 'location-a',
          title: '测试音频',
          uri: Uri.file('/audio/a.mp3'),
        ),
      ]);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [playerControllerProvider.overrideWithValue(controller)],
          child: const MaterialApp(
            home: Scaffold(
              body: Column(
                children: [
                  MiniPlayer(),
                  Expanded(child: PlayerPage()),
                ],
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('测试音频'), findsNWidgets(2));
      expect(find.byTooltip('暂停'), findsNWidgets(2));

      await tester.tap(find.byTooltip('暂停').first);
      await tester.pumpAndSettle();
      expect(controller.state.playing, isFalse);
      expect(find.byTooltip('播放'), findsNWidgets(2));

      await tester.ensureVisible(find.byTooltip('播放').last);
      await tester.tap(find.byTooltip('播放').last);
      await tester.pumpAndSettle();
      expect(controller.state.playing, isTrue);
      expect(find.byTooltip('暂停'), findsNWidgets(2));

      final slider = find.byType(Slider);
      await tester.ensureVisible(slider);
      await tester.tapAt(tester.getCenter(slider));
      await tester.pumpAndSettle();
      expect(controller.state.position.inSeconds, closeTo(60, 3));
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'empty page builds without initializing the native audio engine',
    (tester) async {
      final controller = PlayerController(
        createEngine: () => throw StateError('Must initialize on play only'),
      );
      addTearDown(() async {
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.runAsync(controller.dispose);
      });
      await tester.pumpWidget(
        ProviderScope(
          overrides: [playerControllerProvider.overrideWithValue(controller)],
          child: const MaterialApp(home: PlayerPage()),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('还没有正在播放的音频'), findsOneWidget);
      expect(find.text('单条播放'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );
}
