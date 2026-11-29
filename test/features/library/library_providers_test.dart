import 'package:drift/drift.dart';
import 'package:drift/native.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/data/database/database_provider.dart';
import 'package:earhaven/features/library/application/library_providers.dart';
import 'package:earhaven/features/library/domain/library_repository.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test(
    'retry recreates a failed lazy database through the provider chain',
    () async {
      // This test deliberately keeps two independent connections alive to
      // inspect both outcomes of replacing a failed lazy opener.
      final previousWarning =
          driftRuntimeOptions.dontWarnAboutMultipleDatabases;
      driftRuntimeOptions.dontWarnAboutMultipleDatabases = true;
      addTearDown(
        () => driftRuntimeOptions.dontWarnAboutMultipleDatabases =
            previousWarning,
      );
      var created = 0;
      final databases = <AppDatabase>[];
      final container = ProviderContainer(
        overrides: [
          appDatabaseProvider.overrideWith((ref) {
            final executor = created++ == 0
                ? LazyDatabase(
                    () => throw StateError('Temporary opening error'),
                  )
                : NativeDatabase.memory();
            final database = AppDatabase.forTesting(executor);
            databases.add(database);
            return database;
          }),
        ],
      );
      final subscription = container.listen(
        libraryGroupsProvider(LibraryView.playlists),
        (_, next) {},
      );
      try {
        await expectLater(
          container.read(libraryGroupsProvider(LibraryView.playlists).future),
          throwsStateError,
        );
        container.read(retryLibraryProvider)();
        final groups = await container.read(
          libraryGroupsProvider(LibraryView.playlists).future,
        );
        expect(groups, isEmpty);
        expect(created, 2);
        await container.read(libraryRepositoryProvider).createPlaylist('雨夜');
        expect(
          (await container
                  .read(appDatabaseProvider)
                  .select(container.read(appDatabaseProvider).playlists)
                  .getSingle())
              .name,
          '雨夜',
        );
      } finally {
        subscription.close();
        container.dispose();
        // The failed lazy executor repeats its opening error when closed.
        await expectLater(databases.first.close(), throwsStateError);
        await databases.last.close();
      }
    },
  );
}
