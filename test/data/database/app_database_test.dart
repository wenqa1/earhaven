import 'dart:convert';
import 'dart:io';

import 'package:drift/drift.dart' show Value;
import 'package:drift/native.dart';
import 'package:drift_dev/api/migrations_native.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  AppDatabase createDatabase() {
    final database = AppDatabase.forTesting(NativeDatabase.memory());
    addTearDown(database.close);
    return database;
  }

  test('creates the current media library schema on first open', () async {
    final database = createDatabase();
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
    expect(schemaVersion, 2);
  });

  for (final version in [1, 2]) {
    test(
      'the committed version $version snapshot opens as the current database',
      () async {
        final snapshot = jsonDecode(
          await File('drift_schemas/app_database/drift_schema_v$version.json')
              .readAsString(),
        ) as Map<String, dynamic>;
        final schema = snapshot['fixed_sql'] as List<dynamic>;
        final database = AppDatabase.forTesting(
          NativeDatabase.memory(
            setup: (raw) {
              for (final entity in schema.cast<Map<String, dynamic>>()) {
                final sql = (entity['sql'] as List<dynamic>)
                    .cast<Map<String, dynamic>>()
                    .singleWhere(
                      (statement) => statement['dialect'] == 'sqlite',
                    );
                raw.execute(sql['sql'] as String);
              }
              raw.execute('PRAGMA user_version = $version');
            },
          ),
        );
        addTearDown(database.close);
        await database.validateDatabaseSchema();
      },
    );
  }

  test(
    'upgrading version one adds credential references and preserves user data',
    () async {
      final snapshot = jsonDecode(
        await File('drift_schemas/app_database/drift_schema_v1.json')
            .readAsString(),
      ) as Map<String, dynamic>;
      final database = AppDatabase.forTesting(
        NativeDatabase.memory(
          setup: (raw) {
            for (final entity
                in (snapshot['fixed_sql'] as List)
                    .cast<Map<String, dynamic>>()) {
              final statement = (entity['sql'] as List)
                  .cast<Map<String, dynamic>>()
                  .singleWhere((sql) => sql['dialect'] == 'sqlite');
              raw.execute(statement['sql'] as String);
            }
            raw.execute(
              "INSERT INTO media_sources (id, kind, name, root_uri) VALUES ('source', 'local', '本机', 'earhaven://owned-audio')",
            );
            raw.execute(
              "INSERT INTO tracks (id, title, is_favorite) VALUES ('rain', '雨声', 1)",
            );
            raw.execute(
              "INSERT INTO track_locations (id, track_id, source_id, locator) VALUES ('location', 'rain', 'source', 'rain.mp3')",
            );
            raw.execute(
              "INSERT INTO playback_progress (track_location_id, position_ms) VALUES ('location', 12345)",
            );
            raw.execute(
              "INSERT INTO playlists (id, name) VALUES ('night', '夜晚')",
            );
            raw.execute(
              "INSERT INTO playlist_entries (playlist_id, track_id, position) VALUES ('night', 'rain', 0)",
            );
            raw.execute('PRAGMA user_version = 1');
          },
        ),
      );
      addTearDown(database.close);
      await database.validateDatabaseSchema();
      final source = await database.select(database.mediaSources).getSingle();
      expect(source.credentialRef, isNull);
      expect(
        (await database.select(database.tracks).getSingle()).isFavorite,
        isTrue,
      );
      expect(
        (await database.select(database.playbackProgress).getSingle())
            .positionMs,
        12345,
      );
      expect(
        (await database.select(database.playlistEntries).getSingle()).trackId,
        'rain',
      );
      expect(
        (await database.customSelect('PRAGMA user_version').getSingle())
            .read<int>('user_version'),
        2,
      );
    },
  );

  test(
    'removing a source keeps track metadata and removes its locations',
    () async {
      final database = createDatabase();
      await database
          .into(database.mediaSources)
          .insert(
            MediaSourcesCompanion.insert(
              id: 'source-1',
              kind: 'local',
              name: 'Phone',
              rootUri: 'content://test/audio',
            ),
          );
      await database
          .into(database.tracks)
          .insert(TracksCompanion.insert(id: 'track-1', title: 'Rain sounds'));
      await database
          .into(database.trackLocations)
          .insert(
            TrackLocationsCompanion.insert(
              id: 'location-1',
              trackId: 'track-1',
              sourceId: 'source-1',
              locator: 'rain.mp3',
            ),
          );
      await database
          .into(database.playbackProgress)
          .insert(
            PlaybackProgressCompanion.insert(
              trackLocationId: 'location-1',
              positionMs: 1250,
            ),
          );

      await (database.delete(
        database.mediaSources,
      )..where((source) => source.id.equals('source-1'))).go();

      final track = await (database.select(
        database.tracks,
      )..where((track) => track.id.equals('track-1'))).getSingleOrNull();
      final locations = await database.select(database.trackLocations).get();
      final progress = await database.select(database.playbackProgress).get();

      expect(track?.title, 'Rain sounds');
      expect(locations, isEmpty);
      expect(progress, isEmpty);
    },
  );

  test('prevents duplicate locations for one source', () async {
    final database = createDatabase();
    await database
        .into(database.mediaSources)
        .insert(
          MediaSourcesCompanion.insert(
            id: 'source-1',
            kind: 'local',
            name: 'Phone',
            rootUri: 'content://test/audio',
          ),
        );
    await database
        .into(database.tracks)
        .insert(TracksCompanion.insert(id: 'track-1', title: 'Rain sounds'));

    final location = TrackLocationsCompanion.insert(
      id: 'location-1',
      trackId: 'track-1',
      sourceId: 'source-1',
      locator: 'rain.mp3',
    );
    await database.into(database.trackLocations).insert(location);

    await expectLater(
      database
          .into(database.trackLocations)
          .insert(location.copyWith(id: const Value('location-2'))),
      throwsA(isA<Exception>()),
    );
  });

  test(
    'interrupted first-time creation rolls back and can be retried',
    () async {
      final directory = await Directory.systemTemp.createTemp(
        'earhaven-create-',
      );
      addTearDown(() => directory.delete(recursive: true));
      final file = File('${directory.path}/library.sqlite');
      final interrupted = _InterruptedDatabase(NativeDatabase(file));
      await expectLater(
        interrupted.select(interrupted.tracks).get(),
        throwsStateError,
      );
      await interrupted.close();
      final retry = AppDatabase.forTesting(NativeDatabase(file));
      try {
        expect(await retry.select(retry.tracks).get(), isEmpty);
        final version = await retry
            .customSelect('PRAGMA user_version')
            .getSingle();
        expect(version.read<int>('user_version'), 2);
      } finally {
        await retry.close();
      }
    },
  );

  test(
    'reopening preserves favorites, playlist membership and source progress',
    () async {
      final directory = await Directory.systemTemp.createTemp('earhaven-db-');
      addTearDown(() => directory.delete(recursive: true));
      final file = File('${directory.path}/library.sqlite');
      final first = AppDatabase.forTesting(NativeDatabase(file));
      try {
        await first
            .into(first.mediaSources)
            .insert(
              MediaSourcesCompanion.insert(
                id: 'phone',
                kind: 'local',
                name: 'Phone',
                rootUri: 'content://test',
              ),
            );
        await first
            .into(first.tracks)
            .insert(
              TracksCompanion.insert(
                id: 'rain',
                title: '雨声',
                isFavorite: const Value(true),
              ),
            );
        await first
            .into(first.trackLocations)
            .insert(
              TrackLocationsCompanion.insert(
                id: 'location',
                trackId: 'rain',
                sourceId: 'phone',
                locator: 'rain.mp3',
              ),
            );
        await first
            .into(first.playbackProgress)
            .insert(
              PlaybackProgressCompanion.insert(
                trackLocationId: 'location',
                positionMs: 12500,
              ),
            );
        await first
            .into(first.playlists)
            .insert(PlaylistsCompanion.insert(id: 'night', name: '夜晚'));
        await first
            .into(first.playlistEntries)
            .insert(
              PlaylistEntriesCompanion.insert(
                playlistId: 'night',
                trackId: 'rain',
                position: 0,
              ),
            );
      } finally {
        await first.close();
      }
      final reopened = AppDatabase.forTesting(NativeDatabase(file));
      try {
        expect(
          (await reopened.select(reopened.tracks).getSingle()).isFavorite,
          isTrue,
        );
        expect(
          (await reopened.select(reopened.playbackProgress).getSingle())
              .positionMs,
          12500,
        );
        expect(
          (await reopened.select(reopened.playlistEntries).getSingle()).trackId,
          'rain',
        );
      } finally {
        await reopened.close();
      }
    },
  );

  test('refuses a newer schema without changing its data or version', () async {
    final directory = await Directory.systemTemp.createTemp(
      'earhaven-version-',
    );
    addTearDown(() => directory.delete(recursive: true));
    final file = File('${directory.path}/library.sqlite');
    final newer = _FutureDatabase(file);
    await newer
        .into(newer.tracks)
        .insert(TracksCompanion.insert(id: 'rain', title: '雨声'));
    await newer.close();
    final old = AppDatabase.forTesting(NativeDatabase(file));
    await expectLater(old.select(old.tracks).get(), throwsStateError);
    await old.close();
    final restored = _FutureDatabase(file);
    try {
      expect((await restored.select(restored.tracks).getSingle()).title, '雨声');
      final version = await restored
          .customSelect('PRAGMA user_version')
          .getSingle();
      expect(version.read<int>('user_version'), 3);
    } finally {
      await restored.close();
    }
  });

  test(
    'failed multi-table writes roll back without leaving partial imports',
    () async {
      final database = createDatabase();
      await expectLater(
        database.transaction(() async {
          await database
              .into(database.tracks)
              .insert(TracksCompanion.insert(id: 'rain', title: '雨声'));
          await database
              .into(database.trackLocations)
              .insert(
                TrackLocationsCompanion.insert(
                  id: 'location',
                  trackId: 'rain',
                  sourceId: 'missing',
                  locator: 'rain.mp3',
                ),
              );
        }),
        throwsA(isA<Exception>()),
      );
      expect(await database.select(database.tracks).get(), isEmpty);
    },
  );

  test('enforces one selected cover and nonnegative duration', () async {
    final database = createDatabase();
    await database
        .into(database.tracks)
        .insert(TracksCompanion.insert(id: 'rain', title: '雨声'));
    await database
        .into(database.trackCovers)
        .insert(
          TrackCoversCompanion.insert(
            id: 'cover-1',
            trackId: 'rain',
            kind: 'image',
            uri: 'cover.jpg',
            isSelected: const Value(true),
          ),
        );
    await expectLater(
      database
          .into(database.trackCovers)
          .insert(
            TrackCoversCompanion.insert(
              id: 'cover-2',
              trackId: 'rain',
              kind: 'image',
              uri: 'another.jpg',
              isSelected: const Value(true),
            ),
          ),
      throwsA(isA<Exception>()),
    );
    await expectLater(
      database
          .into(database.tracks)
          .insert(
            TracksCompanion.insert(
              id: 'invalid',
              title: 'invalid',
              durationMs: const Value(-1),
            ),
          ),
      throwsA(isA<Exception>()),
    );
  });
}

class _FutureDatabase extends AppDatabase {
  _FutureDatabase(File file) : super.forTesting(NativeDatabase(file));

  @override
  int get schemaVersion => 3;
}

class _InterruptedDatabase extends AppDatabase {
  _InterruptedDatabase(super.executor) : super.forTesting();

  @override
  Future<void> customStatement(String statement, [List<Object?>? args]) async {
    await super.customStatement(statement, args);
    if (statement.contains('CREATE INDEX track_locations_track_idx')) {
      throw StateError('Interrupted during first schema creation');
    }
  }
}
