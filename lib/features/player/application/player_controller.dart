import 'dart:async';

import 'package:audio_service/audio_service.dart';

import '../domain/playback.dart';

class PlayerController extends BaseAudioHandler {
  PlayerController({
    required this.createEngine,
    this.initialize,
    Timer Function(Duration, void Function())? createTimer,
    DateTime Function()? now,
  }) : _createTimer = createTimer ?? Timer.new,
       _now = now ?? DateTime.now;

  final PlaybackEngine Function() createEngine;
  final Future<void> Function(PlayerController)? initialize;
  final Timer Function(Duration, void Function()) _createTimer;
  final DateTime Function() _now;
  final StreamController<PlayerSnapshot> _states =
      StreamController<PlayerSnapshot>.broadcast();
  PlayerSnapshot _state = const PlayerSnapshot();
  PlaybackEngine? _engine;
  StreamSubscription<PlaybackEngineState>? _subscription;
  Future<void>? _initialization;
  Future<void> _commands = Future<void>.value();
  Timer? _sleepTimer;
  int _generation = 0;
  int _transportRevision = 0;
  bool _shouldPlay = false;
  bool _acceptEvents = false;
  bool _completionHandled = false;
  bool _disposed = false;

  PlayerSnapshot get state => _state;
  int get transportRevision => _transportRevision;
  Stream<PlayerSnapshot> get states => Stream<PlayerSnapshot>.multi((listener) {
    final subscription = _states.stream.listen(
      listener.addSync,
      onError: listener.addErrorSync,
      onDone: listener.closeSync,
    );
    listener.addSync(_state);
    listener.onCancel = subscription.cancel;
  }, isBroadcast: true);

  Future<void> playQueue(
    List<PlaybackTrack> tracks, {
    int initialIndex = 0,
    Duration initialPosition = Duration.zero,
  }) {
    if (tracks.isEmpty) return stop();
    RangeError.checkValidIndex(initialIndex, tracks, 'initialIndex');
    if (tracks.any(
      (track) =>
          track.trackId.isEmpty ||
          track.locationId.isEmpty ||
          !const {'file', 'content'}.contains(track.uri.scheme),
    )) {
      throw ArgumentError('播放需要有效的音频标识与本机文件 URI');
    }
    final immutableTracks = List<PlaybackTrack>.unmodifiable(tracks);
    _transportRevision++;
    queue.add(immutableTracks.map(_mediaItem).toList(growable: false));
    _state = _state.copyWith(queue: immutableTracks, queueIndex: initialIndex);
    return _load(initialPosition);
  }

  Future<void> _ensureInitialized() async {
    _engine ??= createEngine();
    _subscription ??= _engine!.states.listen(
      _onEngineState,
      onError: (Object error, StackTrace stack) {
        if (_acceptEvents) _fail(_generation);
      },
    );
    _initialization ??= initialize?.call(this) ?? Future<void>.value();
    try {
      await _initialization;
    } catch (_) {
      _initialization = null;
      rethrow;
    }
  }

  Future<void> _load(Duration position) {
    final generation = ++_generation;
    final track = _state.currentTrack!;
    _shouldPlay = true;
    _acceptEvents = false;
    _completionHandled = false;
    _emit(
      _state.copyWith(
        phase: PlaybackPhase.loading,
        playing: true,
        position: position.isNegative ? Duration.zero : position,
        clearDuration: true,
        clearError: true,
      ),
    );
    mediaItem.add(_mediaItem(track));
    return _enqueue(generation, () async {
      await _ensureInitialized();
      if (!_isCurrent(generation)) return;
      await _engine!.pause();
      if (!_isCurrent(generation)) return;
      final duration = await _engine!
          .load(track, generation: generation, initialPosition: _state.position)
          .timeout(const Duration(seconds: 20));
      if (!_isCurrent(generation)) return;
      _acceptEvents = true;
      _emit(_state.copyWith(phase: PlaybackPhase.ready, duration: duration));
      mediaItem.add(_mediaItem(track, duration));
      if (_shouldPlay) _start(generation);
    });
  }

