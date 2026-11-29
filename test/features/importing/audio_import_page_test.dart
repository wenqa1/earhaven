import 'dart:async';
import 'dart:io';

import 'package:earhaven/features/importing/application/audio_import_controller.dart';
import 'package:earhaven/features/importing/data/local_audio_importer.dart';
import 'package:earhaven/features/importing/domain/audio_import.dart';
import 'package:earhaven/features/importing/presentation/audio_import_page.dart';
import 'package:earhaven/features/library/domain/audio_library.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets(
    'shows import results and new audio after selecting from the page',
    (tester) async {
      final directory = (await tester.runAsync(
        () => Directory.systemTemp.createTemp('earhaven-page-'),
      ))!;
      final library = _AudioLibraryFake();
      addTearDown(() async {
        await directory.delete(recursive: true);
        await library.close();
      });
      final importer = LocalAudioImporter(
        library: library,
        storageDirectory: () async => directory,
        pickFiles: () async => [
          AudioImportFile(
            name: '雨声.mp3',
            openRead: () => Stream.value([1, 2, 3]),
          ),
        ],
      );
      final container = ProviderContainer(
        overrides: [
          audioImporterProvider.overrideWithValue(importer),
          audioLibraryProvider.overrideWithValue(library),
        ],
      );
      addTearDown(container.dispose);
      await tester.pumpWidget(
        UncontrolledProviderScope(
          container: container,
          child: const MaterialApp(home: AudioImportPage()),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('还没有本机音频'), findsOneWidget);
      await tester.runAsync(() async {
        final done = Completer<void>();
        final subscription = container.listen(audioImportProvider, (
          previous,
          next,
        ) {
          if (previous?.running == true && !next.running) done.complete();
        });
        try {
          await tester.tap(find.text('选择音频文件'));
          await done.future.timeout(const Duration(seconds: 10));
        } finally {
          subscription.close();
        }
      });
      await tester.pumpAndSettle();
      expect(find.text('雨声'), findsOneWidget);
      expect(find.text('新增 1 条，重复 0 条，失败 0 条'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  test(
    'controller suppresses duplicate starts and can cancel a pending selection',
    () async {
      final selection = Completer<List<AudioImportFile>>();
      var pickerCalls = 0;
      final library = _AudioLibraryFake();
      addTearDown(library.close);
      final importer = LocalAudioImporter(
        library: library,
        storageDirectory: () async =>
            throw StateError('Cancelled selections must not create storage'),
        pickFiles: () {
          pickerCalls++;
          return selection.future;
        },
      );
      final container = ProviderContainer(
        overrides: [audioImporterProvider.overrideWithValue(importer)],
      );
      addTearDown(container.dispose);
      final controller = container.read(audioImportProvider.notifier);
      final running = controller.start();
      await controller.start();
      controller.cancel();
      selection.complete([]);
      await running;
      expect(pickerCalls, 1);
      expect(container.read(audioImportProvider).running, isFalse);
      expect(container.read(audioImportProvider).error, isNull);
    },
  );
}

class _AudioLibraryFake implements AudioLibrary {
  final _changes = StreamController<List<LibraryAudio>>.broadcast();
  List<LibraryAudio> audio = [];

  @override
  Stream<List<LibraryAudio>> watchAudio() => Stream.multi((controller) {
    controller.add(audio);
    final subscription = _changes.stream.listen(controller.add);
    controller.onCancel = subscription.cancel;
  });

  @override
  Future<bool> registerAudio({
    required String digest,
    required String title,
    required int sizeBytes,
  }) async {
    if (audio.any((track) => track.id == digest)) return false;
    audio = [
      ...audio,
      LibraryAudio(
        id: digest,
        locationId: digest,
        title: title,
        locator: digest,
        sizeBytes: sizeBytes,
      ),
    ];
    _changes.add(audio);
    return true;
  }

  Future<void> close() => _changes.close();
}
