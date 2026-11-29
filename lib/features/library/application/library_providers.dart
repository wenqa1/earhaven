import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../data/database/database_provider.dart';
import '../data/drift_library_repository.dart';
import '../domain/library_repository.dart';

final libraryRepositoryProvider = Provider<LibraryRepository>((ref) {
  return DriftLibraryRepository(ref.watch(appDatabaseProvider));
});

final libraryGroupsProvider = StreamProvider.autoDispose
    .family<List<LibraryGroup>, LibraryView>((ref, view) {
      return ref.watch(libraryRepositoryProvider).watchGroups(view);
    });

final playlistDetailProvider = StreamProvider.autoDispose
    .family<PlaylistDetail?, String>((ref, id) {
      return ref.watch(libraryRepositoryProvider).watchPlaylist(id);
    });

final retryLibraryProvider = Provider<void Function()>((ref) {
  return () {
    ref.invalidate(appDatabaseProvider);
    ref.invalidate(libraryGroupsProvider);
    ref.invalidate(playlistDetailProvider);
  };
});
