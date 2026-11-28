import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/local_playback_coordinator.dart';
import '../../../app/theme/tokens.dart';
import '../../../design/components/empty_state.dart';
import '../../library/application/library_providers.dart';
import '../application/audio_import_controller.dart';

class AudioImportPage extends ConsumerWidget {
  const AudioImportPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final state = ref.watch(audioImportProvider);
    final controller = ref.read(audioImportProvider.notifier);
    final result = state.result;
    return Scaffold(
      appBar: AppBar(title: const Text('本机音频')),
      body: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.all(AppSpacing.lg),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('选中的音频会复制到应用中，占用本机存储空间。相同内容会自动跳过。'),
                const SizedBox(height: AppSpacing.md),
                FilledButton.icon(
                  onPressed: state.running ? null : controller.start,
                  icon: const Icon(Icons.audio_file_outlined),
                  label: const Text('选择音频文件'),
                ),
                if (state.running) ...[
                  const SizedBox(height: AppSpacing.md),
                  LinearProgressIndicator(
                    value: state.total == 0
                        ? null
                        : state.completed / state.total,
                  ),
                  Row(
                    children: [
                      Expanded(
                        child: Text(
                          state.total == 0
                              ? '等待选择音频…'
                              : '已处理 ${state.completed} / ${state.total} 个文件',
                        ),
                      ),
                      TextButton(
                        onPressed: controller.cancel,
                        child: const Text('停止导入'),
                      ),
                    ],
                  ),
                ],
                if (result != null) ...[
                  const SizedBox(height: AppSpacing.sm),
                  Text(
                    '${result.cancelled ? '已停止。' : ''}新增 ${result.added} 条，重复 ${result.duplicates} 条，失败 ${result.failedNames.length} 条',
                  ),
                  if (result.failedNames.isNotEmpty)
                    Text(
                      '未导入 ${result.failedNames.take(3).join('、')}${result.failedNames.length > 3 ? '等文件' : ''}。可重新选择这些文件重试。',
                      maxLines: 3,
                      overflow: TextOverflow.ellipsis,
                    ),
                ],
                if (state.error != null) ...[
                  const SizedBox(height: AppSpacing.sm),
                  Text(
                    state.error!,
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                    ),
                  ),
                ],
              ],
            ),
          ),
          Expanded(
            child: ref
                .watch(importedAudioProvider)
                .when(
                  loading: () =>
                      const Center(child: CircularProgressIndicator()),
                  error: (error, stack) => Padding(
                    padding: const EdgeInsets.all(AppSpacing.lg),
                    child: EmptyState(
                      icon: Icons.error_outline,
                      title: '暂时无法读取音频',
                      actionLabel: '重试',
                      onAction: state.running
                          ? null
                          : () {
                              ref.read(retryLibraryProvider)();
                              ref.invalidate(importedAudioProvider);
                            },
                    ),
                  ),
                  data: (audio) {
                    if (audio.isEmpty) {
                      return const Padding(
                        padding: EdgeInsets.all(AppSpacing.lg),
                        child: EmptyState(
                          icon: Icons.library_music_outlined,
                          title: '还没有本机音频',
                          message: '选择文件后，它们会出现在这里。',
                        ),
                      );
                    }
                    return ListView.builder(
                      itemCount: audio.length,
                      itemBuilder: (context, index) {
                        final track = audio[index];
                        return ListTile(
                          key: ValueKey(track.id),
                          leading: const Icon(Icons.audio_file_outlined),
                          title: Text(track.title),
                          subtitle: Text(
                            '${(track.sizeBytes / 1024 / 1024).toStringAsFixed(1)} MB',
                          ),
                          trailing: const Icon(Icons.play_arrow_rounded),
                          onTap: () async {
                            final messenger = ScaffoldMessenger.of(context);
                            final started = await ref
                                .read(localPlaybackCoordinatorProvider)
                                .playLibraryQueue(
                                  audio,
                                  index: index,
                                  onPersistenceError: (message, retry) {
                                    if (!messenger.mounted) return;
                                    messenger.showSnackBar(
                                      SnackBar(
                                        content: Text(message),
                                        action: SnackBarAction(
                                          label: '重试',
                                          onPressed: retry,
                                        ),
                                      ),
                                    );
                                  },
                                );
                            if (started && context.mounted) {
                              context.push('/player');
                            }
                          },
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
