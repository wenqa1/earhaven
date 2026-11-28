import 'dart:async';
import 'dart:io';

import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

import '../data/database/database_provider.dart';
import '../features/library/data/drift_playback_progress_store.dart';
import '../features/library/domain/audio_library.dart';
import '../features/library/domain/playback_progress_store.dart';
import '../features/player/application/player_controller.dart';
import '../features/player/application/player_providers.dart';
import '../features/player/domain/playback.dart';

final playbackProgressStoreProvider = Provider<PlaybackProgressStore>((ref) {
  return DriftPlaybackProgressStore(ref.watch(appDatabaseProvider));
});

final localPlaybackDirectoryProvider = Provider<Future<Directory> Function()>((
  ref,
) {
  return getApplicationSupportDirectory;
});

final localPlaybackCoordinatorProvider = Provider<LocalPlaybackCoordinator>((
  ref,
) {
  final coordinator = LocalPlaybackCoordinator(
    player: ref.watch(playerControllerProvider),
    getProgressStore: () => ref.read(playbackProgressStoreProvider),
    storageDirectory: ref.watch(localPlaybackDirectoryProvider),
  );
  WidgetsBinding.instance.addObserver(coordinator);
  ref.onDispose(() {
    WidgetsBinding.instance.removeObserver(coordinator);
    unawaited(coordinator.dispose());
  });
  return coordinator;
});

class LocalPlaybackCoordinator with WidgetsBindingObserver {
  LocalPlaybackCoordinator({
    required this.player,
    required this.getProgressStore,
    required this.storageDirectory,
    DateTime Function()? now,
  }) : _now = now ?? DateTime.now {
    _subscription = player.states.listen(_observe);
  }

  final PlayerController player;
  final PlaybackProgressStore Function() getProgressStore;
  final Future<Directory> Function() storageDirectory;
  final DateTime Function() _now;
  late final StreamSubscription<PlayerSnapshot> _subscription;
  final Map<String, SavedPlaybackProgress> _pending = {};
  Future<void> _writes = Future<void>.value();
  PlayerSnapshot? _validSnapshot;
  DateTime? _lastQueuedAt;
  void Function(String, VoidCallback)? _onPersistenceError;
  bool _reportedWriteFailure = false;
  bool _disposed = false;
  int _request = 0;

  Future<bool> playLibraryQueue(
    List<LibraryAudio> audio, {
    required int index,
    void Function(String, VoidCallback)? onPersistenceError,
    VoidCallback? onPlaybackStarted,
    bool Function()? isRequestActive,
  }) async {
    if (_disposed || isRequestActive?.call() == false) return false;
    final request = ++_request;
    final transportRevision = player.transportRevision;
    bool current() =>
        _current(request, transportRevision) &&
        isRequestActive?.call() != false;
    if (onPersistenceError != null) _onPersistenceError = onPersistenceError;
    final selected = List<LibraryAudio>.unmodifiable(audio);
    try {
      RangeError.checkValidIndex(index, selected, 'index');
      if (selected.any(
        (track) =>
            track.id.isEmpty ||
            track.locationId.isEmpty ||
            !RegExp(r'^[a-f0-9]{64}$').hasMatch(track.locator),
      )) {
        throw const FormatException('Invalid owned audio locator');
      }
      _observe(player.state);
      _saveCurrent();
      final root = await storageDirectory();
      if (!current()) return false;
      await _writes;
      if (!current()) return false;
      final locationId = selected[index].locationId;
      final stored = await getProgressStore().readPosition(locationId);
      if (!current()) return false;
      final position = _pending[locationId]?.position ?? stored;
      final queue = [
        for (final track in selected)
          PlaybackTrack(
            trackId: track.id,
            locationId: track.locationId,
            title: track.title,
            uri: File(p.join(root.path, 'audio', track.locator)).uri,
          ),
      ];
      unawaited(
        player.playQueue(queue, initialIndex: index, initialPosition: position),
      );
      onPlaybackStarted?.call();
      return true;
    } catch (_) {
      if (current()) {
        _onPersistenceError?.call('暂时无法读取这段音频或播放进度，请重试。', () {
          if (!current()) return;
          unawaited(
            playLibraryQueue(
              selected,
              index: index,
              onPersistenceError: onPersistenceError,
              onPlaybackStarted: onPlaybackStarted,
              isRequestActive: isRequestActive,
            ),
          );
        });
      }
      return false;
    }
  }

