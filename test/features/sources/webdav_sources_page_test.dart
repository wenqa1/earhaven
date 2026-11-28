import 'dart:async';

import 'package:earhaven/features/sources/application/webdav_providers.dart';
import 'package:earhaven/features/sources/domain/media_source_adapter.dart';
import 'package:earhaven/features/sources/domain/webdav_connection.dart';
import 'package:earhaven/features/sources/domain/webdav_source.dart';
import 'package:earhaven/features/sources/presentation/webdav_sources_page.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets(
    'adds, authenticates, selects a directory, edits, disables and removes a source',
    (tester) async {
      final repository = _RepositoryFake();
      addTearDown(repository.close);
      var connectionTests = 0;
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            webDavRepositoryProvider.overrideWithValue(repository),
            webDavClientFactoryProvider.overrideWithValue(
              (root, credentials) => _ClientFake(
                root,
                credentials,
                onTest: () => connectionTests++,
              ),
            ),
          ],
          child: const MaterialApp(home: WebDavSourcesPage()),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('还没有 WebDAV 来源'), findsOneWidget);
      await tester.tap(find.text('添加 WebDAV'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextFormField).at(0), '我的声音');
      await tester.enterText(
        find.byType(TextFormField).at(1),
        'https://example.invalid/dav/',
      );
      await tester.enterText(
        find.byType(TextFormField).at(2),
        'example-reader',
      );
      await tester.enterText(
        find.byType(TextFormField).at(3),
        'example-password',
      );
      await tester.ensureVisible(find.text('测试连接'));
      await tester.tap(find.text('测试连接'));
      await tester.pumpAndSettle();
      expect(connectionTests, 1);
      expect(find.text('连接成功，已确认目录访问权限。'), findsOneWidget);
      await tester.ensureVisible(find.text('选择目录'));
      await tester.tap(find.text('选择目录'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('雨声 %'));
      await tester.pumpAndSettle();
      expect(find.text('这个目录是空的'), findsOneWidget);
      await tester.tap(find.text('选择当前目录'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('保存来源'));
      await tester.tap(find.text('保存来源'));
      await tester.pumpAndSettle();
      expect(find.text('我的声音'), findsOneWidget);
      expect(repository.sources.single.rootUri.pathSegments, [
        'dav',
        '雨声 %',
        '',
      ]);
      expect(repository.credentials.values.single.username, 'example-reader');
      await tester.tap(find.text('编辑'));
      await tester.pumpAndSettle();
      expect(
        tester
            .widget<TextFormField>(find.byType(TextFormField).at(3))
            .controller!
            .text,
        'example-password',
      );
      await tester.enterText(find.byType(TextFormField).at(0), '晚安声音');
      await tester.ensureVisible(find.text('保存来源'));
      await tester.tap(find.text('保存来源'));
      await tester.pumpAndSettle();
      expect(find.text('晚安声音'), findsOneWidget);
      await tester.tap(find.byType(SwitchListTile));
      await tester.pumpAndSettle();
      expect(repository.sources.single.isEnabled, isFalse);
      expect(find.text('已停用'), findsOneWidget);
      await tester.tap(find.text('移除'));
      await tester.pumpAndSettle();
      await tester.tap(find.widgetWithText(FilledButton, '移除'));
      await tester.pumpAndSettle();
      expect(find.text('还没有 WebDAV 来源'), findsOneWidget);
      expect(repository.credentials, isEmpty);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('shows save failure and retains entered values for retry', (
    tester,
  ) async {
    final repository = _RepositoryFake()..failSave = true;
    addTearDown(repository.close);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [webDavRepositoryProvider.overrideWithValue(repository)],
        child: const MaterialApp(home: WebDavSourcesPage()),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('添加 WebDAV'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).at(0), '测试来源');
    await tester.enterText(
      find.byType(TextFormField).at(1),
      'https://example.invalid/dav/',
    );
    await tester.ensureVisible(find.text('保存来源'));
    await tester.tap(find.text('保存来源'));
    await tester.pumpAndSettle();
    expect(find.text('无法保存或读取来源，请检查本机存储后重试。'), findsOneWidget);
    expect(
      tester
          .widget<TextFormField>(find.byType(TextFormField).first)
          .controller!
          .text,
      '测试来源',
    );
    repository.failSave = false;
    await tester.ensureVisible(find.text('保存来源'));
    await tester.tap(find.text('保存来源'));
    await tester.pumpAndSettle();
    expect(find.text('测试来源'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('requires retry when stored credentials cannot be read', (
    tester,
  ) async {
    final repository = _RepositoryFake();
    addTearDown(repository.close);
    await repository.save(
      name: '已有来源',
      address: 'https://example.invalid/dav/',
      credentials: const WebDavCredentials(
        username: 'example-reader',
        password: 'example-password',
      ),
      isEnabled: true,
    );
    repository.failRead = true;
    await tester.pumpWidget(
      ProviderScope(
        overrides: [webDavRepositoryProvider.overrideWithValue(repository)],
        child: const MaterialApp(home: WebDavSourcesPage()),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('编辑'));
    await tester.pumpAndSettle();
    expect(find.text('无法读取登录凭据'), findsOneWidget);
    expect(find.text('保存来源'), findsNothing);
    repository.failRead = false;
    await tester.tap(find.text('重试'));
    await tester.pumpAndSettle();
    expect(find.text('保存来源'), findsOneWidget);
    expect(
      tester
          .widget<TextFormField>(find.byType(TextFormField).at(3))
          .controller!
          .text,
      'example-password',
    );
    expect(tester.takeException(), isNull);
  });
}

class _ClientFake implements WebDavConnection {
  _ClientFake(this.rootUri, WebDavCredentials _, {required this.onTest});

  final Uri rootUri;
  final void Function() onTest;

  @override
  void dispose() {}

  @override
  Future<void> testConnection() async => onTest();

  @override
  Future<List<MediaEntry>> listDirectory([Uri? directory]) async {
    if ((directory ?? rootUri) != rootUri) return [];
    return [
      MediaEntry(
        name: '雨声 %',
        path: rootUri.resolve('%E9%9B%A8%E5%A3%B0%20%25/').toString(),
        isDirectory: true,
      ),
    ];
  }
}

class _RepositoryFake implements WebDavSourceRepository {
  final sources = <WebDavSource>[];
  final credentials = <String, WebDavCredentials>{};
  final _changes = StreamController<List<WebDavSource>>.broadcast();
  bool failSave = false;
  bool failRead = false;

  @override
  Stream<List<WebDavSource>> watchSources() => Stream.multi((controller) {
    controller.add(List.of(sources));
    final subscription = _changes.stream.listen(controller.add);
    controller.onCancel = subscription.cancel;
  });

  @override
  Future<WebDavCredentials> readCredentials(WebDavSource source) async {
    if (failRead) throw const WebDavFailure(WebDavFailureKind.storage);
    return credentials[source.id]!;
  }

  @override
  Future<WebDavSaveResult> save({
    String? id,
    required String name,
    required String address,
    required WebDavCredentials credentials,
    required bool isEnabled,
  }) async {
    if (failSave) throw const WebDavFailure(WebDavFailureKind.storage);
    final source = WebDavSource(
      id: id ?? 'example-source',
      name: name,
      rootUri: parseWebDavAddress(address),
      isEnabled: isEnabled,
    );
    sources.removeWhere((existing) => existing.id == source.id);
    sources.add(source);
    this.credentials[source.id] = credentials;
    _changes.add(List.of(sources));
    return WebDavSaveResult(source: source);
  }

  @override
  Future<void> setEnabled(String id, bool enabled) async {
    final source = sources.singleWhere((source) => source.id == id);
    await save(
      id: id,
      name: source.name,
      address: source.rootUri.toString(),
      credentials: credentials[id]!,
      isEnabled: enabled,
    );
  }

  @override
  Future<bool> remove(String id) async {
    sources.removeWhere((source) => source.id == id);
    credentials.remove(id);
    _changes.add(List.of(sources));
    return false;
  }

  @override
  Future<void> cleanupUnusedCredentials() async {}

  Future<void> close() => _changes.close();
}
