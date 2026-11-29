import 'package:drift/drift.dart';

import '../../../data/database/app_database.dart';
import '../../library/data/drift_audio_library.dart';
import '../../library/domain/audio_library.dart';
import '../domain/home_library.dart';

class DriftHomeLibrary implements HomeLibraryRepository {
  DriftHomeLibrary(this._database);

  final AppDatabase _database;

  static const _columns =
      't.id, t.title, t.created_at, t.duration_ms, '
      'l.id AS location_id, l.locator, l.size_bytes, '
      'COALESCE(p.position_ms, 0) AS position_ms';
  static const _joins =
      'FROM tracks t JOIN track_locations l ON l.track_id = t.id '
      'JOIN media_sources s ON s.id = l.source_id '
      'LEFT JOIN playback_progress p ON p.track_location_id = l.id ';
  static const _available =
      'WHERE l.source_id = ? AND l.is_available = 1 AND s.is_enabled = 1 '
      'AND length(l.locator) = 64 AND l.locator NOT GLOB \'*[^a-f0-9]*\' ';

  @override
  Stream<HomeLibrarySnapshot> watchHome() => _database
      .customSelect(
        "SELECT 'recent' AS section, * FROM ("
        'SELECT $_columns $_joins $_available '
        'ORDER BY t.created_at DESC, t.id, l.id LIMIT 12) '
        'UNION ALL '
        "SELECT 'resume' AS section, * FROM ("
        'SELECT $_columns $_joins $_available '
        'AND p.position_ms > 0 '
        'AND (t.duration_ms IS NULL OR p.position_ms < t.duration_ms) '
        'ORDER BY p.updated_at DESC, l.id LIMIT 1) '
        'ORDER BY section, created_at DESC, id, location_id',
        variables: [
          const Variable(DriftAudioLibrary.sourceId),
          const Variable(DriftAudioLibrary.sourceId),
        ],
        readsFrom: {
          _database.tracks,
          _database.trackLocations,
          _database.mediaSources,
          _database.playbackProgress,
        },
      )
      .watch()
      .map((rows) {
        final recent = <LibraryAudio>[];
        final seenTracks = <String>{};
        HomeResumeAudio? resume;
        for (final row in rows) {
          final audio = LibraryAudio(
            id: row.read<String>('id'),
            locationId: row.read<String>('location_id'),
            title: row.read<String>('title'),
            locator: row.read<String>('locator'),
            sizeBytes: row.readNullable<int>('size_bytes') ?? 0,
          );
          if (row.read<String>('section') == 'recent') {
            if (seenTracks.add(audio.id)) recent.add(audio);
          } else {
            final duration = row.readNullable<int>('duration_ms');
            resume = HomeResumeAudio(
              audio: audio,
              position: Duration(milliseconds: row.read<int>('position_ms')),
              duration: duration == null
                  ? null
                  : Duration(milliseconds: duration),
            );
          }
        }
        return HomeLibrarySnapshot(
          recent: List.unmodifiable(recent),
          resume: resume,
        );
      });
}
