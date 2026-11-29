class SavedPlaybackProgress {
  const SavedPlaybackProgress({
    required this.locationId,
    required this.position,
    this.duration,
  });

  final String locationId;
  final Duration position;
  final Duration? duration;
}

abstract interface class PlaybackProgressStore {
  Future<Duration> readPosition(String locationId);

  /// Returns false when the location was removed before this write.
  Future<bool> save(SavedPlaybackProgress progress);
}
