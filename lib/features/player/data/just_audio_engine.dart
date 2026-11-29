import 'dart:async';

import 'package:just_audio/just_audio.dart';

import '../domain/playback.dart';

class JustAudioEngine implements PlaybackEngine {
  JustAudioEngine() {
    _subscriptions.addAll([
      _player.playerStateStream.listen((_) => _publish()),
      _player.positionStream.listen((_) => _publish()),
      _player.durationStream.listen((_) => _publish()),
      _player.errorStream.listen(_states.addError),
    ]);
  }

  final AudioPlayer _player = AudioPlayer();
  final StreamController<PlaybackEngineState> _states =
      StreamController<PlaybackEngineState>.broadcast();
  final List<StreamSubscription<dynamic>> _subscriptions = [];

  @override
  Stream<PlaybackEngineState> get states => _states.stream;

  void _publish() {
    if (_states.isClosed) return;
    _states.add(
      PlaybackEngineState(
        generation: _player.sequenceState.currentSource?.tag as int?,
        playing: _player.playing,
        position: _player.position,
        duration: _player.duration,
        phase: switch (_player.processingState) {
          ProcessingState.idle => PlaybackPhase.idle,
          ProcessingState.loading => PlaybackPhase.loading,
          ProcessingState.buffering => PlaybackPhase.buffering,
          ProcessingState.ready => PlaybackPhase.ready,
          ProcessingState.completed => PlaybackPhase.completed,
        },
      ),
    );
  }

  @override
  Future<Duration?> load(
    PlaybackTrack track, {
    required int generation,
    required Duration initialPosition,
  }) => _player.setAudioSource(
    AudioSource.uri(track.uri, tag: generation),
    initialPosition: initialPosition,
  );

  @override
  Future<void> play() => _player.play();

  @override
  Future<void> pause() => _player.pause();

  @override
  Future<void> stop() => _player.stop();

  @override
  Future<void> seek(Duration position) => _player.seek(position);

  @override
  Future<void> dispose() async {
    for (final subscription in _subscriptions) {
      await subscription.cancel();
    }
    await _player.dispose();
    await _states.close();
  }
}
