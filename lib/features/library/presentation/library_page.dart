import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/empty_state.dart';

enum LibraryView { creators, folders, tags, playlists }

class LibraryPage extends StatefulWidget {
  const LibraryPage({super.key});

  @override
  State<LibraryPage> createState() => _LibraryPageState();
}

class _LibraryPageState extends State<LibraryPage> {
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
          Expanded(
            child: ListView(
              padding: const EdgeInsets.fromLTRB(
                AppSpacing.lg,
                AppSpacing.md,
                AppSpacing.lg,
                AppSpacing.xxl,
              ),
              children: [_body()],
            ),
          ),
        ],
      ),
    );
  }

  Widget _body() {
    return switch (_view) {
      LibraryView.creators => const EmptyState(
        icon: Icons.person_outline,
        title: '还没有博主',
        message: '扫描后，第一层文件夹会自动变成博主；同一个人的不同拼写可以手动合并。',
        actionLabel: '去添加媒体源',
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
        message: '可以把某个博主的整个系列、或一组标签结果存成列表。',
      ),
    };
  }
}
