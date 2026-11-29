import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:path/path.dart' as p;

import '../../library/domain/audio_library.dart';
import '../domain/audio_import.dart';

class LocalAudioImporter {
  LocalAudioImporter({
    required this.library,
    required this.pickFiles,
    required this.storageDirectory,
    this.releasePickedFiles,
  });

  final AudioLibrary library;
  final Future<List<AudioImportFile>> Function() pickFiles;
  final Future<Directory> Function() storageDirectory;
  final Future<void> Function()? releasePickedFiles;
  bool _running = false;

  Future<AudioImportResult> importFiles({
    ImportCancellation? cancellation,
    void Function(int completed, int total)? onProgress,
  }) async {
    if (_running) throw StateError('An import is already running');
    _running = true;
    final cancelled = cancellation ?? ImportCancellation();
    var added = 0;
    var duplicates = 0;
    final failures = <String>[];
    try {
      final files = await pickFiles();
      if (files.isEmpty || cancelled.isCancelled) {
        return AudioImportResult(cancelled: cancelled.isCancelled);
      }
      final root = await storageDirectory();
      await root.create(recursive: true);
      for (var i = 0; i < files.length; i++) {
        if (cancelled.isCancelled) break;
        onProgress?.call(i, files.length);
        final selected = files[i];
        final pending = await root.createTemp('pending-');
        try {
          final temporaryFile = File(p.join(pending.path, 'audio.part'));
          final writer = await temporaryFile.open(mode: FileMode.write);
          var length = 0;
          try {
            await for (final chunk in selected.openRead()) {
              if (cancelled.isCancelled) break;
              await writer.writeFrom(chunk);
              length += chunk.length;
            }
            await writer.flush();
          } finally {
            await writer.close();
          }
          if (cancelled.isCancelled) break;
          if (length == 0) throw const FormatException('Empty audio file');
          final digest = (await sha256.bind(temporaryFile.openRead()).first)
              .toString();
          if (cancelled.isCancelled) break;
          final audioDirectory = Directory(p.join(root.path, 'audio'));
          await audioDirectory.create(recursive: true);
          final target = File(p.join(audioDirectory.path, digest));
          if (!await target.exists()) await temporaryFile.rename(target.path);
          // A fully copied orphan can be reused by a retry after a database
          // failure. Keeping it avoids deleting content referenced elsewhere.
          final basename = p.basenameWithoutExtension(selected.name).trim();
          final created = await library.registerAudio(
            digest: digest,
            title: basename.isEmpty ? '未命名音频' : basename,
            sizeBytes: length,
          );
          if (created) {
            added++;
          } else {
            duplicates++;
          }
        } catch (_) {
          failures.add(p.basename(selected.name));
        } finally {
          await pending.delete(recursive: true);
        }
        onProgress?.call(i + 1, files.length);
      }
      return AudioImportResult(
        added: added,
        duplicates: duplicates,
        failedNames: List.unmodifiable(failures),
        cancelled: cancelled.isCancelled,
      );
    } finally {
      try {
        await releasePickedFiles?.call();
      } finally {
        _running = false;
      }
    }
  }
}
