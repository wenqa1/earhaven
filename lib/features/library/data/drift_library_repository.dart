import 'dart:convert';
import 'dart:math';

import 'package:drift/drift.dart';

import '../../../data/database/app_database.dart';
import '../domain/audio_library.dart';
import '../domain/library_repository.dart';
import 'drift_audio_library.dart';

class DriftLibraryRepository implements LibraryRepository {
  DriftLibraryRepository(this._database);

  final AppDatabase _database;

  @override
  Stream<List<LibraryGroup>> watchGroups(LibraryView view) {
    final query = switch (view) {
      LibraryView.creators => _database.customSelect(
        'SELECT c.id, c.name, COUNT(t.id) AS track_count '
        'FROM creators c LEFT JOIN tracks t ON t.creator_id = c.id '
        'GROUP BY c.id ORDER BY c.name COLLATE NOCASE, c.id',
        readsFrom: {_database.creators, _database.tracks},
      ),
      LibraryView.folders => _database.customSelect(
        'SELECT json_array(s.id, l.folder_path) AS id, '
        "s.name || CASE WHEN l.folder_path = '' THEN '' "
        "ELSE ' / ' || l.folder_path END AS name, "
        'COUNT(DISTINCT l.track_id) AS track_count '
        'FROM track_locations l JOIN media_sources s ON s.id = l.source_id '
        'GROUP BY s.id, l.folder_path ORDER BY name COLLATE NOCASE, id',
        readsFrom: {_database.trackLocations, _database.mediaSources},
      ),
      LibraryView.tags => _database.customSelect(
        'SELECT t.id, t.name, COUNT(tt.track_id) AS track_count '
        'FROM tags t LEFT JOIN track_tags tt ON tt.tag_id = t.id '
        'GROUP BY t.id ORDER BY t.name COLLATE NOCASE, t.id',
        readsFrom: {_database.tags, _database.trackTags},
      ),
      LibraryView.playlists => _database.customSelect(
        'SELECT p.id, p.name, COUNT(e.track_id) AS track_count '
        'FROM playlists p LEFT JOIN playlist_entries e ON e.playlist_id = p.id '
        'GROUP BY p.id ORDER BY p.created_at DESC, p.id',
        readsFrom: {_database.playlists, _database.playlistEntries},
      ),
    };
    return query.watch().map(
      (rows) => [
        for (final row in rows)
          LibraryGroup(
            id: row.read<String>('id'),
            name: row.read<String>('name'),
            trackCount: row.read<int>('track_count'),
          ),
      ],
    );
  }

  @override
  Future<String> createPlaylist(String name) async {
    final title = _validateName(name);
    final random = Random.secure();
    final id = base64Url.encode(List.generate(16, (_) => random.nextInt(256)));
    await _database
        .into(_database.playlists)
        .insert(PlaylistsCompanion.insert(id: id, name: title));
    return id;
  }

  @override
  Future<void> renamePlaylist(String id, String name) async {
    final title = _validateName(name);
    final count =
        await (_database.update(
          _database.playlists,
        )..where((playlist) => playlist.id.equals(id))).write(
          PlaylistsCompanion(
            name: Value(title),
            updatedAt: Value(DateTime.now()),
          ),
        );
    if (count == 0) throw StateError('Playlist no longer exists');
  }

  @override
  Future<void> deletePlaylist(String id) async {
    await (_database.delete(
      _database.playlists,
    )..where((playlist) => playlist.id.equals(id))).go();
  }

  @override
  Stream<PlaylistDetail?> watchPlaylist(String id) {
    return _database
        .customSelect(
          'SELECT p.name, t.id, t.title, l.id AS location_id, l.locator, l.size_bytes '
          'FROM playlists p '
          'LEFT JOIN playlist_entries e ON e.playlist_id = p.id '
          'LEFT JOIN tracks t ON t.id = e.track_id '
          'LEFT JOIN track_locations l ON l.id = ('
          'SELECT MIN(id) FROM track_locations WHERE track_id = t.id '
          'AND source_id = ? AND is_available) '
          'WHERE p.id = ? ORDER BY e.position',
          variables: [const Variable(DriftAudioLibrary.sourceId), Variable(id)],
          readsFrom: {
            _database.playlists,
            _database.playlistEntries,
            _database.tracks,
            _database.trackLocations,
          },
        )
        .watch()
        .map((rows) {
          if (rows.isEmpty) return null;
          final members = <PlaylistMember>[];
          for (final row in rows) {
            final trackId = row.readNullable<String>('id');
            if (trackId == null) continue;
            final title = row.read<String>('title');
            final locationId = row.readNullable<String>('location_id');
            members.add(
              PlaylistMember(
                id: trackId,
                title: title,
                audio: locationId == null
                    ? null
                    : LibraryAudio(
                        id: trackId,
                        locationId: locationId,
                        title: title,
                        locator: row.read<String>('locator'),
                        sizeBytes: row.readNullable<int>('size_bytes') ?? 0,
                      ),
              ),
            );
          }
          return PlaylistDetail(
            name: rows.first.read<String>('name'),
            members: members,
          );
        });
  }

  @override
  Future<void> addLocalTrack(String playlistId, String trackId) {
    return _database.transaction(() async {
      final available =
          await (_database.select(_database.trackLocations)
                ..where(
                  (row) =>
                      row.trackId.equals(trackId) &
                      row.sourceId.equals(DriftAudioLibrary.sourceId) &
                      row.isAvailable,
                )
                ..limit(1))
              .getSingleOrNull();
      if (available == null) throw StateError('Local audio is unavailable');
      await _database.customInsert(
        'INSERT INTO playlist_entries (playlist_id, track_id, position) '
        'SELECT ?, ?, COALESCE(MAX(position), -1) + 1 FROM playlist_entries '
        'WHERE playlist_id = ? ON CONFLICT(playlist_id, track_id) DO NOTHING',
        variables: [
          Variable(playlistId),
          Variable(trackId),
          Variable(playlistId),
        ],
        updates: {_database.playlistEntries},
      );
    });
  }

  @override
  Future<void> removeTrack(String playlistId, String trackId) async {
    await (_database.delete(_database.playlistEntries)..where(
          (row) =>
              row.playlistId.equals(playlistId) & row.trackId.equals(trackId),
        ))
        .go();
  }

  String _validateName(String name) {
    final trimmed = name.trim();
    if (trimmed.isEmpty || trimmed.runes.length > 100) {
      throw ArgumentError('Playlist name must contain 1 to 100 characters');
    }
    return trimmed;
  }
}
