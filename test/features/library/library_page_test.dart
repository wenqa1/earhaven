import 'dart:async';

import 'package:earhaven/features/library/application/library_providers.dart';
import 'package:earhaven/features/library/domain/library_repository.dart';
import 'package:earhaven/features/library/presentation/library_page.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  Future<void> openLibrary(WidgetTester tester, _LibraryFake repository) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [libraryRepositoryProvider.overrideWithValue(repository)],
        child: const MaterialApp(home: Scaffold(body: LibraryPage())),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('列表'));
    await tester.pumpAndSettle();
  }

  testWidgets('create, rename and confirm playlist deletion from the library', (
    tester,
  ) async {
    final repository = _LibraryFake();
    addTearDown(repository.close);
    await openLibrary(tester, repository);
    await tester.tap(find.text('新建播放列表'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(find.text('请输入列表名称'), findsOneWidget);
    await tester.enterText(find.byType(TextFormField), '雨夜');
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(find.text('雨夜'), findsOneWidget);
    expect(find.text('0 条音频'), findsOneWidget);

    await tester.tap(find.byTooltip('雨夜的操作'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('重命名'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField), '睡前');
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(find.text('睡前'), findsOneWidget);
    expect(find.text('雨夜'), findsNothing);

    await tester.tap(find.byTooltip('睡前的操作'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('删除列表'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(repository.groups, hasLength(1));
    await tester.tap(find.byTooltip('睡前的操作'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('删除列表'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('删除'));
    await tester.pumpAndSettle();
    expect(find.text('还没有播放列表'), findsOneWidget);
    expect(repository.groups, isEmpty);
    expect(tester.takeException(), isNull);
  });

  testWidgets('failed saves keep the entered name and can be retried', (
    tester,
  ) async {
    final repository = _LibraryFake()..failSave = true;
    addTearDown(repository.close);
    await openLibrary(tester, repository);
    await tester.tap(find.text('新建播放列表'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField), '雨夜');
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(find.text('保存失败，请重试。'), findsOneWidget);
    expect(find.text('雨夜'), findsOneWidget);
    repository.failSave = false;
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(find.byType(AlertDialog), findsNothing);
    expect(repository.groups.single.name, '雨夜');
  });

  testWidgets('loading errors expose a working retry action', (tester) async {
    final repository = _LibraryFake()..failRead = true;
    addTearDown(repository.close);
    await openLibrary(tester, repository);
    expect(find.text('资料库暂时无法打开'), findsOneWidget);
    repository.failRead = false;
    await tester.tap(find.text('重试'));
    await tester.pumpAndSettle();
    expect(find.text('还没有播放列表'), findsOneWidget);
  });
}

class _LibraryFake extends Fake implements LibraryRepository {
  final _changes = StreamController<List<LibraryGroup>>.broadcast();
  List<LibraryGroup> groups = [];
  bool failSave = false;
  bool failRead = false;

  @override
  Stream<List<LibraryGroup>> watchGroups(LibraryView view) {
    if (failRead) return Stream.error(StateError('read failed'));
    if (view != LibraryView.playlists) return Stream.value([]);
    return Stream.multi((controller) {
      controller.add(groups);
      final subscription = _changes.stream.listen(controller.add);
      controller.onCancel = subscription.cancel;
    });
  }

  @override
  Future<String> createPlaylist(String name) async {
    if (failSave) throw StateError('write failed');
    final id = '${groups.length}';
    groups = [...groups, LibraryGroup(id: id, name: name, trackCount: 0)];
    _changes.add(groups);
    return id;
  }

  @override
  Future<void> renamePlaylist(String id, String name) async {
    groups = [
      for (final group in groups)
        if (group.id == id)
          LibraryGroup(id: id, name: name, trackCount: group.trackCount)
        else
          group,
    ];
    _changes.add(groups);
  }

  @override
  Future<void> deletePlaylist(String id) async {
    groups = groups.where((group) => group.id != id).toList();
    _changes.add(groups);
  }

  Future<void> close() => _changes.close();
}
