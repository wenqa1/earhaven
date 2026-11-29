import 'package:file_picker/file_picker.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:path_provider/path_provider.dart';

import '../../../data/database/database_provider.dart';
import '../../library/data/drift_audio_library.dart';
import '../../library/domain/audio_library.dart';
import '../data/local_audio_importer.dart';
import '../domain/audio_import.dart';

final audioLibraryProvider = Provider<AudioLibrary>((ref) {
  return DriftAudioLibrary(ref.watch(appDatabaseProvider));
});

final importedAudioProvider = StreamProvider.autoDispose<List<LibraryAudio>>((
  ref,
) {
  return ref.watch(audioLibraryProvider).watchAudio();
});

final audioImporterProvider = Provider<LocalAudioImporter>((ref) {
  return LocalAudioImporter(
    library: ref.watch(audioLibraryProvider),
    storageDirectory: getApplicationSupportDirectory,
    releasePickedFiles: FilePicker.clearTemporaryFiles,
    pickFiles: () async {
      final files = await FilePicker.pickFiles(type: FileType.audio);
      return [
        for (final file in files)
          AudioImportFile(name: file.name, openRead: file.readAsByteStream),
      ];
    },
  );
});

class AudioImportState {
  const AudioImportState({
    this.running = false,
    this.completed = 0,
    this.total = 0,
    this.result,
    this.error,
  });

  final bool running;
  final int completed;
  final int total;
  final AudioImportResult? result;
  final String? error;
}

final audioImportProvider =
    NotifierProvider<AudioImportController, AudioImportState>(
      AudioImportController.new,
    );

class AudioImportController extends Notifier<AudioImportState> {
  ImportCancellation? _cancellation;

  @override
  AudioImportState build() {
    ref.onDispose(() => _cancellation?.cancel());
    return const AudioImportState();
  }

  Future<void> start() async {
    if (state.running) return;
    final cancellation = _cancellation = ImportCancellation();
    state = const AudioImportState(running: true);
    try {
      final result = await ref
          .read(audioImporterProvider)
          .importFiles(
            cancellation: cancellation,
            onProgress: (completed, total) {
              if (ref.mounted) {
                state = AudioImportState(
                  running: true,
                  completed: completed,
                  total: total,
                );
              }
            },
          );
      if (ref.mounted) state = AudioImportState(result: result);
    } catch (_) {
      if (ref.mounted) {
        state = const AudioImportState(
          error: '导入未完成，请检查文件权限和剩余空间后重试。已加入的音频会保留。',
        );
      }
    } finally {
      _cancellation = null;
    }
  }

  void cancel() => _cancellation?.cancel();
}
