import 'package:drift/drift.dart';

import '../../../data/database/app_database.dart';
import '../domain/audio_library.dart';

class DriftAudioLibrary implements AudioLibrary {
  DriftAudioLibrary(this._database);

  final AppDatabase _database;
  static const sourceId = 'owned-local-audio';

  @override
  Stream<List<LibraryAudio>> watchAudio() {
    return _database
        .customSelect(
          'SELECT t.id, l.id AS location_id, t.title, l.locator, l.size_bytes, l.is_available '
          'FROM tracks t JOIN track_locations l ON l.track_id = t.id '
          'WHERE l.source_id = ? ORDER BY t.created_at DESC, t.id',
          variables: [const Variable(sourceId)],
          readsFrom: {_database.tracks, _database.trackLocations},
        )
        .watch()
        .map(
          (rows) => [
            for (final row in rows)
              LibraryAudio(
                id: row.read<String>('id'),
                locationId: row.read<String>('location_id'),
                title: row.read<String>('title'),
                locator: row.read<String>('locator'),
                sizeBytes: row.read<int>('size_bytes'),
                isAvailable: row.read<bool>('is_available'),
              ),
          ],
        );
  }

  @override
  Future<bool> registerAudio({
    required String digest,
    required String title,
    required int sizeBytes,
  }) {
    if (!RegExp(r'^[a-f0-9]{64}$').hasMatch(digest) ||
        title.trim().isEmpty ||
        sizeBytes <= 0) {
      throw ArgumentError('Invalid imported audio record');
    }
    return _database.transaction(() async {
      final id = 'import-$digest';
      final existing =
          await (_database.select(_database.trackLocations)..where(
                (row) =>
                    row.sourceId.equals(sourceId) & row.locator.equals(digest),
              ))
              .getSingleOrNull();
      if (existing != null) {
        await (_database.update(
          _database.trackLocations,
        )..where((row) => row.id.equals(existing.id))).write(
          TrackLocationsCompanion(
            isAvailable: const Value(true),
            updatedAt: Value(DateTime.now()),
          ),
        );
        return false;
      }
      await _database
          .into(_database.mediaSources)
          .insert(
            MediaSourcesCompanion.insert(
              id: sourceId,
              kind: 'local',
              name: '本机导入',
              rootUri: 'earhaven://owned-audio',
            ),
            mode: InsertMode.insertOrIgnore,
          );
      await _database
          .into(_database.tracks)
          .insert(
            TracksCompanion.insert(id: id, title: title),
            mode: InsertMode.insertOrIgnore,
          );
      await _database
          .into(_database.trackLocations)
          .insert(
            TrackLocationsCompanion.insert(
              id: id,
              trackId: id,
              sourceId: sourceId,
              locator: digest,
              sizeBytes: Value(sizeBytes),
            ),
          );
      return true;
    });
  }
}
