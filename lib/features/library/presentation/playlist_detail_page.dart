import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/local_playback_coordinator.dart';
import '../../../app/local_playback_navigation.dart';
import '../../../app/theme/tokens.dart';
import '../../../design/components/empty_state.dart';
import '../../importing/application/audio_import_controller.dart';
import '../application/library_providers.dart';
import '../domain/audio_library.dart';
import '../domain/library_repository.dart';

class PlaylistDetailPage extends ConsumerWidget {
  const PlaylistDetailPage({required this.id, super.key});

  final String id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final pageContext = context;
    final detail = ref.watch(playlistDetailProvider(id));
    final playlist = detail.asData?.value;
    return Scaffold(
      appBar: AppBar(
        title: Text(playlist?.name ?? '播放列表'),
        actions: [
          if (playlist != null && playlist.members.isNotEmpty)
            IconButton(
              icon: const Icon(Icons.playlist_add),
              tooltip: '添加音频',
              onPressed: () => _pickTrack(context, ref, playlist),
            ),
        ],
      ),
      body: SafeArea(
        child: detail.when(
          loading: () => const Center(child: CircularProgressIndicator()),
          error: (_, _) => ListView(
            padding: const EdgeInsets.all(AppSpacing.lg),
            children: [
              EmptyState(
                icon: Icons.error_outline,
                title: '无法读取播放列表',
                actionLabel: '重试',
                onAction: () => ref.read(retryLibraryProvider)(),
              ),
            ],
          ),
          data: (playlist) {
            if (playlist == null || playlist.members.isEmpty) {
              return ListView(
                padding: const EdgeInsets.all(AppSpacing.lg),
                children: [
                  if (playlist == null)
                    EmptyState(
                      icon: Icons.queue_music,
                      title: '播放列表已不存在',
                      actionLabel: '返回资料库',
                      onAction: () => context.go('/library'),
                    )
                  else
                    EmptyState(
                      icon: Icons.queue_music,
                      title: '列表还没有音频',
                      actionLabel: '添加音频',
                      onAction: () => _pickTrack(context, ref, playlist),
                    ),
                ],
              );
            }
            final queue = playlist.members
                .map((member) => member.audio)
                .whereType<LibraryAudio>()
                .toList();
            return ListView.builder(
              itemCount: playlist.members.length,
              itemBuilder: (context, index) {
                final member = playlist.members[index];
                final audio = member.audio;
                return ListTile(
                  key: ValueKey(member.id),
                  leading: Text('${index + 1}'),
                  title: Text(member.title),
                  subtitle: audio == null ? const Text('本机音频不可用') : null,
                  onTap: audio == null
                      ? null
                      : () => _play(
                          pageContext,
                          ref,
                          queue,
                          queue.indexOf(audio),
                        ),
                  trailing: IconButton(
                    icon: const Icon(Icons.playlist_remove),
                    tooltip: '从列表移除${member.title}',
                    onPressed: () =>
                        _updateMember(context, ref, member.id, add: false),
                  ),
                );
              },
            );
          },
        ),
      ),
    );
  }

  Future<void> _pickTrack(
    BuildContext context,
    WidgetRef ref,
    PlaylistDetail playlist,
  ) async {
    final track = await showModalBottomSheet<LibraryAudio>(
      context: context,
      showDragHandle: true,
      builder: (_) => _TrackPicker(
        memberIds: playlist.members.map((member) => member.id).toSet(),
      ),
    );
    if (track != null && context.mounted) {
      await _updateMember(context, ref, track.id, add: true);
    }
  }

  Future<void> _updateMember(
    BuildContext context,
    WidgetRef ref,
    String trackId, {
    required bool add,
  }) async {
    try {
      final repository = ref.read(libraryRepositoryProvider);
      if (add) {
        await repository.addLocalTrack(id, trackId);
      } else {
        await repository.removeTrack(id, trackId);
      }
    } catch (_) {
      if (!context.mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(add ? '添加失败，请重试。' : '移除失败，请重试。'),
          action: SnackBarAction(
            label: '重试',
            onPressed: () {
              if (context.mounted) {
                _updateMember(context, ref, trackId, add: add);
              }
            },
          ),
        ),
      );
    }
  }

  Future<bool> _play(
    BuildContext context,
    WidgetRef ref,
    List<LibraryAudio> queue,
    int index,
  ) => playLocalAudioAndOpen(
    context: context,
    coordinator: ref.read(localPlaybackCoordinatorProvider),
    audio: queue,
    index: index,
  );
}

class _TrackPicker extends ConsumerWidget {
  const _TrackPicker({required this.memberIds});

  final Set<String> memberIds;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return SafeArea(
      top: false,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: AppSpacing.lg),
            child: Text(
              '添加本机音频',
              style: Theme.of(context).textTheme.titleLarge,
            ),
          ),
          Expanded(
            child: ref
                .watch(importedAudioProvider)
                .when(
                  loading: () =>
                      const Center(child: CircularProgressIndicator()),
                  error: (_, _) => ListView(
                    padding: const EdgeInsets.all(AppSpacing.lg),
                    children: [
                      EmptyState(
                        icon: Icons.error_outline,
                        title: '无法读取本机音频',
                        actionLabel: '重试',
                        onAction: () {
                          ref.read(retryLibraryProvider)();
                          ref.invalidate(importedAudioProvider);
                        },
                      ),
                    ],
                  ),
                  data: (audio) {
                    final available = audio
                        .where((track) => track.isAvailable)
                        .toList();
                    final choices = available
                        .where((track) => !memberIds.contains(track.id))
                        .toList();
                    if (choices.isEmpty) {
                      return ListView(
                        padding: const EdgeInsets.all(AppSpacing.lg),
                        children: [
                          EmptyState(
                            icon: Icons.audio_file_outlined,
                            title: available.isEmpty
                                ? '还没有可添加的本机音频'
                                : '本机音频已全部加入',
                            actionLabel: '去导入音频',
                            onAction: () => context.push('/import/audio'),
                          ),
                        ],
                      );
                    }
                    return ListView.builder(
                      itemCount: choices.length,
                      itemBuilder: (context, index) {
                        final track = choices[index];
                        return ListTile(
                          leading: const Icon(Icons.add),
                          title: Text(track.title),
                          onTap: () => Navigator.pop(context, track),
                        );
                      },
                    );
                  },
                ),
          ),
        ],
      ),
    );
  }
}
