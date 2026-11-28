import 'dart:async';

import 'package:earhaven/features/player/domain/playback.dart';

class FakeEngine implements PlaybackEngine {
  final events = StreamController<PlaybackEngineState>.broadcast(sync: true);
  final loaded = <String>[];
  final played = <String>[];
  final duration = const Duration(minutes: 2);
  Future<void>? nextLoadGate;
  Future<void>? nextSeekGate;
  bool failNextLoad = false;
  int? generation;
  String? selected;
  bool playing = false;
  Duration position = Duration.zero;

  @override
  Stream<PlaybackEngineState> get states => events.stream;

  @override
  Future<Duration?> load(
    PlaybackTrack track, {
    required int generation,
    required Duration initialPosition,
  }) async {
    final gate = nextLoadGate;
    nextLoadGate = null;
    await gate;
    if (failNextLoad) {
      failNextLoad = false;
      throw StateError('Cannot open /private/personal-audio.mp3');
    }
    this.generation = generation;
    selected = track.trackId;
    position = initialPosition;
    loaded.add(track.trackId);
    emit();
    return duration;
  }

  void emit({int? generation, PlaybackPhase phase = PlaybackPhase.ready}) {
    events.add(
      PlaybackEngineState(
        generation: generation ?? this.generation,
        phase: phase,
        playing: playing,
        position: position,
        duration: duration,
      ),
    );
  }

  void complete() {
    position = duration;
    emit(phase: PlaybackPhase.completed);
  }

  @override
  Future<void> play() async {
    playing = true;
    played.add(selected!);
    emit();
  }

  @override
  Future<void> pause() async {
    playing = false;
    emit();
  }

  @override
  Future<void> stop() async {
    playing = false;
    emit(phase: PlaybackPhase.idle);
  }

  @override
  Future<void> seek(Duration position) async {
    final gate = nextSeekGate;
    nextSeekGate = null;
    await gate;
    this.position = position;
    emit();
  }

  @override
  Future<void> dispose() => events.close();
}
