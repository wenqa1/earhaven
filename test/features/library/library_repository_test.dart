import 'package:drift/drift.dart';
import 'package:drift/native.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/features/library/data/drift_library_repository.dart';
import 'package:earhaven/features/library/domain/library_repository.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  late AppDatabase database;
  late DriftLibraryRepository repository;

  setUp(() {
    database = AppDatabase.forTesting(NativeDatabase.memory());
    repository = DriftLibraryRepository(database);
  });

  tearDown(() => database.close());

  test('playlist changes are reflected by a live library query', () async {
    final updates = repository.watchGroups(LibraryView.playlists);
    final expectedUpdates = expectLater(
      updates.map((groups) => groups.map((group) => group.name).toList()),
      emitsInOrder([
        <String>[],
        ['雨夜'],
        ['睡前'],
      ]),
    );
    // Wait for the initial query before applying each mutation.
    await updates.first;
    final created = updates.firstWhere((groups) => groups.isNotEmpty);
    final id = await repository.createPlaylist('  雨夜  ');
    await created;
    await repository.renamePlaylist(id, '睡前');
    await expectedUpdates;
  });

  test(
    'rejects empty playlist names and keeps the database unchanged',
    () async {
      await expectLater(repository.createPlaylist('   '), throwsArgumentError);
      expect(
        await repository.watchGroups(LibraryView.playlists).first,
        isEmpty,
      );
    },
  );

  test(
    'deleting a playlist preserves its tracks and their favorites',
    () async {
      final id = await repository.createPlaylist('睡前');
      await database
          .into(database.tracks)
          .insert(
            TracksCompanion.insert(
              id: 'rain',
              title: '雨声',
              isFavorite: const Value(true),
            ),
          );
      await database
          .into(database.playlistEntries)
          .insert(
            PlaylistEntriesCompanion.insert(
              playlistId: id,
              trackId: 'rain',
              position: 0,
            ),
          );
      final groups = await repository.watchGroups(LibraryView.playlists).first;
      expect(groups.single.trackCount, 1);
      await repository.deletePlaylist(id);
      expect(
        await repository.watchGroups(LibraryView.playlists).first,
        isEmpty,
      );
      expect(
        (await database.select(database.tracks).getSingle()).isFavorite,
        isTrue,
      );
      expect(await database.select(database.playlistEntries).get(), isEmpty);
    },
  );

  test(
    'same folder name in different sources remains separately identifiable',
    () async {
      for (final id in ['phone', 'nas']) {
        await database
            .into(database.mediaSources)
            .insert(
              MediaSourcesCompanion.insert(
                id: id,
                kind: 'local',
                name: id,
                rootUri: 'content://test/$id',
              ),
            );
        await database
            .into(database.tracks)
            .insert(TracksCompanion.insert(id: id, title: id));
        await database
            .into(database.trackLocations)
            .insert(
              TrackLocationsCompanion.insert(
                id: id,
                trackId: id,
                sourceId: id,
                locator: '雨声/rain.mp3',
                folderPath: const Value('雨声'),
              ),
            );
      }
      final groups = await repository.watchGroups(LibraryView.folders).first;
      expect(groups, hasLength(2));
      expect(groups.map((group) => group.id).toSet(), hasLength(2));
      expect(groups.map((group) => group.trackCount), everyElement(1));
    },
  );
}
