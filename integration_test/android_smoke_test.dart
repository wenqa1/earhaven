import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';

import 'package:audio_service/audio_service.dart';
import 'package:crypto/crypto.dart';
import 'package:drift/drift.dart' hide Column, isNull;
import 'package:earhaven/app/local_playback_coordinator.dart';
import 'package:earhaven/core/security/credential_store.dart';
import 'package:earhaven/data/database/app_database.dart';
import 'package:earhaven/data/database/database_provider.dart';
import 'package:earhaven/features/importing/application/audio_import_controller.dart';
import 'package:earhaven/features/importing/data/local_audio_importer.dart';
import 'package:earhaven/features/importing/domain/audio_import.dart';
import 'package:earhaven/features/library/data/drift_audio_library.dart';
import 'package:earhaven/features/player/application/player_controller.dart';
import 'package:earhaven/features/player/application/player_providers.dart';
import 'package:earhaven/features/player/domain/playback.dart';
import 'package:earhaven/features/player/presentation/player_page.dart';
import 'package:earhaven/features/sources/application/webdav_providers.dart';
import 'package:earhaven/features/sources/domain/webdav_source.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

const _stepTimeout = Duration(seconds: 15);

void main() {
  final binding = IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets(
    'Android plugins import, play, persist progress and round-trip fixture credentials',
    (tester) async {
      expect(Platform.isAndroid, isTrue, reason: 'Run this test on Android.');
      final wav = _silentWav();
      final digest = sha256.convert(wav).toString();
      final fixtureTitle = 'earhaven-native-smoke-${digest.substring(0, 16)}';
      final sourceName = 'Native smoke ${digest.substring(0, 16)}';
      final fixtureCredentials = WebDavCredentials(
        username: 'fixture-reader',
        password: 'fixture-only-${digest.substring(16, 32)}',
      );
      // Keep the real Android Keystore backend isolated from user credentials.
      final credentials = SecureCredentialStore(
        storage: const FlutterSecureStorage(
          aOptions: AndroidOptions(
            resetOnError: false,
            migrateWithBackup: true,
            storageNamespace: 'earhaven.integration.android_smoke',
          ),
        ),
      );
      final container = ProviderContainer(
        overrides: [credentialStoreProvider.overrideWithValue(credentials)],
      );
      final database = container.read(appDatabaseProvider);
      final player = container.read(playerControllerProvider);
      final coordinator = container.read(localPlaybackCoordinatorProvider);
      final sourceRepository = container.read(webDavRepositoryProvider);
      File? importedFile;
      bool ownsAudioFixture = false;
      bool localSourceExisted = true;
      final report = <String, Object>{};

      try {
        await tester.pumpWidget(
          UncontrolledProviderScope(
            container: container,
            child: const MaterialApp(home: PlayerPage()),
          ),
        );
        final support = await _bounded(getApplicationSupportDirectory());
        importedFile = File(p.join(support.path, 'audio', digest));
        final priorLocations = await _bounded(
          (database.select(database.trackLocations)..where(
                (row) =>
                    row.sourceId.equals(DriftAudioLibrary.sourceId) &
                    row.locator.equals(digest),
              ))
              .get(),
        );
        expect(
          priorLocations,
          isEmpty,
          reason: 'Fixture digest must be fresh.',
        );
        expect(await _bounded(importedFile.exists()), isFalse);
        localSourceExisted =
            await _bounded(
              (database.select(database.mediaSources)
                    ..where((row) => row.id.equals(DriftAudioLibrary.sourceId)))
                  .getSingleOrNull(),
            ) !=
            null;
        ownsAudioFixture = true;

        final library = container.read(audioLibraryProvider);
        final importer = LocalAudioImporter(
          library: library,
          storageDirectory: getApplicationSupportDirectory,
          pickFiles: () async => [
            AudioImportFile(
              name: '$fixtureTitle.wav',
              openRead: () => Stream<List<int>>.value(wav),
            ),
          ],
        );
        // Native writes cannot be cancelled by Future.timeout. Await their
        // completion before finally can clean up their files and records.
        // The test-level timeout still bounds a stalled native run.
        final result = await importer.importFiles();
        expect(result.added, 1);
        expect(result.failedNames, isEmpty);
        expect(await _bounded(importedFile.length()), wav.length);
        final audio = (await _bounded(library.watchAudio().first))
            .where((track) => track.locator == digest)
            .toList();
        expect(audio, hasLength(1));

        final started = await _bounded(
          coordinator.playLibraryQueue(audio, index: 0),
        );
        expect(started, isTrue);
        await _waitForPlayer(
          player,
          () =>
              player.state.phase == PlaybackPhase.ready &&
              player.state.playing &&
              (player.state.duration?.inMilliseconds ?? 0) > 0,
          'native WAV decoder readiness',
        );
        expect(player.state.duration!.inSeconds, inInclusiveRange(17, 19));
        report['durationMs'] = player.state.duration!.inMilliseconds;
        await _waitForPlayer(
          player,
          () => player.state.position >= const Duration(milliseconds: 400),
          'native playback position advancement',
        );
        report['advancedPositionMs'] = player.state.position.inMilliseconds;

        await player.pause();
        expect(player.state.playing, isFalse);
        expect(player.state.error, isNull);
        await Future<void>.delayed(const Duration(milliseconds: 100));
        final pausedAt = player.state.position;
        expect(pausedAt, lessThan(const Duration(seconds: 3)));
        await Future<void>.delayed(const Duration(milliseconds: 350));
        expect(
          (player.state.position - pausedAt).inMilliseconds.abs(),
          lessThan(150),
        );
        await player.seek(const Duration(seconds: 15));
        await _waitForPlayer(
          player,
          () =>
              (player.state.position - const Duration(seconds: 15))
                  .inMilliseconds
                  .abs() <
              250,
          'seek position publication',
        );
        await coordinator.flush();
        final progress = await _bounded(
          (database.select(database.playbackProgress)..where(
                (row) => row.trackLocationId.equals(audio.single.locationId),
              ))
              .getSingle(),
        );
        expect(progress.positionMs, inInclusiveRange(14750, 15250));
        final trackRow = await _bounded(
          (database.select(
            database.tracks,
          )..where((row) => row.id.equals(audio.single.id))).getSingle(),
        );
        expect(trackRow.durationMs, greaterThan(0));
        report['savedPositionMs'] = progress.positionMs;

        final resumed = Stopwatch()..start();
        await player.play();
        await _waitForPlayer(
          player,
          () => player.state.phase == PlaybackPhase.completed,
          'native completion after seeking near the end',
          timeout: const Duration(seconds: 6),
        );
        // just_audio and the controller publish optimistic seek positions.
        // Only the native decoder can complete this 18-second file within six
        // seconds of resuming near its end, proving the seek reached Android.
        report['nativeSeekCompletionMs'] = resumed.elapsedMilliseconds;

        final savedSource = await sourceRepository.save(
          name: sourceName,
          address: 'https://example.invalid/native-smoke/',
          credentials: fixtureCredentials,
          isEnabled: false,
        );
        final restored = await _bounded(
          sourceRepository.readCredentials(savedSource.source),
        );
        expect(restored.username, fixtureCredentials.username);
        expect(restored.password, fixtureCredentials.password);
        expect(await sourceRepository.remove(savedSource.source.id), isFalse);
        expect(
          await _bounded(credentials.read(savedSource.source.credentialRef!)),
          isNull,
        );
        report['secureStorageRoundTrip'] = true;
      } finally {
        final cleanupFailures = <String>[];
        Future<void> cleanup(
          String label,
          Future<void> Function() action,
        ) async {
          try {
            await action();
          } catch (error) {
            cleanupFailures.add('$label (${error.runtimeType})');
          }
        }

        await cleanup('stop playback', () async {
          await player.stop();
          expect(
            player.playbackState.value.processingState,
            AudioProcessingState.idle,
          );
        });
        await cleanup('flush playback progress', coordinator.flush);
        await cleanup('remove fixture WebDAV source', () async {
          final fixtureSources =
              await (database.select(database.mediaSources)..where(
                    (row) =>
                        row.kind.equals('webdav') & row.name.equals(sourceName),
                  ))
                  .get();
          for (final source in fixtureSources) {
            expect(await sourceRepository.remove(source.id), isFalse);
          }
          await sourceRepository.cleanupUnusedCredentials();
        });
        if (ownsAudioFixture) {
          await cleanup(
            'remove fixture library entries',
            () => _removeAudioFixture(
              database,
              digest: digest,
              title: fixtureTitle,
              removeEmptyLocalSource: !localSourceExisted,
            ),
          );
          await cleanup('remove fixture audio copy', () async {
            final file = importedFile!;
            if (await file.exists()) await file.delete();
          });
        }
        await cleanup('dispose coordinator', coordinator.dispose);
        await tester.pumpWidget(const SizedBox.shrink());
        await cleanup('dispose native audio player', player.dispose);
        container.dispose();
        await cleanup('close fixture database connection', database.close);
        expect(
          cleanupFailures,
          isEmpty,
          reason: 'Native smoke cleanup must complete.',
        );
      }
      report['fixtureCleanup'] = true;
      binding.reportData = report;
    },
    timeout: const Timeout(Duration(seconds: 90)),
  );
}

