import 'package:drift/drift.dart' show Value;
import 'package:drift/native.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/features/library/data/drift_audio_library.dart';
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

  test('membership preserves insertion order and survives retried adds and removals', () async {
    final audio = DriftAudioLibrary(database);
    for (final key in ['a', 'b', 'c']) {
      await audio.registerAudio(digest: key * 64, title: key, sizeBytes: 10);
    }
    final id = await repository.createPlaylist('夜晚');
    final other = await repository.createPlaylist('另一个列表');
    String track(String key) => 'import-${key * 64}';
    final details = repository.watchPlaylist(id);
    expect((await details.first)!.members, isEmpty);
    final populated = details.firstWhere((value) => value!.members.length == 2);
    await Future.wait([
      repository.addLocalTrack(id, track('c')),
      repository.addLocalTrack(id, track('a')),
      repository.addLocalTrack(id, track('c')),
    ]);
    expect((await populated)!.members.map((member) => member.title), [
      'c',
      'a',
    ]);
    await repository.addLocalTrack(other, track('c'));
    await repository.removeTrack(id, track('c'));
    await repository.addLocalTrack(id, track('b'));
    await repository.addLocalTrack(id, track('c'));
    final members = (await details.first)!.members;
    expect(members.map((member) => member.title), ['a', 'b', 'c']);
    expect(members.last.audio?.locator, 'c' * 64);
    expect(
      (await repository.watchPlaylist(other).first)!.members.single.id,
      track('c'),
    );
    expect(await audio.watchAudio().first, hasLength(3));
    await (database.update(database.trackLocations)
          ..where((row) => row.trackId.equals(track('b'))))
        .write(const TrackLocationsCompanion(isAvailable: Value(false)));
    expect((await details.first)!.members[1].audio, isNull);
    await expectLater(
      repository.addLocalTrack(other, track('b')),
      throwsStateError,
    );
    await repository.deletePlaylist(id);
    expect(await details.first, isNull);
  });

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
