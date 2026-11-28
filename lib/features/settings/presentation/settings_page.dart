import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/theme/tokens.dart';
import '../application/appearance_controller.dart';
import '../domain/appearance.dart';

class SettingsPage extends ConsumerWidget {
  const SettingsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final ThemeData theme = Theme.of(context);
    final AppearanceState appearance = ref.watch(appearanceProvider);
    final AppearanceController controller = ref.read(
      appearanceProvider.notifier,
    );

    return SafeArea(
      bottom: false,
      child: ListView(
        padding: const EdgeInsets.fromLTRB(
          AppSpacing.lg,
          AppSpacing.sm,
          AppSpacing.lg,
          AppSpacing.xxl,
        ),
        children: [
          Text('设置', style: theme.textTheme.headlineSmall),
          const SizedBox(height: AppSpacing.xl),
          const _SectionTitle('外观'),
          _SettingCard(
            title: '首页布局',
            subtitle: '三套排版共用同一份数据，随时可换',
            child: SegmentedButton<HomeLayout>(
              showSelectedIcon: false,
              segments: const <ButtonSegment<HomeLayout>>[
                ButtonSegment<HomeLayout>(
                  value: HomeLayout.list,
                  label: Text('列表'),
                ),
                ButtonSegment<HomeLayout>(
                  value: HomeLayout.immersive,
                  label: Text('沉浸'),
                ),
                ButtonSegment<HomeLayout>(
                  value: HomeLayout.cards,
                  label: Text('卡片'),
                ),
              ],
              selected: <HomeLayout>{appearance.homeLayout},
              onSelectionChanged: (Set<HomeLayout> selection) =>
                  controller.setHomeLayout(selection.first),
            ),
          ),
          const SizedBox(height: AppSpacing.md),
          _SettingCard(
            title: '视觉气质',
            subtitle: '只换颜色与密度，不改布局',
            child: SegmentedButton<AppTemperament>(
              showSelectedIcon: false,
              segments: const <ButtonSegment<AppTemperament>>[
                ButtonSegment<AppTemperament>(
                  value: AppTemperament.library,
                  label: Text('文库'),
                ),
                ButtonSegment<AppTemperament>(
                  value: AppTemperament.cloud,
                  label: Text('云村'),
                ),
                ButtonSegment<AppTemperament>(
                  value: AppTemperament.night,
                  label: Text('夜航'),
                ),
              ],
              selected: <AppTemperament>{appearance.temperament},
              onSelectionChanged: (Set<AppTemperament> selection) =>
                  controller.setTemperament(selection.first),
            ),
          ),
          const SizedBox(height: AppSpacing.md),
          _SettingCard(
            title: '主题',
            subtitle: '默认深色，夜间更省电也更不刺眼',
            child: SegmentedButton<AppThemeMode>(
              showSelectedIcon: false,
              segments: const <ButtonSegment<AppThemeMode>>[
                ButtonSegment<AppThemeMode>(
                  value: AppThemeMode.system,
                  label: Text('跟随'),
                ),
                ButtonSegment<AppThemeMode>(
                  value: AppThemeMode.dark,
                  label: Text('深色'),
                ),
                ButtonSegment<AppThemeMode>(
                  value: AppThemeMode.light,
                  label: Text('浅色'),
                ),
              ],
              selected: <AppThemeMode>{appearance.themeMode},
              onSelectionChanged: (Set<AppThemeMode> selection) =>
                  controller.setThemeMode(selection.first),
            ),
          ),
          const SizedBox(height: AppSpacing.xl),
          const _SectionTitle('媒体源'),
          const _SettingCard(
            title: '飞牛 NAS',
            subtitle: 'WebDAV · 默认端口 5005 / 5006',
            trailing: _PendingBadge('M4'),
            child: SizedBox.shrink(),
          ),
          const SizedBox(height: AppSpacing.md),
          _SettingCard(
            title: '本机音频',
            subtitle: '选择音频并复制到应用，重复内容自动跳过',
            child: Align(
              alignment: Alignment.centerLeft,
              child: TextButton(
                onPressed: () => context.push('/import/audio'),
                child: const Text('管理与导入音频'),
              ),
            ),
          ),
          const SizedBox(height: AppSpacing.xl),
          const _SectionTitle('关于'),
          const _SettingCard(
            title: '版本',
            subtitle: '0.1.0 · 开发预览',
            child: SizedBox.shrink(),
          ),
          const SizedBox(height: AppSpacing.md),
          _SettingCard(
            title: '开源许可',
            subtitle: '本应用以 Apache-2.0 开源，第三方组件许可见此',
            child: Align(
              alignment: Alignment.centerLeft,
              child: TextButton(
                onPressed: () => showLicensePage(
                  context: context,
                  applicationName: '耳畔 Earhaven',
                  applicationVersion: '0.1.0',
                ),
                child: const Text('查看许可'),
              ),
            ),
          ),
          const SizedBox(height: AppSpacing.xl),
          Text(
            '所有音频只来自你自己的设备或 NAS。本应用不接入任何在线曲库，也不收集你的内容。',
            style: theme.textTheme.bodySmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
              height: 1.6,
            ),
          ),
        ],
      ),
    );
  }
}

class _SectionTitle extends StatelessWidget {
  const _SectionTitle(this.title);

  final String title;

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);

    return Padding(
      padding: const EdgeInsets.only(bottom: AppSpacing.sm),
      child: Text(
        title,
        style: theme.textTheme.labelMedium?.copyWith(
          color: theme.colorScheme.onSurfaceVariant,
          fontWeight: FontWeight.w600,
          letterSpacing: 0.4,
        ),
      ),
    );
  }
}

class _SettingCard extends StatelessWidget {
  const _SettingCard({
    required this.title,
    required this.subtitle,
    required this.child,
    this.trailing,
  });

  final String title;
  final String subtitle;
  final Widget child;
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);

    return Container(
      padding: const EdgeInsets.all(AppSpacing.lg),
      decoration: BoxDecoration(
        color: theme.colorScheme.surface,
        borderRadius: BorderRadius.circular(AppRadii.sm),
        border: Border.all(color: theme.dividerColor),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  title,
                  style: theme.textTheme.titleSmall?.copyWith(
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
              ?trailing,
            ],
          ),
          const SizedBox(height: 2),
          Text(
            subtitle,
            style: theme.textTheme.bodySmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
              height: 1.5,
            ),
          ),
          const SizedBox(height: AppSpacing.md),
          child,
        ],
      ),
    );
  }
}

class _PendingBadge extends StatelessWidget {
  const _PendingBadge(this.label);

  final String label;

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);

    return Container(
      padding: const EdgeInsets.symmetric(
        horizontal: AppSpacing.sm,
        vertical: 2,
      ),
      decoration: BoxDecoration(
        color: theme.colorScheme.surfaceContainerHighest,
        borderRadius: BorderRadius.circular(AppRadii.pill),
      ),
      child: Text(
        label,
        style: theme.textTheme.labelSmall?.copyWith(
          color: theme.colorScheme.onSurfaceVariant,
        ),
      ),
    );
  }
}
