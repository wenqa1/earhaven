import 'package:earhaven/app/theme/theme_builder.dart';
import 'package:earhaven/features/importing/application/audio_import_controller.dart';
import 'package:earhaven/features/importing/domain/audio_import.dart';
import 'package:earhaven/features/importing/presentation/audio_import_page.dart';
import 'package:earhaven/features/library/domain/audio_library.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:earhaven/features/player/domain/playback.dart';
import 'package:earhaven/features/player/presentation/player_page.dart';
import 'package:earhaven/features/sources/application/webdav_providers.dart';
import 'package:earhaven/features/sources/domain/media_source_adapter.dart';
import 'package:earhaven/features/sources/domain/webdav_connection.dart';
import 'package:earhaven/features/sources/domain/webdav_source.dart';
import 'package:earhaven/features/sources/presentation/webdav_editor_page.dart';
import 'package:earhaven/features/sources/presentation/webdav_sources_page.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import '../features/player/fake_playback_engine.dart';

const _viewports = [Size(390, 844), Size(960, 720)];
const _longTitle = '雨夜森林里的轻声耳语与连续自然环境声完整录音';

void main() {
  testWidgets(
    'player controls and sleep choices fit both viewports at double text size',
    (tester) async {
      final player = PlayerController(createEngine: FakeEngine.new);
      await player.playQueue([
        PlaybackTrack(
          trackId: 'rain',
          locationId: 'rain-location',
          title: _longTitle,
          uri: Uri.file('/audio/rain'),
        ),
      ]);
      addTearDown(() async {
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.runAsync(player.dispose);
        tester.view.resetPhysicalSize();
        tester.view.resetDevicePixelRatio();
      });
      for (final viewport in _viewports) {
        _setViewport(tester, viewport);
        await tester.pumpWidget(
          ProviderScope(
            overrides: [playerControllerProvider.overrideWithValue(player)],
            child: _scaledApp(const PlayerPage()),
          ),
        );
        await tester.pumpAndSettle();
        expect(
          tester.takeException(),
          isNull,
          reason: 'PlayerPage at $viewport',
        );
        await tester.ensureVisible(find.byTooltip('睡眠定时'));
        await tester.tap(find.byTooltip('睡眠定时'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('播完本条停止').last);
        await tester.pumpAndSettle();
        expect(player.state.sleepAfterCurrent, isTrue);
        await tester.ensureVisible(find.byTooltip('暂停'));
        expect(find.byTooltip('暂停').hitTestable(), findsOneWidget);
        expect(
          tester.takeException(),
          isNull,
          reason: 'Player actions at $viewport',
        );
        await tester.pumpWidget(const SizedBox.shrink());
      }
    },
  );

  testWidgets(
    'local import results and audio rows remain usable with double text',
    (tester) async {
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      for (final viewport in _viewports) {
        _setViewport(tester, viewport);
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              audioImportProvider.overrideWith(_CompletedImport.new),
              importedAudioProvider.overrideWith(
                (ref) => Stream.value([
                  LibraryAudio(
                    id: 'rain',
                    locationId: 'rain-location',
                    title: _longTitle,
                    locator: 'a' * 64,
                    sizeBytes: 1024 * 1024,
                  ),
                ]),
              ),
            ],
            child: _scaledApp(const AudioImportPage()),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.text('新增 2 条，重复 1 条，失败 1 条'), findsOneWidget);
        await tester.ensureVisible(find.byKey(const ValueKey('rain')));
        expect(
          find.byIcon(Icons.play_arrow_rounded).hitTestable(),
          findsOneWidget,
        );
        expect(
          tester.takeException(),
          isNull,
          reason: 'AudioImportPage at $viewport',
        );
        await tester.pumpWidget(const SizedBox.shrink());
      }
    },
  );

  testWidgets(
    'WebDAV sources show cleanup feedback and reachable actions with double text',
    (tester) async {
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      for (final viewport in _viewports) {
        _setViewport(tester, viewport);
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              webDavRepositoryProvider.overrideWithValue(
                _SourcesRepository(cleanupFailure: true),
              ),
            ],
            child: _scaledApp(const WebDavSourcesPage()),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.text('部分旧登录凭据尚未清理，请重试。'), findsOneWidget);
        await tester.ensureVisible(find.text('编辑'));
        expect(find.text('编辑').hitTestable(), findsOneWidget);
        expect(find.text('添加 WebDAV').hitTestable(), findsOneWidget);
        expect(
          tester.takeException(),
          isNull,
          reason: 'WebDavSourcesPage at $viewport',
        );
        await tester.pumpWidget(const SizedBox.shrink());
      }
    },
  );

  testWidgets(
    'WebDAV editor supports scrolling and readable validation at double text',
    (tester) async {
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      for (final viewport in _viewports) {
        _setViewport(tester, viewport);
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              webDavRepositoryProvider.overrideWithValue(_SourcesRepository()),
              webDavClientFactoryProvider.overrideWithValue(
                (_, _) => _ConnectionFake(),
              ),
            ],
            child: _scaledApp(WebDavEditorPage(source: _source)),
          ),
        );
        await tester.pumpAndSettle();
        final helper = find.text('匿名访问时，用户名和密码均留空');
        await tester.ensureVisible(helper);
        expect(
          tester.renderObject<RenderParagraph>(helper).didExceedMaxLines,
          isFalse,
          reason: 'Anonymous access instructions must be readable at $viewport',
        );
        await tester.ensureVisible(find.text('测试连接'));
        await tester.tap(find.text('测试连接'));
        await tester.pumpAndSettle();
        expect(find.text('连接成功，已确认目录访问权限。'), findsOneWidget);
        await tester.ensureVisible(find.byType(TextFormField).at(1));
        await tester.enterText(
          find.byType(TextFormField).at(1),
          'invalid-address',
        );
        await tester.ensureVisible(find.text('保存来源'));
        await tester.tap(find.text('保存来源'));
        await tester.pumpAndSettle();
        final error = find.text(
          const WebDavFailure(WebDavFailureKind.invalidAddress).message,
        );
        await tester.ensureVisible(error);
        expect(
          tester.renderObject<RenderParagraph>(error).didExceedMaxLines,
          isFalse,
          reason: 'Address error must be readable at $viewport',
        );
        expect(
          tester.takeException(),
          isNull,
          reason: 'WebDavEditorPage at $viewport',
        );
        await tester.pumpWidget(const SizedBox.shrink());
      }
    },
  );
}

