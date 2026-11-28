import 'dart:async';

import 'package:audio_service/audio_service.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/domain/playback.dart';
import 'package:flutter_test/flutter_test.dart';

import 'fake_playback_engine.dart';

void main() {
  late FakeEngine engine;
  late PlayerController controller;

  setUp(() {
    engine = FakeEngine();
    controller = PlayerController(createEngine: () => engine);
  });
  tearDown(() => controller.dispose());

  test(
    'new state subscribers immediately receive the current paused item',
    () async {
      await controller.playQueue([track('a')]);
      await controller.pause();
      final snapshot = await controller.states.first;
      expect(snapshot.currentTrack?.trackId, 'a');
      expect(snapshot.playing, isFalse);
      expect(snapshot.phase, PlaybackPhase.ready);
    },
  );

  test(
    'plays a file, pauses, seeks, resumes, and stops without losing position',
    () async {
      await controller.playQueue([
        track('a'),
      ], initialPosition: const Duration(seconds: 12));
      expect(engine.loaded, ['a']);
      expect(controller.state.playing, isTrue);
      expect(controller.state.position, const Duration(seconds: 12));
      await controller.pause();
      expect(controller.state.playing, isFalse);
      await controller.seek(const Duration(seconds: 25));
      await controller.play();
      expect(controller.state.position, const Duration(seconds: 25));
      expect(controller.state.playing, isTrue);
      await controller.stop();
      expect(controller.state.phase, PlaybackPhase.idle);
      expect(controller.state.playing, isFalse);
      expect(controller.state.position, const Duration(seconds: 25));
    },
  );

  test(
    'default completion stops at the end instead of advancing the queue',
    () async {
      await controller.playQueue([track('a'), track('b')]);
      engine.complete();
      await flush();
      expect(controller.state.phase, PlaybackPhase.completed);
      expect(controller.state.playing, isFalse);
      expect(controller.state.currentTrack?.trackId, 'a');
      expect(controller.state.position, engine.duration);
      expect(engine.loaded, ['a']);
      await controller.play();
      expect(controller.state.position, Duration.zero);
      expect(controller.state.playing, isTrue);
    },
  );

  test(
    'continuous mode advances once and stops at the end of the queue',
    () async {
      controller.setMode(PlaybackMode.continuous);
      await controller.playQueue([track('a'), track('b')]);
      engine.complete();
      engine.complete();
      await flush();
      expect(controller.state.currentTrack?.trackId, 'b');
      expect(engine.loaded, ['a', 'b']);
      engine.complete();
      await flush();
      expect(controller.state.phase, PlaybackPhase.completed);
      expect(controller.state.playing, isFalse);
    },
  );

  test('repeat one restarts the selected item and sleep after current overrides it', () async {
    controller.setMode(PlaybackMode.repeatOne);
    await controller.playQueue([track('a'), track('b')]);
    engine.complete();
    await flush();
    expect(engine.loaded, ['a', 'a']);
    expect(controller.state.position, Duration.zero);
    controller.stopAfterCurrent();
    engine.complete();
    await flush();
    expect(controller.state.phase, PlaybackPhase.completed);
    expect(engine.loaded, ['a', 'a']);
    expect(controller.state.sleepAfterCurrent, isFalse);
  });

  test(
    'a newer play request prevents a delayed older load from starting',
    () async {
      final loadGate = Completer<void>();
      engine.nextLoadGate = loadGate.future;
      final first = controller.playQueue([track('a')]);
      await flush();
      final second = controller.playQueue([track('b')]);
      loadGate.complete();
      await Future.wait([first, second]);
      expect(engine.played, ['b']);
      expect(controller.state.currentTrack?.trackId, 'b');
      engine.emit(generation: 1, phase: PlaybackPhase.completed);
      expect(controller.state.currentTrack?.trackId, 'b');
      expect(controller.state.playing, isTrue);
    },
  );

  test('stop wins over a pending load and prevents delayed autoplay', () async {
    final loadGate = Completer<void>();
    engine.nextLoadGate = loadGate.future;
    final loading = controller.playQueue([track('a')]);
    await flush();
    final stopping = controller.stop();
    loadGate.complete();
    await Future.wait([loading, stopping]);
    expect(engine.played, isEmpty);
    expect(controller.state.phase, PlaybackPhase.idle);
    expect(controller.state.playing, isFalse);
  });

  test(
    'pause while loading is respected and playback can be resumed',
    () async {
      final loadGate = Completer<void>();
      engine.nextLoadGate = loadGate.future;
      final loading = controller.playQueue([track('a')]);
      await flush();
      final pausing = controller.pause();
      loadGate.complete();
      await Future.wait([loading, pausing]);
      expect(engine.played, isEmpty);
      expect(controller.state.playing, isFalse);
      await controller.play();
      expect(engine.played, ['a']);
    },
  );

  test(
    'the latest play intent wins over pause queued during loading',
    () async {
      final loadGate = Completer<void>();
      engine.nextLoadGate = loadGate.future;
      final loading = controller.playQueue([track('a')]);
      await flush();
      final pausing = controller.pause();
      final resuming = controller.play();
      loadGate.complete();
      await Future.wait([loading, pausing, resuming]);
      expect(controller.state.playing, isTrue);
      expect(engine.playing, isTrue);
    },
  );

  test('continuous transitions keep the background service active until final stop', () async {
    controller.setMode(PlaybackMode.continuous);
    await controller.playQueue([track('a'), track('b')]);
    final phases = <AudioProcessingState>[];
    final subscription = controller.playbackState.listen(
      (state) => phases.add(state.processingState),
    );
    engine.complete();
    await flush();
    expect(phases, isNot(contains(AudioProcessingState.idle)));
    expect(controller.state.currentTrack?.trackId, 'b');
    engine.complete();
    await flush();
    expect(phases.last, AudioProcessingState.idle);
    await subscription.cancel();
  });

  test('a stale seek cannot overwrite the next item position', () async {
    await controller.playQueue([track('a')]);
    final seekGate = Completer<void>();
    engine.nextSeekGate = seekGate.future;
    final seeking = controller.seek(const Duration(seconds: 77));
    await flush();
    final next = controller.playQueue([
      track('b'),
    ], initialPosition: const Duration(seconds: 5));
    seekGate.complete();
    await Future.wait([seeking, next]);
    expect(controller.state.currentTrack?.trackId, 'b');
    expect(controller.state.position, const Duration(seconds: 5));
  });

  test(
    'load failure is recoverable and hides the raw filesystem error',
    () async {
      engine.failNextLoad = true;
      await controller.playQueue([track('a')]);
      expect(controller.state.phase, PlaybackPhase.error);
      expect(controller.state.error, isNot(contains('/private/')));
      expect(controller.state.playing, isFalse);
      await controller.play();
      expect(controller.state.phase, PlaybackPhase.ready);
      expect(controller.state.error, isNull);
      expect(controller.state.playing, isTrue);
    },
  );

  test('next and previous use queue bounds and external pause reaches shared state', () async {
    await controller.playQueue([track('a'), track('b')]);
    await controller.skipToPrevious();
    expect(engine.loaded, ['a']);
    await controller.skipToNext();
    expect(controller.state.currentTrack?.trackId, 'b');
    await controller.skipToNext();
    expect(engine.loaded, ['a', 'b']);
    await controller.skipToPrevious();
    expect(controller.state.currentTrack?.trackId, 'a');
    engine.playing = false;
    engine.emit();
    expect(controller.state.playing, isFalse);
  });

  test('sleep deadline cancels a previous timer and stops through the same handler', () async {
    final timers = <ManualTimer>[];
    final clock = DateTime(2026, 11, 28, 12);
    final timed = PlayerController(
      createEngine: () => engine,
      now: () => clock,
      createTimer: (duration, callback) {
        final timer = ManualTimer(callback);
        timers.add(timer);
        return timer;
      },
    );
    await timed.playQueue([track('a')]);
    timed.setSleepTimer(const Duration(minutes: 15));
    timed.setSleepTimer(const Duration(minutes: 30));
    expect(timers.first.isActive, isFalse);
    expect(timed.state.sleepDeadline, clock.add(const Duration(minutes: 30)));
    timers.last.fire();
    await flush();
    expect(timed.state.playing, isFalse);
    expect(timed.state.phase, PlaybackPhase.idle);
    expect(timed.state.sleepDeadline, isNull);
    await timed.dispose();
  });

  test('rejects remote addresses at the local playback boundary', () {
    expect(
      () => controller.playQueue([
        PlaybackTrack(
          trackId: 'a',
          locationId: 'location-a',
          title: 'a',
          uri: Uri.parse('https://example.com/a.mp3'),
        ),
      ]),
      throwsArgumentError,
    );
    expect(engine.loaded, isEmpty);
  });
}

PlaybackTrack track(String id) => PlaybackTrack(
  trackId: id,
  locationId: 'location-$id',
  title: '音频 $id',
  uri: Uri.file('/audio/$id.mp3'),
);

Future<void> flush() => Future<void>.delayed(Duration.zero);

class ManualTimer implements Timer {
  ManualTimer(this.callback);
  final void Function() callback;
  bool _active = true;

  void fire() {
    if (!_active) return;
    _active = false;
    callback();
  }

  @override
  void cancel() => _active = false;
  @override
  bool get isActive => _active;
  @override
  int get tick => _active ? 0 : 1;
}
