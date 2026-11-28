import 'package:drift/drift.dart';
import 'package:drift/native.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/features/library/data/drift_audio_library.dart';
import 'package:earhaven/features/library/data/drift_playback_progress_store.dart';
import 'package:earhaven/features/library/domain/playback_progress_store.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  late AppDatabase database;
  late DriftPlaybackProgressStore store;

  setUp(() async {
    database = AppDatabase.forTesting(NativeDatabase.memory());
    store = DriftPlaybackProgressStore(database);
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
    await database
        .into(database.tracks)
        .insert(TracksCompanion.insert(id: 'track-a', title: '雨声'));
    await database
        .into(database.trackLocations)
        .insert(
          TrackLocationsCompanion.insert(
            id: 'location-a',
            trackId: 'track-a',
            sourceId: DriftAudioLibrary.sourceId,
            locator: 'a' * 64,
            sizeBytes: const Value(1024),
          ),
        );
  });
  tearDown(() => database.close());

  test(
    'the library projects the explicit location id independently of track id',
    () async {
      final audio = await DriftAudioLibrary(database).watchAudio().first;
      expect(audio.single.id, 'track-a');
      expect(audio.single.locationId, 'location-a');
    },
  );

  test(
    'saves progress and duration atomically against the actual track location',
    () async {
      expect(
        await store.save(
          const SavedPlaybackProgress(
            locationId: 'location-a',
            position: Duration(seconds: 37),
            duration: Duration(minutes: 2),
          ),
        ),
        isTrue,
      );
      expect(
        await store.readPosition('location-a'),
        const Duration(seconds: 37),
      );
      expect(
        (await database.select(database.tracks).getSingle()).durationMs,
        120000,
      );
      await store.save(
        const SavedPlaybackProgress(
          locationId: 'location-a',
          position: Duration.zero,
        ),
      );
      expect(await store.readPosition('location-a'), Duration.zero);
    },
  );

  test(
    'late saves after a source deletion do not recreate orphan progress',
    () async {
      await store.save(
        const SavedPlaybackProgress(
          locationId: 'location-a',
          position: Duration(seconds: 5),
        ),
      );
      await (database.delete(
        database.mediaSources,
      )..where((row) => row.id.equals(DriftAudioLibrary.sourceId))).go();
      expect(
        await store.save(
          const SavedPlaybackProgress(
            locationId: 'location-a',
            position: Duration(seconds: 9),
          ),
        ),
        isFalse,
      );
      expect(await database.select(database.playbackProgress).get(), isEmpty);
      expect(await store.readPosition('location-a'), Duration.zero);
    },
  );

  test('positions at or beyond known duration restart from zero', () async {
    await store.save(
      const SavedPlaybackProgress(
        locationId: 'location-a',
        position: Duration(minutes: 3),
        duration: Duration(minutes: 2),
      ),
    );
    expect(await store.readPosition('location-a'), Duration.zero);
    expect(
      (await database.select(database.playbackProgress).getSingle()).positionMs,
      120000,
    );
  });
}
