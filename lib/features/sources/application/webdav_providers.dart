import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../core/security/credential_store.dart';
import '../../../data/database/database_provider.dart';
import '../data/drift_webdav_source_repository.dart';
import '../data/webdav_client.dart';
import '../domain/webdav_connection.dart';
import '../domain/webdav_source.dart';

final credentialStoreProvider = Provider<CredentialStore>((ref) {
  return SecureCredentialStore();
});

final webDavRepositoryProvider = Provider<WebDavSourceRepository>((ref) {
  return DriftWebDavSourceRepository(
    ref.watch(appDatabaseProvider),
    ref.watch(credentialStoreProvider),
  );
});

final webDavSourcesProvider = StreamProvider.autoDispose<List<WebDavSource>>((
  ref,
) {
  return ref.watch(webDavRepositoryProvider).watchSources();
});

final webDavClientFactoryProvider = Provider<WebDavConnectionFactory>((ref) {
  return (rootUri, credentials) =>
      WebDavClient(rootUri: rootUri, credentials: credentials);
});
