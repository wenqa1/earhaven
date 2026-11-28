import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/empty_state.dart';
import '../application/library_providers.dart';
import '../domain/library_repository.dart';

class LibraryPage extends ConsumerStatefulWidget {
  const LibraryPage({super.key});

  @override
  ConsumerState<LibraryPage> createState() => _LibraryPageState();
}

class _LibraryPageState extends ConsumerState<LibraryPage> {
  LibraryView _view = LibraryView.creators;

  static const List<(LibraryView, String)> _tabs = <(LibraryView, String)>[
    (LibraryView.creators, '博主'),
    (LibraryView.folders, '文件夹'),
    (LibraryView.tags, '标签'),
    (LibraryView.playlists, '列表'),
  ];

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);

    return SafeArea(
      bottom: false,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(
              AppSpacing.lg,
              AppSpacing.sm,
              AppSpacing.sm,
              0,
            ),
            child: Row(
              children: [
                Text('资料库', style: theme.textTheme.headlineSmall),
                const Spacer(),
                IconButton(
                  onPressed: () => context.go('/settings'),
                  icon: const Icon(Icons.add),
                  tooltip: '添加媒体源',
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: AppSpacing.lg),
            child: TextButton.icon(
              onPressed: () => context.push('/import/audio'),
              icon: const Icon(Icons.audio_file_outlined),
              label: const Text('本机音频与导入'),
            ),
          ),
          SizedBox(
            height: 48,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.symmetric(horizontal: AppSpacing.lg),
              itemCount: _tabs.length,
              separatorBuilder: (BuildContext context, int index) =>
                  const SizedBox(width: AppSpacing.sm),
              itemBuilder: (BuildContext context, int index) {
                final (LibraryView view, String label) = _tabs[index];
                return ChoiceChip(
                  label: Text(label),
                  selected: _view == view,
                  showCheckmark: false,
                  onSelected: (bool _) => setState(() => _view = view),
                );
              },
            ),
          ),
          if (_view == LibraryView.playlists)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: AppSpacing.lg),
              child: TextButton.icon(
                onPressed: () => _editPlaylist(),
                icon: const Icon(Icons.playlist_add),
                label: const Text('新建播放列表'),
              ),
            ),
          Expanded(
            child: ref
                .watch(libraryGroupsProvider(_view))
                .when(
                  loading: () =>
                      const Center(child: CircularProgressIndicator()),
                  error: (error, stackTrace) => Padding(
                    padding: const EdgeInsets.all(AppSpacing.lg),
                    child: EmptyState(
                      icon: Icons.error_outline,
                      title: '资料库暂时无法打开',
                      message: '请重试，或重新打开应用。',
                      actionLabel: '重试',
                      onAction: () => ref.read(retryLibraryProvider)(),
                    ),
                  ),
                  data: (groups) => ListView.builder(
                    padding: const EdgeInsets.fromLTRB(
                      AppSpacing.lg,
                      AppSpacing.md,
                      AppSpacing.lg,
                      AppSpacing.xxl,
                    ),
                    itemCount: groups.isEmpty ? 1 : groups.length,
                    itemBuilder: (context, index) {
                      if (groups.isEmpty) return _body();
                      final group = groups[index];
                      return ListTile(
                        key: ValueKey(group.id),
                        leading: Icon(switch (_view) {
                          LibraryView.creators => Icons.person_outline,
                          LibraryView.folders => Icons.folder_outlined,
                          LibraryView.tags => Icons.tag,
                          LibraryView.playlists => Icons.queue_music,
                        }),
                        title: Text(group.name),
                        onTap: _view == LibraryView.playlists
                            ? () => context.push(
                                '/library/playlists/${Uri.encodeComponent(group.id)}',
                              )
                            : null,
                        subtitle: Text('${group.trackCount} 条音频'),
                        trailing: _view == LibraryView.playlists
                            ? PopupMenuButton<String>(
                                tooltip: '${group.name}的操作',
                                onSelected: (action) {
                                  if (action == 'rename') {
                                    _editPlaylist(group);
                                  } else {
                                    _deletePlaylist(group);
                                  }
                                },
                                itemBuilder: (context) => const [
                                  PopupMenuItem(
                                    value: 'rename',
                                    child: Text('重命名'),
                                  ),
                                  PopupMenuItem(
                                    value: 'delete',
                                    child: Text('删除列表'),
                                  ),
                                ],
                              )
                            : null,
                      );
                    },
                  ),
                ),
          ),
        ],
      ),
    );
  }

  Widget _body() {
    return switch (_view) {
      LibraryView.creators => EmptyState(
        icon: Icons.person_outline,
        title: '还没有博主',
        message: '扫描后，第一层文件夹会自动变成博主；同一个人的不同拼写可以手动合并。',
        actionLabel: '去添加媒体源',
        onAction: () => context.go('/settings'),
      ),
      LibraryView.folders => const EmptyState(
        icon: Icons.folder_outlined,
        title: '还没有文件夹',
        message: '保留 NAS 上的原始目录结构，适合按自己的习惯翻找。',
      ),
      LibraryView.tags => const EmptyState(
        icon: Icons.tag,
        title: '还没有标签',
        message: '多选音频后可以批量打标签，比如 #舔耳、#触发音；标签还能组合成"雨夜"这样的场景。',
      ),
      LibraryView.playlists => const EmptyState(
        icon: Icons.queue_music,
        title: '还没有播放列表',
        message: '新建一个播放列表，给下次想听的音频留个位置。',
      ),
    };
  }

  Future<void> _editPlaylist([LibraryGroup? group]) async {
    final repository = ref.read(libraryRepositoryProvider);
    await showDialog<void>(
      context: context,
      barrierDismissible: false,
      builder: (context) => _PlaylistDialog(
        initialName: group?.name,
        onSave: (name) async {
          if (group == null) {
            await repository.createPlaylist(name);
          } else {
            await repository.renamePlaylist(group.id, name);
          }
        },
      ),
    );
  }

  Future<void> _deletePlaylist(LibraryGroup group) async {
    final repository = ref.read(libraryRepositoryProvider);
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('删除播放列表'),
        content: Text('删除“${group.name}”？其中的音频会保留在资料库。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    try {
      await repository.deletePlaylist(group.id);
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('删除失败，请重试。')));
    }
  }
}

