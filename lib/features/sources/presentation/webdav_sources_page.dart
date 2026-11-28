import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/empty_state.dart';
import '../application/webdav_providers.dart';
import '../domain/webdav_connection.dart';
import '../domain/webdav_source.dart';
import 'webdav_browser_page.dart';
import 'webdav_editor_page.dart';

class WebDavSourcesPage extends ConsumerStatefulWidget {
  const WebDavSourcesPage({super.key});

  @override
  ConsumerState<WebDavSourcesPage> createState() => _WebDavSourcesPageState();
}

class _WebDavSourcesPageState extends ConsumerState<WebDavSourcesPage> {
  bool _busy = false;
  bool _cleanupPending = false;
  final Map<String, String> _connectionStatus = {};
  WebDavConnection? _activeClient;

  @override
  void initState() {
    super.initState();
    _cleanupCredentials();
  }

  @override
  void dispose() {
    _activeClient?.dispose();
    super.dispose();
  }

  Future<void> _cleanupCredentials() async {
    try {
      await ref.read(webDavRepositoryProvider).cleanupUnusedCredentials();
      if (mounted) setState(() => _cleanupPending = false);
    } catch (_) {
      if (mounted) setState(() => _cleanupPending = true);
    }
  }

  Future<void> _run(Future<void> Function() action) async {
    setState(() => _busy = true);
    try {
      await action();
    } catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              error is WebDavFailure ? error.message : '操作未完成，请重试。',
            ),
          ),
        );
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _edit([WebDavSource? source]) async {
    final cleanupPending = await Navigator.of(context).push<bool>(
      MaterialPageRoute(builder: (_) => WebDavEditorPage(source: source)),
    );
    if (mounted && cleanupPending != null) {
      setState(() {
        _cleanupPending = cleanupPending;
        if (source != null) _connectionStatus.remove(source.id);
      });
    }
  }

  Future<void> _test(WebDavSource source) => _run(() async {
    final credentials = await ref
        .read(webDavRepositoryProvider)
        .readCredentials(source);
    final client = _activeClient = ref.read(webDavClientFactoryProvider)(
      source.rootUri,
      credentials,
    );
    try {
      await client.testConnection();
      if (mounted) setState(() => _connectionStatus[source.id] = '连接成功');
    } catch (error) {
      if (mounted) {
        setState(
          () => _connectionStatus[source.id] = error is WebDavFailure
              ? error.message
              : '连接失败，请重试。',
        );
      }
    } finally {
      client.dispose();
      _activeClient = null;
    }
  });

  Future<void> _browse(WebDavSource source) => _run(() async {
    final credentials = await ref
        .read(webDavRepositoryProvider)
        .readCredentials(source);
    if (!mounted) return;
    await Navigator.of(context).push<void>(
      MaterialPageRoute(
        builder: (_) => WebDavBrowserPage(
          rootUri: source.rootUri,
          credentials: credentials,
        ),
      ),
    );
  });

  Future<void> _remove(WebDavSource source) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('移除来源'),
        content: Text('移除“${source.name}”及其保存的登录凭据？'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('移除'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    await _run(() async {
      final pending = await ref
          .read(webDavRepositoryProvider)
          .remove(source.id);
      if (mounted) {
        setState(() {
          _cleanupPending = pending;
          _connectionStatus.remove(source.id);
        });
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('WebDAV 来源')),
      floatingActionButton: FloatingActionButton.extended(
        onPressed: _busy ? null : () => _edit(),
        icon: const Icon(Icons.add),
        label: const Text('添加 WebDAV'),
      ),
      body: Column(
        children: [
          if (_busy) const LinearProgressIndicator(),
          if (_cleanupPending)
            MaterialBanner(
              content: const Text('部分旧登录凭据尚未清理，请重试。'),
              actions: [
                TextButton(
                  onPressed: _busy ? null : () => _run(_cleanupCredentials),
                  child: const Text('重试清理'),
                ),
              ],
            ),
          Expanded(
            child: ref
                .watch(webDavSourcesProvider)
                .when(
                  loading: () =>
                      const Center(child: CircularProgressIndicator()),
                  error: (_, _) => Padding(
                    padding: const EdgeInsets.all(AppSpacing.lg),
                    child: EmptyState(
                      icon: Icons.error_outline,
                      title: '无法读取来源',
                      actionLabel: '重试',
                      onAction: () => ref.invalidate(webDavSourcesProvider),
                    ),
                  ),
                  data: (sources) {
                    if (sources.isEmpty) {
                      return const Padding(
                        padding: EdgeInsets.all(AppSpacing.lg),
                        child: EmptyState(
                          icon: Icons.dns_outlined,
                          title: '还没有 WebDAV 来源',
                          message: '添加自己的 WebDAV 地址，测试连接并选择音频目录。',
                        ),
                      );
                    }
                    return ListView.separated(
                      padding: const EdgeInsets.fromLTRB(
                        AppSpacing.lg,
                        AppSpacing.md,
                        AppSpacing.lg,
                        104,
                      ),
                      itemCount: sources.length,
                      separatorBuilder: (_, _) =>
                          const SizedBox(height: AppSpacing.md),
                      itemBuilder: (context, index) {
                        final source = sources[index];
                        final status = _connectionStatus[source.id];
                        return Card(
                          child: Padding(
                            padding: const EdgeInsets.all(AppSpacing.md),
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                SwitchListTile.adaptive(
                                  contentPadding: EdgeInsets.zero,
                                  title: Text(source.name),
                                  subtitle: Text(
                                    source.isEnabled ? '已启用' : '已停用',
                                  ),
                                  value: source.isEnabled,
                                  onChanged: _busy
                                      ? null
                                      : (value) => _run(
                                          () => ref
                                              .read(webDavRepositoryProvider)
                                              .setEnabled(source.id, value),
                                        ),
                                ),
                                if (status != null)
                                  Padding(
                                    padding: const EdgeInsets.only(
                                      bottom: AppSpacing.sm,
                                    ),
                                    child: Text(status),
                                  ),
                                Wrap(
                                  spacing: AppSpacing.xs,
                                  children: [
                                    TextButton(
                                      onPressed: _busy
                                          ? null
                                          : () => _browse(source),
                                      child: const Text('浏览目录'),
                                    ),
                                    TextButton(
                                      onPressed: _busy
                                          ? null
                                          : () => _test(source),
                                      child: const Text('测试连接'),
                                    ),
                                    TextButton(
                                      onPressed: _busy
                                          ? null
                                          : () => _edit(source),
                                      child: const Text('编辑'),
                                    ),
                                    TextButton(
                                      onPressed: _busy
                                          ? null
                                          : () => _remove(source),
                                      child: const Text('移除'),
                                    ),
                                  ],
                                ),
                              ],
                            ),
                          ),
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