Future<T> _bounded<T>(Future<T> operation) => operation.timeout(_stepTimeout);

Future<void> _waitForPlayer(
  PlayerController player,
  bool Function() complete,
  String stage, {
  Duration timeout = _stepTimeout,
}) async {
  final timer = Stopwatch()..start();
  while (!complete()) {
    if (player.state.phase == PlaybackPhase.error) {
      throw TestFailure('Native playback failed during $stage.');
    }
    if (timer.elapsed >= timeout) {
      throw TimeoutException('Timed out waiting for $stage.', timeout);
    }
    await Future<void>.delayed(const Duration(milliseconds: 100));
  }
}

Uint8List _silentWav() {
  const sampleRate = 16000;
  const dataLength = sampleRate * 18 * 2;
  final bytes = Uint8List(68 + dataLength);
  final header = ByteData.sublistView(bytes);
  bytes.setRange(0, 4, ascii.encode('RIFF'));
  header.setUint32(4, bytes.length - 8, Endian.little);
  bytes.setRange(8, 12, ascii.encode('WAVE'));
  bytes.setRange(12, 16, ascii.encode('fmt '));
  header.setUint32(16, 16, Endian.little);
  header.setUint16(20, 1, Endian.little);
  header.setUint16(22, 1, Endian.little);
  header.setUint32(24, sampleRate, Endian.little);
  header.setUint32(28, sampleRate * 2, Endian.little);
  header.setUint16(32, 2, Endian.little);
  header.setUint16(34, 16, Endian.little);
  bytes.setRange(36, 40, ascii.encode('JUNK'));
  header.setUint32(40, 16, Endian.little);
  final random = Random.secure();
  for (var index = 44; index < 60; index++) {
    bytes[index] = random.nextInt(256);
  }
  bytes.setRange(60, 64, ascii.encode('data'));
  header.setUint32(64, dataLength, Endian.little);
  return bytes;
}

Future<void> _removeAudioFixture(
  AppDatabase database, {
  required String digest,
  required String title,
  required bool removeEmptyLocalSource,
}) => database.transaction(() async {
  final locations =
      await (database.select(database.trackLocations)..where(
            (row) =>
                row.sourceId.equals(DriftAudioLibrary.sourceId) &
                row.locator.equals(digest),
          ))
          .get();
  for (final location in locations) {
    await (database.delete(
      database.trackLocations,
    )..where((row) => row.id.equals(location.id))).go();
    await database.customUpdate(
      'DELETE FROM tracks WHERE id = ? AND title = ? '
      'AND NOT EXISTS (SELECT 1 FROM track_locations WHERE track_id = tracks.id)',
      variables: [Variable(location.trackId), Variable(title)],
      updates: {database.tracks},
    );
  }
  if (removeEmptyLocalSource) {
    await database.customUpdate(
      'DELETE FROM media_sources WHERE id = ? '
      'AND NOT EXISTS (SELECT 1 FROM track_locations WHERE source_id = media_sources.id)',
      variables: [const Variable(DriftAudioLibrary.sourceId)],
      updates: {database.mediaSources},
    );
  }
});
