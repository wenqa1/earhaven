import 'dart:io';

import 'package:drift/native.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/features/importing/data/local_audio_importer.dart';
import 'package:earhaven/features/importing/domain/audio_import.dart';
import 'package:earhaven/features/library/data/drift_audio_library.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  late Directory directory;
  late AppDatabase database;
  late DriftAudioLibrary library;

  setUp(() async {
    directory = await Directory.systemTemp.createTemp('earhaven-import-');
    database = AppDatabase.forTesting(NativeDatabase.memory());
    library = DriftAudioLibrary(database);
  });

  tearDown(() async {
    await database.close();
    await directory.delete(recursive: true);
  });

  AudioImportFile audio(String name, List<int> data) =>
      AudioImportFile(name: name, openRead: () => Stream.value(data));

  LocalAudioImporter importer(List<AudioImportFile> files) =>
      LocalAudioImporter(
        library: library,
        pickFiles: () async => files,
        storageDirectory: () async => directory,
      );

  test(
    'copies to owned storage and deduplicates identical renamed files',
    () async {
      final result = await importer([
        audio('雨声.mp3', [1, 2, 3]),
        audio('renamed.mp3', [1, 2, 3]),
      ]).importFiles();
      expect(result.added, 1);
      expect(result.duplicates, 1);
      expect(result.failedNames, isEmpty);
      final tracks = await library.watchAudio().first;
      expect(tracks.single.title, '雨声');
      expect(
        await File('${directory.path}/audio/${tracks.single.locator}')
            .readAsBytes(),
        [1, 2, 3],
      );
      expect(
        await directory
            .list()
            .where((entry) => entry.path.contains('pending-'))
            .toList(),
        isEmpty,
      );
    },
  );

  test('cancelled picker creates no source or files', () async {
    final result = await importer([]).importFiles();
    expect(result.added, 0);
    expect(await database.select(database.mediaSources).get(), isEmpty);
    expect(await directory.list().toList(), isEmpty);
  });

  test(
    'picker cache is released after all streams finish including failures',
    () async {
      var released = false;
      final localImporter = LocalAudioImporter(
        library: library,
        storageDirectory: () async => directory,
        pickFiles: () async => [
          AudioImportFile(
            name: 'broken.mp3',
            openRead: () =>
                Stream.error(const FileSystemException('unavailable')),
          ),
          AudioImportFile(
            name: 'good.mp3',
            openRead: () async* {
              expect(released, isFalse);
              yield [1, 2, 3];
              expect(released, isFalse);
            },
          ),
        ],
        releasePickedFiles: () async {
          released = true;
        },
      );
      final result = await localImporter.importFiles();
      expect(result.added, 1);
      expect(result.failedNames, ['broken.mp3']);
      expect(released, isTrue);
    },
  );

  test(
    'picker cache is released when selection or copying is cancelled',
    () async {
      var released = 0;
      final cancelled = ImportCancellation()..cancel();
      final localImporter = LocalAudioImporter(
        library: library,
        storageDirectory: () async =>
            throw StateError('Cancelled before storage'),
        pickFiles: () async => [
          audio('cancel.mp3', [1, 2]),
        ],
        releasePickedFiles: () async {
          released++;
        },
      );
      final result = await localImporter.importFiles(cancellation: cancelled);
      expect(result.cancelled, isTrue);
      expect(released, 1);
    },
  );

  test(
    'broken streams and empty files are reported and partial files removed',
    () async {
      final result = await importer([
        AudioImportFile(
          name: 'broken.mp3',
          openRead: () =>
              Stream.error(const FileSystemException('unavailable')),
        ),
        audio('empty.mp3', []),
        audio('good.mp3', [1, 2, 3]),
      ]).importFiles();
      expect(result.added, 1);
      expect(result.failedNames, ['broken.mp3', 'empty.mp3']);
      expect(await library.watchAudio().first, hasLength(1));
      expect(
        await directory
            .list()
            .where((entry) => entry.path.contains('pending-'))
            .toList(),
        isEmpty,
      );
    },
  );

  test('cancelling during copying removes the incomplete item', () async {
    final cancellation = ImportCancellation();
    final file = AudioImportFile(
      name: 'long.mp3',
      openRead: () async* {
        yield [1, 2];
        cancellation.cancel();
        yield [3, 4];
      },
    );
    final result = await importer([file])
        .importFiles(cancellation: cancellation);
    expect(result.cancelled, isTrue);
    expect(await library.watchAudio().first, isEmpty);
    expect(
      await directory
          .list()
          .where((entry) => entry.path.contains('pending-'))
          .toList(),
      isEmpty,
    );
  });

  test(
    'reimport repairs a removed owned file without losing its existing title',
    () async {
      await importer([
        audio('first.mp3', [1, 2, 3]),
      ]).importFiles();
      final track = (await library.watchAudio().first).single;
      await File('${directory.path}/audio/${track.locator}').delete();
      final result = await importer([
        audio('renamed.mp3', [1, 2, 3]),
      ]).importFiles();
      expect(result.duplicates, 1);
      expect((await library.watchAudio().first).single.title, 'first');
      expect(
        await File('${directory.path}/audio/${track.locator}').exists(),
        isTrue,
      );
    },
  );
}
