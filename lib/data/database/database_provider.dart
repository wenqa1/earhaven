import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'app_database.dart';

final appDatabaseProvider = Provider<AppDatabase>((ref) {
  final database = AppDatabase();
  ref.onDispose(
    () => unawaited(
      database.close().onError((error, stack) {
        // A failed lazy opener also rejects close. Report only the error type so
        // cleanup cannot leak private file paths or prevent a fresh connection.
        if (kDebugMode) {
          debugPrint(
            'Library connection cleanup failed (${error.runtimeType}).',
          );
        }
      }),
    ),
  );
  return database;
});
