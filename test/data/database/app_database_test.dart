import 'package:drift/drift.dart' show Value;
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:earhaven/data/database/app_database.dart';

void main() {
  late AppDatabase database;

  setUp(() {
    database = AppDatabase.forTesting(NativeDatabase.memory());
  });

  tearDown(() async {
    await database.close();
  });

  test('creates the version-one media library schema on first open', () async {
    final tableNames = await database
        .customSelect(
          "SELECT name FROM sqlite_master "
          "WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
        )
        .map((row) => row.read<String>('name'))
        .get();
    final schemaVersion = await database
        .customSelect('PRAGMA user_version')
        .map((row) => row.read<int>('user_version'))
        .getSingle();

    expect(
      tableNames,
      containsAll([
        'creators',
        'media_series',
        'media_sources',
        'tracks',
        'track_locations',
        'tags',
        'track_tags',
        'playlists',
        'playlist_entries',
        'playback_progress',
        'import_jobs',
        'track_covers',
      ]),
    );
    expect(schemaVersion, 1);
  });

  test('removing a source keeps track metadata and removes its locations', () async {
    await database.into(database.mediaSources).insert(
      MediaSourcesCompanion.insert(
        id: 'source-1',
        kind: 'local',
        name: 'Phone',
        rootUri: 'content://test/audio',
      ),
    );
    await database.into(database.tracks).insert(
      TracksCompanion.insert(id: 'track-1', title: 'Rain sounds'),
    );
    await database.into(database.trackLocations).insert(
      TrackLocationsCompanion.insert(
        id: 'location-1',
        trackId: 'track-1',
        sourceId: 'source-1',
        locator: 'rain.mp3',
      ),
    );
    await database.into(database.playbackProgress).insert(
      PlaybackProgressCompanion.insert(
        trackLocationId: 'location-1',
        positionMs: 1250,
      ),
    );

    await (database.delete(database.mediaSources)
          ..where((source) => source.id.equals('source-1')))
        .go();

    final track = await (database.select(database.tracks)
          ..where((track) => track.id.equals('track-1')))
        .getSingleOrNull();
    final locations = await database.select(database.trackLocations).get();
    final progress = await database.select(database.playbackProgress).get();

    expect(track?.title, 'Rain sounds');
    expect(locations, isEmpty);
    expect(progress, isEmpty);
  });

  test('prevents duplicate locations for one source', () async {
    await database.into(database.mediaSources).insert(
      MediaSourcesCompanion.insert(
        id: 'source-1',
        kind: 'local',
        name: 'Phone',
        rootUri: 'content://test/audio',
      ),
    );
    await database.into(database.tracks).insert(
      TracksCompanion.insert(id: 'track-1', title: 'Rain sounds'),
    );

    final location = TrackLocationsCompanion.insert(
      id: 'location-1',
      trackId: 'track-1',
      sourceId: 'source-1',
      locator: 'rain.mp3',
    );
    await database.into(database.trackLocations).insert(location);

    await expectLater(
      database.into(database.trackLocations).insert(
            location.copyWith(id: const Value('location-2')),
          ),
      throwsA(anything),
    );
  });
}
