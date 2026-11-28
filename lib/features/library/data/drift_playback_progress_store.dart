import 'package:drift/drift.dart';

import '../../../data/database/app_database.dart';
import '../domain/playback_progress_store.dart';

class DriftPlaybackProgressStore implements PlaybackProgressStore {
  DriftPlaybackProgressStore(this._database);

  final AppDatabase _database;

  @override
  Future<Duration> readPosition(String locationId) async {
    final row = await _database
        .customSelect(
          'SELECT p.position_ms, t.duration_ms '
          'FROM playback_progress p '
          'JOIN track_locations l ON l.id = p.track_location_id '
          'JOIN tracks t ON t.id = l.track_id '
          'WHERE p.track_location_id = ?',
          variables: [Variable(locationId)],
          readsFrom: {
            _database.playbackProgress,
            _database.trackLocations,
            _database.tracks,
          },
        )
        .getSingleOrNull();
    if (row == null) return Duration.zero;
    final position = row.read<int>('position_ms');
    final duration = row.readNullable<int>('duration_ms');
    if (position < 0 || duration != null && position >= duration) {
      return Duration.zero;
    }
    return Duration(milliseconds: position);
  }

  @override
  Future<bool> save(SavedPlaybackProgress progress) => _database.transaction(
    () async {
      final location = await (_database.select(
        _database.trackLocations,
      )..where((row) => row.id.equals(progress.locationId))).getSingleOrNull();
      if (location == null) return false;
      final duration = progress.duration;
      final position = progress.position.isNegative
          ? Duration.zero
          : progress.position;
      final boundedPosition = duration != null && position > duration
          ? duration
          : position;
      await _database
          .into(_database.playbackProgress)
          .insertOnConflictUpdate(
            PlaybackProgressCompanion.insert(
              trackLocationId: location.id,
              positionMs: boundedPosition.inMilliseconds,
              updatedAt: Value(DateTime.now()),
            ),
          );
      if (duration != null && duration > Duration.zero) {
        await (_database.update(_database.tracks)
              ..where((row) => row.id.equals(location.trackId)))
            .write(TracksCompanion(durationMs: Value(duration.inMilliseconds)));
      }
      return true;
    },
  );
}
