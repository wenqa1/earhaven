import 'package:drift/drift.dart';
import 'package:drift/native.dart';
import 'package:earhaven/core/security/credential_store.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/features/sources/data/drift_webdav_source_repository.dart';
import 'package:earhaven/features/sources/domain/webdav_source.dart';
import 'package:flutter_test/flutter_test.dart';

const _credentials = WebDavCredentials(
  username: 'example-reader',
  password: 'example-password',
);
const _replacement = WebDavCredentials(
  username: 'example-new-reader',
  password: 'example-new-password',
);

void main() {
  late AppDatabase database;
  late _MemoryCredentials credentials;
  late DriftWebDavSourceRepository repository;

  setUp(() {
    database = AppDatabase.forTesting(NativeDatabase.memory());
    credentials = _MemoryCredentials();
    repository = DriftWebDavSourceRepository(database, credentials);
  });
  tearDown(() => database.close());

  Future<WebDavSaveResult> save({
    String? id,
    WebDavCredentials secret = _credentials,
  }) => repository.save(
    id: id,
    name: '睡前声音',
    address: 'https://example.invalid/dav/雨声 %/',
    credentials: secret,
    isEnabled: true,
  );

  test(
    'CRUD keeps identities and passwords exclusively in secure storage',
    () async {
      expect(await repository.watchSources().first, isEmpty);
      final saved = await save();
      expect(saved.cleanupPending, isFalse);
      final row = await database.select(database.mediaSources).getSingle();
      expect(
        row.rootUri,
        'https://example.invalid/dav/%E9%9B%A8%E5%A3%B0%20%25/',
      );
      expect(
        row.credentialRef,
        startsWith(DriftWebDavSourceRepository.credentialPrefix),
      );
      expect(row.toString(), isNot(contains('example-reader')));
      expect(row.toString(), isNot(contains('example-password')));
      expect(
        (await repository.readCredentials(saved.source)).password,
        _credentials.password,
      );
      await repository.setEnabled(saved.source.id, false);
      expect((await repository.watchSources().first).single.isEnabled, isFalse);
      final edited = await save(id: saved.source.id, secret: _replacement);
      expect(edited.source.credentialRef, isNot(saved.source.credentialRef));
      expect(credentials.values.keys, [edited.source.credentialRef]);
      expect(
        (await repository.readCredentials(edited.source)).username,
        _replacement.username,
      );
      expect(await repository.remove(saved.source.id), isFalse);
      expect(await repository.watchSources().first, isEmpty);
      expect(credentials.values, isEmpty);
    },
  );

  test('failed secure write cannot create a database source', () async {
    credentials.failWrite = true;
    await expectLater(save(), throwsA(isA<WebDavFailure>()));
    expect(await database.select(database.mediaSources).get(), isEmpty);
    expect(credentials.values, isEmpty);
    credentials.failWrite = false;
    await save();
    expect((await repository.watchSources().first).length, 1);
  });

  test(
    'failed insert cleans newly written credentials and supports retry',
    () async {
      await database.customStatement(
        "CREATE TRIGGER reject_source_insert BEFORE INSERT ON media_sources "
        "BEGIN SELECT RAISE(ABORT, 'simulated failure'); END",
      );
      await expectLater(save(), throwsA(isA<WebDavFailure>()));
      expect(credentials.values, isEmpty);
      expect(await database.select(database.mediaSources).get(), isEmpty);
      await database.customStatement('DROP TRIGGER reject_source_insert');
      await save();
      expect((await repository.watchSources().first).length, 1);
    },
  );

  test(
    'failed update preserves the previous record and credential reference',
    () async {
      final first = await save();
      await database.customStatement(
        "CREATE TRIGGER reject_source_update BEFORE UPDATE ON media_sources "
        "BEGIN SELECT RAISE(ABORT, 'simulated failure'); END",
      );
      await expectLater(
        save(id: first.source.id, secret: _replacement),
        throwsA(isA<WebDavFailure>()),
      );
      final current = (await repository.watchSources().first).single;
      expect(current.credentialRef, first.source.credentialRef);
      expect(
        (await repository.readCredentials(current)).password,
        _credentials.password,
      );
      expect(credentials.values.keys, [first.source.credentialRef]);
      await database.customStatement('DROP TRIGGER reject_source_update');
      final retried = await save(id: first.source.id, secret: _replacement);
      expect(
        (await repository.readCredentials(retried.source)).password,
        _replacement.password,
      );
    },
  );

  test(
    'failed removal preserves the source and its working credentials',
    () async {
      final first = await save();
      await database.customStatement(
        "CREATE TRIGGER reject_source_delete BEFORE DELETE ON media_sources "
        "BEGIN SELECT RAISE(ABORT, 'simulated failure'); END",
      );
      await expectLater(
        repository.remove(first.source.id),
        throwsA(isA<WebDavFailure>()),
      );
      expect(
        (await repository.watchSources().first).single.id,
        first.source.id,
      );
      expect(
        (await repository.readCredentials(first.source)).password,
        _credentials.password,
      );
      await database.customStatement('DROP TRIGGER reject_source_delete');
      expect(await repository.remove(first.source.id), isFalse);
      expect(credentials.values, isEmpty);
    },
  );

  test('cleanup failure is explicit and retry only removes unreferenced credentials', () async {
    final first = await save();
    credentials.values['unrelated.feature'] = 'example-only';
    credentials.failDelete = true;
    final second = await save(id: first.source.id, secret: _replacement);
    expect(second.cleanupPending, isTrue);
    expect(
      (await repository.readCredentials(second.source)).password,
      _replacement.password,
    );
    expect(credentials.values, contains(first.source.credentialRef));
    await expectLater(
      repository.cleanupUnusedCredentials(),
      throwsA(isA<WebDavFailure>()),
    );
    credentials.failDelete = false;
    await repository.cleanupUnusedCredentials();
    expect(credentials.values.keys.toSet(), {
      second.source.credentialRef,
      'unrelated.feature',
    });
  });

  test(
    'removal can complete with pending secret cleanup and be retried',
    () async {
      final first = await save();
      credentials.failDelete = true;
      expect(await repository.remove(first.source.id), isTrue);
      expect(await repository.watchSources().first, isEmpty);
      expect(credentials.values, isNotEmpty);
      credentials.failDelete = false;
      expect(await repository.remove(first.source.id), isFalse);
      expect(credentials.values, isEmpty);
    },
  );

  test(
    'orphaned secret from a failed save is cleaned on a later retry',
    () async {
      credentials.failDelete = true;
      await database.customStatement(
        "CREATE TRIGGER reject_source_insert BEFORE INSERT ON media_sources "
        "BEGIN SELECT RAISE(ABORT, 'simulated failure'); END",
      );
      await expectLater(save(), throwsA(isA<WebDavFailure>()));
      expect(credentials.values.length, 1);
      await database.customStatement('DROP TRIGGER reject_source_insert');
      credentials.failDelete = false;
      await save();
      expect(credentials.values.length, 1);
    },
  );

  test('binding prevents credentials from being reused after changing the stored endpoint', () async {
    final first = await save();
    await (database.update(
      database.mediaSources,
    )..where((source) => source.id.equals(first.source.id))).write(
      const MediaSourcesCompanion(
        rootUri: Value('https://other.example.invalid/dav/'),
      ),
    );
    final changed = (await repository.watchSources().first).single;
    await expectLater(
      repository.readCredentials(changed),
      throwsA(
        isA<WebDavFailure>().having(
          (failure) => failure.kind,
          'kind',
          WebDavFailureKind.missingCredentials,
        ),
      ),
    );
  });

  test('legacy sources can be edited to replace missing credentials', () async {
    await database
        .into(database.mediaSources)
        .insert(
          MediaSourcesCompanion.insert(
            id: 'legacy',
            kind: 'webdav',
            name: '旧来源',
            rootUri: 'https://example.invalid/dav/',
          ),
        );
    final source = (await repository.watchSources().first).single;
    await expectLater(
      repository.readCredentials(source),
      throwsA(isA<WebDavFailure>()),
    );
    final updated = await save(id: source.id);
    expect(
      (await repository.readCredentials(updated.source)).password,
      _credentials.password,
    );
  });

  test(
    'concurrent edits across repository instances retain the final credential',
    () async {
      final first = await save();
      final other = DriftWebDavSourceRepository(database, credentials);
      await Future.wait([
        save(id: first.source.id, secret: _replacement),
        other.save(
          id: first.source.id,
          name: '晚安',
          address: 'https://example.invalid/dav/',
          credentials: _credentials,
          isEnabled: false,
        ),
        other.cleanupUnusedCredentials(),
      ]);
      final current = (await repository.watchSources().first).single;
      expect(current.name, '晚安');
      expect(current.isEnabled, isFalse);
      expect(
        (await repository.readCredentials(current)).password,
        _credentials.password,
      );
      expect(credentials.values.keys, [current.credentialRef]);
    },
  );

  test(
    'invalid address and invalid username never reach secure storage',
    () async {
      for (final record in [
        (
          address: 'https://example-user:example-password@example.invalid/',
          secret: _credentials,
        ),
        (
          address: 'https://example.invalid/dav/',
          secret: const WebDavCredentials(
            username: 'invalid:user',
            password: 'example-password',
          ),
        ),
      ]) {
        await expectLater(
          repository.save(
            name: '声音',
            address: record.address,
            credentials: record.secret,
            isEnabled: true,
          ),
          throwsA(isA<WebDavFailure>()),
        );
      }
      expect(credentials.values, isEmpty);
      expect(await database.select(database.mediaSources).get(), isEmpty);
    },
  );
}

class _MemoryCredentials implements CredentialStore {
  final values = <String, String>{};
  bool failWrite = false;
  bool failDelete = false;

  @override
  Future<void> delete(String key) async {
    if (failDelete) throw StateError('simulated secure storage failure');
    values.remove(key);
  }

  @override
  Future<String?> read(String key) async => values[key];

  @override
  Future<Map<String, String>> readAll() async => Map.of(values);

  @override
  Future<void> write(String key, String value) async {
    if (failWrite) throw StateError('simulated secure storage failure');
    values[key] = value;
  }
}