void _setViewport(WidgetTester tester, Size viewport) {
  tester.view.physicalSize = viewport;
  tester.view.devicePixelRatio = 1;
}

Widget _scaledApp(Widget page) => MaterialApp(
  theme: buildDarkTheme(),
  builder: (context, child) => MediaQuery(
    data: MediaQuery.of(context)
        .copyWith(textScaler: const TextScaler.linear(2)),
    child: child!,
  ),
  home: page,
);

class _CompletedImport extends AudioImportController {
  @override
  AudioImportState build() => const AudioImportState(
    result: AudioImportResult(
      added: 2,
      duplicates: 1,
      failedNames: ['夜晚自然环境与流水声音的完整录音文件.mp3'],
    ),
  );
}

final _source = WebDavSource(
  id: 'example-source',
  name: '自己的声音资料库与夜晚环境音收藏目录',
  rootUri: Uri.parse('https://example.invalid/dav/audio/'),
  isEnabled: true,
);

class _SourcesRepository implements WebDavSourceRepository {
  _SourcesRepository({this.cleanupFailure = false});
  final bool cleanupFailure;

  @override
  Stream<List<WebDavSource>> watchSources() => Stream.value([_source]);
  @override
  Future<WebDavCredentials> readCredentials(WebDavSource source) async =>
      const WebDavCredentials(username: '', password: '');
  @override
  Future<void> cleanupUnusedCredentials() async {
    if (cleanupFailure) throw const WebDavFailure(WebDavFailureKind.storage);
  }

  @override
  Future<WebDavSaveResult> save({
    String? id,
    required String name,
    required String address,
    required WebDavCredentials credentials,
    required bool isEnabled,
  }) async => throw StateError('Validation must stop this save');
  @override
  Future<void> setEnabled(String id, bool enabled) async {}
  @override
  Future<bool> remove(String id) async => false;
}

class _ConnectionFake implements WebDavConnection {
  @override
  Future<void> testConnection() async {}
  @override
  Future<List<MediaEntry>> listDirectory([Uri? directory]) async => [];
  @override
  void dispose() {}
}
