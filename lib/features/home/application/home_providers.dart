import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../data/database/database_provider.dart';
import '../data/drift_home_library.dart';
import '../domain/home_library.dart';

final homeLibraryRepositoryProvider = Provider<HomeLibraryRepository>((ref) {
  return DriftHomeLibrary(ref.watch(appDatabaseProvider));
});

final homeLibraryProvider = StreamProvider.autoDispose<HomeLibrarySnapshot>((
  ref,
) {
  return ref.watch(homeLibraryRepositoryProvider).watchHome();
});
