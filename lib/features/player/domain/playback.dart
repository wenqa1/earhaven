enum PlaybackPhase { idle, loading, ready, buffering, completed, error }

enum PlaybackMode { stopAfterTrack, continuous, repeatOne }

class PlaybackTrack {
  const PlaybackTrack({
    required this.trackId,
    required this.locationId,
    required this.title,
    required this.uri,
  });

  final String trackId;
  final String locationId;
  final String title;
  final Uri uri;
}

class PlayerSnapshot {
  const PlayerSnapshot({
    this.queue = const [],
    this.queueIndex = 0,
    this.position = Duration.zero,
    this.duration,
    this.playing = false,
    this.phase = PlaybackPhase.idle,
    this.mode = PlaybackMode.stopAfterTrack,
    this.error,
    this.sleepDeadline,
    this.sleepAfterCurrent = false,
  });

  final List<PlaybackTrack> queue;
  final int queueIndex;
  final Duration position;
  final Duration? duration;
  final bool playing;
  final PlaybackPhase phase;
  final PlaybackMode mode;
  final String? error;
  final DateTime? sleepDeadline;
  final bool sleepAfterCurrent;

  PlaybackTrack? get currentTrack => queue.isEmpty ? null : queue[queueIndex];
  bool get hasPrevious => queueIndex > 0;
  bool get hasNext => queueIndex + 1 < queue.length;
  bool get isLoading => phase == PlaybackPhase.loading;

  PlayerSnapshot copyWith({
    List<PlaybackTrack>? queue,
    int? queueIndex,
    Duration? position,
    Duration? duration,
    bool clearDuration = false,
    bool? playing,
    PlaybackPhase? phase,
    PlaybackMode? mode,
    String? error,
    bool clearError = false,
    DateTime? sleepDeadline,
    bool clearSleepDeadline = false,
    bool? sleepAfterCurrent,
  }) => PlayerSnapshot(
    queue: queue ?? this.queue,
    queueIndex: queueIndex ?? this.queueIndex,
    position: position ?? this.position,
    duration: clearDuration ? null : duration ?? this.duration,
    playing: playing ?? this.playing,
    phase: phase ?? this.phase,
    mode: mode ?? this.mode,
    error: clearError ? null : error ?? this.error,
    sleepDeadline: clearSleepDeadline
        ? null
        : sleepDeadline ?? this.sleepDeadline,
    sleepAfterCurrent: sleepAfterCurrent ?? this.sleepAfterCurrent,
  );
}

class PlaybackEngineState {
  const PlaybackEngineState({
    required this.generation,
    required this.phase,
    required this.playing,
    required this.position,
    this.duration,
  });

  final int? generation;
  final PlaybackPhase phase;
  final bool playing;
  final Duration position;
  final Duration? duration;
}

abstract interface class PlaybackEngine {
  Stream<PlaybackEngineState> get states;

  Future<Duration?> load(
    PlaybackTrack track, {
    required int generation,
    required Duration initialPosition,
  });
  Future<void> play();
  Future<void> pause();
  Future<void> stop();
  Future<void> seek(Duration position);
  Future<void> dispose();
}