  Future<void> _enqueue(int generation, Future<void> Function() action) {
    final command = _commands.then((_) async {
      if (!_isCurrent(generation)) return;
      try {
        await action();
      } catch (_) {
        _fail(generation);
      }
    });
    _commands = command;
    return command;
  }

  bool _isCurrent(int generation) => !_disposed && generation == _generation;

  void _start(int generation) {
    _emit(_state.copyWith(playing: true, clearError: true));
    // just_audio's play future lasts until playback pauses or completes.
    unawaited(_engine!.play().catchError((Object _) => _fail(generation)));
  }

  void _fail(int generation) {
    if (!_isCurrent(generation)) return;
    _shouldPlay = false;
    _acceptEvents = false;
    _emit(
      _state.copyWith(
        phase: PlaybackPhase.error,
        playing: false,
        error: '无法播放这段音频。请检查文件是否存在、访问权限或文件格式，然后重试。',
      ),
    );
    final engine = _engine;
    if (engine != null) {
      unawaited(
        _enqueue(generation, () async {
          // The original playback error stays visible if releasing also fails.
          await engine.stop().catchError((Object _) {});
        }),
      );
    }
  }

  void _onEngineState(PlaybackEngineState event) {
    if (!_acceptEvents || !_isCurrent(event.generation ?? -1)) return;
    if (event.duration != null && event.duration != _state.duration) {
      mediaItem.add(_mediaItem(_state.currentTrack!, event.duration));
    }
    _emit(
      _state.copyWith(
        phase: event.phase,
        playing: event.phase == PlaybackPhase.completed ? false : event.playing,
        position: event.position,
        duration: event.duration,
      ),
    );
    if (event.phase == PlaybackPhase.completed && !_completionHandled) {
      _completionHandled = true;
      unawaited(_complete());
    }
  }

  Future<void> _complete() async {
    if (_state.sleepAfterCurrent) {
      clearSleepTimer();
      return _stop(completed: true);
    }
    switch (_state.mode) {
      case PlaybackMode.stopAfterTrack:
        return _stop(completed: true);
      case PlaybackMode.continuous:
        if (_state.hasNext) return _selectQueueItem(_state.queueIndex + 1);
        return _stop(completed: true);
      case PlaybackMode.repeatOne:
        return _load(Duration.zero);
    }
  }

  @override
  Future<void> play() {
    if (_state.currentTrack == null) return Future<void>.value();
    _transportRevision++;
    _shouldPlay = true;
    if (_state.isLoading) {
      _emit(_state.copyWith(playing: true));
      return _commands;
    }
    if (const {
      PlaybackPhase.idle,
      PlaybackPhase.error,
      PlaybackPhase.completed,
    }.contains(_state.phase)) {
      return _load(
        _state.phase == PlaybackPhase.completed
            ? Duration.zero
            : _state.position,
      );
    }
    final generation = _generation;
    return _enqueue(generation, () async {
      if (_shouldPlay) _start(generation);
    });
  }

  @override
  Future<void> pause() {
    _transportRevision++;
    _shouldPlay = false;
    _emit(_state.copyWith(playing: false));
    return _enqueue(_generation, () async {
      if (!_shouldPlay) await _engine?.pause();
    });
  }

  Future<void> togglePlayPause() => _state.playing ? pause() : play();

  @override
  Future<void> stop() {
    _transportRevision++;
    return _stop();
  }

  Future<void> _stop({bool completed = false}) {
    final generation = ++_generation;
    _shouldPlay = false;
    _acceptEvents = false;
    _emit(
      _state.copyWith(
        playing: false,
        phase: completed ? PlaybackPhase.completed : PlaybackPhase.idle,
        clearError: true,
      ),
    );
    return _enqueue(generation, () async => _engine?.stop());
  }

  @override
  Future<void> seek(Duration position) {
    if (_state.currentTrack == null) return Future<void>.value();
    _transportRevision++;
    final duration = _state.duration;
    final target = position.isNegative
        ? Duration.zero
        : duration != null && position > duration
        ? duration
        : position;
    final generation = _generation;
    return _enqueue(generation, () async {
      await _engine?.seek(target);
      if (!_isCurrent(generation)) return;
      _emit(
        _state.copyWith(
          position: target,
          phase: _state.phase == PlaybackPhase.completed
              ? PlaybackPhase.idle
              : _state.phase,
        ),
      );
    });
  }