class _PlaylistDialog extends StatefulWidget {
  const _PlaylistDialog({required this.onSave, this.initialName});

  final String? initialName;
  final Future<void> Function(String) onSave;

  @override
  State<_PlaylistDialog> createState() => _PlaylistDialogState();
}

class _PlaylistDialogState extends State<_PlaylistDialog> {
  final _formKey = GlobalKey<FormState>();
  late final _name = TextEditingController(text: widget.initialName);
  bool _saving = false;
  String? _error;

  @override
  void dispose() {
    _name.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    if (_saving || !_formKey.currentState!.validate()) return;
    setState(() {
      _saving = true;
      _error = null;
    });
    try {
      await widget.onSave(_name.text);
      if (mounted) Navigator.pop(context);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _saving = false;
        _error = '保存失败，请重试。';
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: !_saving,
      child: AlertDialog(
        title: Text(widget.initialName == null ? '新建播放列表' : '重命名播放列表'),
        content: Form(
          key: _formKey,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              TextFormField(
                controller: _name,
                autofocus: true,
                enabled: !_saving,
                textInputAction: TextInputAction.done,
                decoration: const InputDecoration(labelText: '列表名称'),
                validator: (value) {
                  final name = value?.trim() ?? '';
                  if (name.isEmpty) return '请输入列表名称';
                  if (name.runes.length > 100) return '名称最多 100 个字符';
                  return null;
                },
                onFieldSubmitted: (_) => _save(),
              ),
              if (_error != null) ...[
                const SizedBox(height: AppSpacing.sm),
                Text(
                  _error!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error),
                ),
              ],
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: _saving ? null : () => Navigator.pop(context),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: _saving ? null : _save,
            child: Text(_saving ? '保存中…' : '保存'),
          ),
        ],
      ),
    );
  }
}