  bool _current(int request, int transportRevision) =>
      !_disposed &&
      request == _request &&
      transportRevision == player.transportRevision;

  void _observe(PlayerSnapshot snapshot) {
    if (_disposed) return;
    final previous = _validSnapshot;
    final track = snapshot.currentTrack;
    final previousId = previous?.currentTrack?.locationId;
    final switched = previousId != null && previousId != track?.locationId;
    if (switched ||
        snapshot.phase == PlaybackPhase.loading ||
        snapshot.phase == PlaybackPhase.error) {
      if (previous != null) _queueProgress(previous);
      _validSnapshot = null;
      _lastQueuedAt = null;
      return;
    }
    if (track == null) return;
    if (snapshot.phase == PlaybackPhase.completed) {
      if (previousId == track.locationId) {
        _queueProgress(snapshot, completed: true);
      }
      _validSnapshot = null;
      _lastQueuedAt = null;
      return;
    }
    if (snapshot.phase == PlaybackPhase.idle) {
      if (previousId == track.locationId) _queueProgress(snapshot);
      _validSnapshot = null;
      return;
    }
    if (snapshot.phase != PlaybackPhase.ready &&
        snapshot.phase != PlaybackPhase.buffering) {
      return;
    }
    _validSnapshot = snapshot;
    final now = _now();
    _lastQueuedAt ??= now;
    final paused =
        !snapshot.playing &&
        (previous == null ||
            previous.playing ||
            previous.position != snapshot.position);
    if (paused ||
        now.difference(_lastQueuedAt!) >= const Duration(seconds: 5)) {
      _queueProgress(snapshot);
    }
  }

  void _saveCurrent() {
    final snapshot = _validSnapshot;
    if (snapshot != null) _queueProgress(snapshot);
  }

  void _queueProgress(PlayerSnapshot snapshot, {bool completed = false}) {
    final progress = SavedPlaybackProgress(
      locationId: snapshot.currentTrack!.locationId,
      position: completed ? Duration.zero : snapshot.position,
      duration: snapshot.duration,
    );
    _lastQueuedAt = _now();
    _pending[progress.locationId] = progress;
    _write(progress);
  }

  void _write(SavedPlaybackProgress progress) {
    _writes = _writes.then((_) async {
      if (!identical(_pending[progress.locationId], progress)) return;
      try {
        await getProgressStore().save(progress);
        if (identical(_pending[progress.locationId], progress)) {
          _pending.remove(progress.locationId);
        }
        if (_pending.isEmpty) _reportedWriteFailure = false;
      } catch (_) {
        if (!_reportedWriteFailure && !_disposed) {
          _reportedWriteFailure = true;
          _onPersistenceError?.call(
            '播放进度暂未保存，请重试。',
            () => unawaited(retryPending()),
          );
        }
      }
    });
  }

  Future<void> retryPending() {
    _reportedWriteFailure = false;
    for (final progress in _pending.values.toList()) {
      _write(progress);
    }
    return _writes;
  }

  Future<void> flush() {
    _observe(player.state);
    _saveCurrent();
    return _writes;
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state != AppLifecycleState.resumed) unawaited(flush());
  }

  Future<void> dispose() async {
    if (_disposed) return;
    _observe(player.state);
    _saveCurrent();
    _disposed = true;
    _request++;
    await _subscription.cancel();
    await _writes;
  }
}
