import 'dart:convert';
import 'dart:math';

import 'package:drift/drift.dart';

import '../../../core/security/credential_store.dart';
import '../../../data/database/app_database.dart';
import '../domain/webdav_source.dart';

class DriftWebDavSourceRepository implements WebDavSourceRepository {
  DriftWebDavSourceRepository(this._database, this._credentials);

  final AppDatabase _database;
  final CredentialStore _credentials;
  static const credentialPrefix = 'earhaven.webdav.';

  // Also serializes provider replacements so cleanup cannot remove a credential
  // being prepared by another repository instance in this isolate.
  static Future<void> _pending = Future<void>.value();

  Future<T> _serialized<T>(Future<T> Function() operation) {
    final result = _pending.then((_) => operation());
    _pending = result.then<void>((_) {}, onError: (Object _, StackTrace _) {});
    return result;
  }

  @override
  Stream<List<WebDavSource>> watchSources() {
    final query = _database.select(_database.mediaSources)
      ..where((source) => source.kind.equals('webdav'))
      ..orderBy([(source) => OrderingTerm.asc(source.name)]);
    return query.watch().map((rows) => rows.map(_source).toList());
  }

  @override
  Future<WebDavCredentials> readCredentials(WebDavSource source) =>
      _serialized(() async {
        try {
          final reference = source.credentialRef;
          if (reference == null || !reference.startsWith(credentialPrefix)) {
            throw const WebDavFailure(WebDavFailureKind.missingCredentials);
          }
          final value = await _credentials.read(reference);
          if (value == null) {
            throw const WebDavFailure(WebDavFailureKind.missingCredentials);
          }
          final data = jsonDecode(value) as Map<String, dynamic>;
          if (data['rootUri'] != source.rootUri.toString() ||
              data['username'] is! String ||
              data['password'] is! String) {
            throw const WebDavFailure(WebDavFailureKind.missingCredentials);
          }
          final credentials = WebDavCredentials(
            username: data['username'] as String,
            password: data['password'] as String,
          );
          credentials.validate();
          return credentials;
        } on WebDavFailure {
          rethrow;
        } catch (_) {
          throw const WebDavFailure(WebDavFailureKind.storage);
        }
      });

  @override
  Future<WebDavSaveResult> save({
    String? id,
    required String name,
    required String address,
    required WebDavCredentials credentials,
    required bool isEnabled,
  }) => _serialized(() async {
    final title = name.trim();
    if (title.isEmpty || title.runes.length > 100) {
      throw const WebDavFailure(WebDavFailureKind.storage);
    }
    final rootUri = parseWebDavAddress(address);
    credentials.validate();
    final sourceId = id ?? _randomId();
    final reference = '$credentialPrefix${_randomId()}';
    try {
      if (id != null) await _requireSource(id);
      await _credentials.write(
        reference,
        jsonEncode({
          'rootUri': rootUri.toString(),
          'username': credentials.username,
          'password': credentials.password,
        }),
      );
      await _database.transaction(() async {
        if (id == null) {
          await _database
              .into(_database.mediaSources)
              .insert(
                MediaSourcesCompanion.insert(
                  id: sourceId,
                  kind: 'webdav',
                  name: title,
                  rootUri: rootUri.toString(),
                  credentialRef: Value(reference),
                  isEnabled: Value(isEnabled),
                ),
              );
        } else {
          final count =
              await (_database.update(_database.mediaSources)..where(
                    (source) =>
                        source.id.equals(id) & source.kind.equals('webdav'),
                  ))
                  .write(
                    MediaSourcesCompanion(
                      name: Value(title),
                      rootUri: Value(rootUri.toString()),
                      credentialRef: Value(reference),
                      isEnabled: Value(isEnabled),
                      updatedAt: Value(DateTime.now()),
                    ),
                  );
          if (count != 1) {
            throw const WebDavFailure(WebDavFailureKind.missingSource);
          }
        }
      });
    } catch (error) {
      // A failed commit can leave its outcome uncertain. Only remove a new
      // credential when the database confirms that it has no references.
      try {
        final used = await (_database.select(
          _database.mediaSources,
        )..where((source) => source.credentialRef.equals(reference))).get();
        if (used.isEmpty) await _credentials.delete(reference);
      } catch (_) {
        // A later explicit cleanup retries this orphan with fresh DB state.
      }
      if (error is WebDavFailure) rethrow;
      throw const WebDavFailure(WebDavFailureKind.storage);
    }
    final cleanupPending = await _tryCleanup();
    return WebDavSaveResult(
      source: WebDavSource(
        id: sourceId,
        name: title,
        rootUri: rootUri,
        credentialRef: reference,
        isEnabled: isEnabled,
      ),
      cleanupPending: cleanupPending,
    );
  });

  @override
  Future<void> setEnabled(String id, bool enabled) => _serialized(() async {
    try {
      final count =
          await (_database.update(_database.mediaSources)..where(
                (source) => source.id.equals(id) & source.kind.equals('webdav'),
              ))
              .write(
                MediaSourcesCompanion(
                  isEnabled: Value(enabled),
                  updatedAt: Value(DateTime.now()),
                ),
              );
      if (count != 1) {
        throw const WebDavFailure(WebDavFailureKind.missingSource);
      }
    } on WebDavFailure {
      rethrow;
    } catch (_) {
      throw const WebDavFailure(WebDavFailureKind.storage);
    }
  });

  @override
  Future<bool> remove(String id) => _serialized(() async {
    try {
      await (_database.delete(_database.mediaSources)..where(
            (source) => source.id.equals(id) & source.kind.equals('webdav'),
          ))
          .go();
      return await _tryCleanup();
    } catch (_) {
      throw const WebDavFailure(WebDavFailureKind.storage);
    }
  });

  @override
  Future<void> cleanupUnusedCredentials() => _serialized(_cleanup);

  Future<bool> _tryCleanup() async {
    try {
      await _cleanup();
      return false;
    } catch (_) {
      return true;
    }
  }

  Future<void> _cleanup() async {
    try {
      final rows = await _database.select(_database.mediaSources).get();
      final used = rows.map((row) => row.credentialRef).toSet();
      final entries = await _credentials.readAll();
      for (final key in entries.keys) {
        if (key.startsWith(credentialPrefix) && !used.contains(key)) {
          await _credentials.delete(key);
        }
      }
    } catch (_) {
      throw const WebDavFailure(WebDavFailureKind.storage);
    }
  }

  Future<void> _requireSource(String id) async {
    final existing =
        await (_database.select(_database.mediaSources)..where(
              (source) => source.id.equals(id) & source.kind.equals('webdav'),
            ))
            .getSingleOrNull();
    if (existing == null) {
      throw const WebDavFailure(WebDavFailureKind.missingSource);
    }
  }

  WebDavSource _source(MediaSource source) => WebDavSource(
    id: source.id,
    name: source.name,
    rootUri: parseWebDavAddress(source.rootUri),
    credentialRef: source.credentialRef,
    isEnabled: source.isEnabled,
  );

  String _randomId() {
    final random = Random.secure();
    return base64Url.encode(List.generate(18, (_) => random.nextInt(256)));
  }
}
