import 'package:drift/drift.dart' show Value;
import 'package:drift/native.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/features/home/data/drift_home_library.dart';
import 'package:earhaven/features/library/data/drift_audio_library.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  late AppDatabase database;
  late DriftHomeLibrary repository;

  setUp(() async {
    database = AppDatabase.forTesting(NativeDatabase.memory());
    repository = DriftHomeLibrary(database);
    await database
        .into(database.mediaSources)
        .insert(
          MediaSourcesCompanion.insert(
            id: DriftAudioLibrary.sourceId,
            kind: 'local',
            name: '本机',
            rootUri: 'earhaven://owned-audio',
          ),
        );
  });
  tearDown(() => database.close());

  test('recent imports are ordered and saved audio outside that window remains resumable', () async {
    for (var index = 0; index < 14; index++) {
      await addAudio(database, index);
    }
    await database
        .into(database.playbackProgress)
        .insert(
          PlaybackProgressCompanion.insert(
            trackLocationId: 'location-0',
            positionMs: 45000,
          ),
        );
    final snapshot = await repository.watchHome().first;
    expect(snapshot.recent, hasLength(12));
    expect(snapshot.recent.first.id, 'track-13');
    expect(snapshot.recent.last.id, 'track-2');
    expect(snapshot.resume?.audio.id, 'track-0');
    expect(snapshot.resume?.audio.locationId, 'location-0');
    expect(snapshot.resume?.position, const Duration(seconds: 45));
    expect(snapshot.resume?.duration, const Duration(minutes: 2));
  });

  test('duplicate locations are collapsed and unavailable or disabled audio is excluded', () async {
    await addAudio(database, 1);
    await addAudio(database, 2, available: false);
    await database
        .into(database.trackLocations)
        .insert(
          TrackLocationsCompanion.insert(
            id: 'duplicate',
            trackId: 'track-1',
            sourceId: DriftAudioLibrary.sourceId,
            locator: 'a' * 64,
          ),
        );
    final snapshot = await repository.watchHome().first;
    expect(snapshot.recent.map((audio) => audio.id), ['track-1']);
    await (database.update(database.mediaSources)
          ..where((row) => row.id.equals(DriftAudioLibrary.sourceId)))
        .write(const MediaSourcesCompanion(isEnabled: Value(false)));
    final disabled = await repository.watchHome().first;
    expect(disabled.recent, isEmpty);
    expect(disabled.resume, isNull);
  });

  test('completed progress is excluded and progress changes update the home stream', () async {
    await addAudio(database, 1);
    await database
        .into(database.playbackProgress)
        .insert(
          PlaybackProgressCompanion.insert(
            trackLocationId: 'location-1',
            positionMs: 120000,
          ),
        );
    expect((await repository.watchHome().first).resume, isNull);
    final resumed = repository.watchHome().firstWhere(
      (snapshot) => snapshot.resume?.position == const Duration(seconds: 15),
    );
    await (database.update(database.playbackProgress)
          ..where((row) => row.trackLocationId.equals('location-1')))
        .write(const PlaybackProgressCompanion(positionMs: Value(15000)));
    expect((await resumed).resume?.audio.id, 'track-1');
    await (database.update(database.playbackProgress)
          ..where((row) => row.trackLocationId.equals('location-1')))
        .write(const PlaybackProgressCompanion(positionMs: Value(0)));
    expect((await repository.watchHome().first).resume, isNull);
  });
}

Future<void> addAudio(
  AppDatabase database,
  int index, {
  bool available = true,
}) async {
  await database
      .into(database.tracks)
      .insert(
        TracksCompanion.insert(
          id: 'track-$index',
          title: '音频 $index',
          durationMs: const Value(120000),
          createdAt: Value(
            DateTime.utc(2026, 11, 28).add(Duration(seconds: index)),
          ),
        ),
      );
  await database
      .into(database.trackLocations)
      .insert(
        TrackLocationsCompanion.insert(
          id: 'location-$index',
          trackId: 'track-$index',
          sourceId: DriftAudioLibrary.sourceId,
          locator: index.toRadixString(16).padLeft(64, '0'),
          sizeBytes: const Value(1024),
          isAvailable: Value(available),
        ),
      );
}