  @override
  Future<void> skipToNext() => _state.hasNext
      ? skipToQueueItem(_state.queueIndex + 1)
      : Future<void>.value();

  @override
  Future<void> skipToPrevious() => _state.hasPrevious
      ? skipToQueueItem(_state.queueIndex - 1)
      : Future<void>.value();

  @override
  Future<void> skipToQueueItem(int index) {
    if (index < 0 || index >= _state.queue.length) return Future<void>.value();
    _transportRevision++;
    return _selectQueueItem(index);
  }

  Future<void> _selectQueueItem(int index) {
    _state = _state.copyWith(queueIndex: index);
    return _load(Duration.zero);
  }

  void setMode(PlaybackMode mode) => _emit(_state.copyWith(mode: mode));

  @override
  Future<void> setRepeatMode(AudioServiceRepeatMode repeatMode) async {
    setMode(
      repeatMode == AudioServiceRepeatMode.one
          ? PlaybackMode.repeatOne
          : PlaybackMode.stopAfterTrack,
    );
  }

  void setSleepTimer(Duration duration) {
    if (duration <= Duration.zero) {
      clearSleepTimer();
      return;
    }
    _sleepTimer?.cancel();
    _sleepTimer = _createTimer(duration, () {
      clearSleepTimer();
      unawaited(stop());
    });
    _emit(
      _state.copyWith(
        sleepDeadline: _now().add(duration),
        sleepAfterCurrent: false,
      ),
    );
  }

  void stopAfterCurrent() {
    _sleepTimer?.cancel();
    _sleepTimer = null;
    _emit(_state.copyWith(sleepAfterCurrent: true, clearSleepDeadline: true));
  }

  void clearSleepTimer() {
    _sleepTimer?.cancel();
    _sleepTimer = null;
    _emit(_state.copyWith(sleepAfterCurrent: false, clearSleepDeadline: true));
  }

  MediaItem _mediaItem(PlaybackTrack track, [Duration? duration]) =>
      MediaItem(id: track.locationId, title: track.title, duration: duration);

  void _emit(PlayerSnapshot value) {
    if (_disposed) return;
    _state = value;
    _states.add(value);
    final controls = <MediaControl>[
      if (value.hasPrevious) MediaControl.skipToPrevious,
      value.playing ? MediaControl.pause : MediaControl.play,
      if (value.hasNext) MediaControl.skipToNext,
      MediaControl.stop,
    ];
    playbackState.add(
      PlaybackState(
        controls: controls,
        systemActions: const {MediaAction.seek},
        androidCompactActionIndices: List<int>.generate(
          controls.length > 3 ? 3 : controls.length,
          (index) => index,
        ),
        processingState: switch (value.phase) {
          PlaybackPhase.idle => AudioProcessingState.idle,
          PlaybackPhase.loading => AudioProcessingState.loading,
          PlaybackPhase.buffering => AudioProcessingState.buffering,
          PlaybackPhase.ready => AudioProcessingState.ready,
          // Keep the service alive between continuous/repeating items. Only an
          // explicit end-of-track stop releases the foreground service.
          PlaybackPhase.completed =>
            _acceptEvents
                ? AudioProcessingState.completed
                : AudioProcessingState.idle,
          PlaybackPhase.error => AudioProcessingState.idle,
        },
        playing: value.playing,
        updatePosition: value.position,
        queueIndex: value.currentTrack == null ? null : value.queueIndex,
        repeatMode: value.mode == PlaybackMode.repeatOne
            ? AudioServiceRepeatMode.one
            : AudioServiceRepeatMode.none,
        errorCode: value.error == null ? null : 1,
        errorMessage: value.error,
      ),
    );
  }

  Future<void> dispose() async {
    _disposed = true;
    _generation++;
    _sleepTimer?.cancel();
    await _subscription?.cancel();
    await _engine?.dispose();
    await _states.close();
  }
}
