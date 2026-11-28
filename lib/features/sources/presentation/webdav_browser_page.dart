import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/empty_state.dart';
import '../application/webdav_providers.dart';
import '../domain/media_source_adapter.dart';
import '../domain/webdav_connection.dart';
import '../domain/webdav_source.dart';

class WebDavBrowserPage extends ConsumerStatefulWidget {
  const WebDavBrowserPage({
    required this.rootUri,
    required this.credentials,
    this.selectDirectory = false,
    super.key,
  });

  final Uri rootUri;
  final WebDavCredentials credentials;
  final bool selectDirectory;

  @override
  ConsumerState<WebDavBrowserPage> createState() => _WebDavBrowserPageState();
}

class _WebDavBrowserPageState extends ConsumerState<WebDavBrowserPage> {
  late final WebDavConnection _client;
  late Uri _directory;
  List<MediaEntry> _entries = [];
  bool _loading = true;
  String? _error;

  @override
  void initState() {
    super.initState();
    _directory = widget.rootUri;
    _client = ref.read(webDavClientFactoryProvider)(
      widget.rootUri,
      widget.credentials,
    );
    _load(_directory);
  }

  @override
  void dispose() {
    _client.dispose();
    super.dispose();
  }

  Future<void> _load(Uri directory) async {
    setState(() {
      _directory = directory;
      _loading = true;
      _error = null;
    });
    try {
      final entries = await _client.listDirectory(directory);
      if (mounted) setState(() => _entries = entries);
    } catch (error) {
      if (mounted) {
        setState(
          () =>
              _error = error is WebDavFailure ? error.message : '暂时无法读取目录，请重试。',
        );
      }
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Uri? get _parent {
    final rootSegments = webDavPathSegments(widget.rootUri);
    final segments = webDavPathSegments(_directory);
    if (segments.length <= rootSegments.length) return null;
    return _directory.replace(
      pathSegments: [...segments.take(segments.length - 1), ''],
    );
  }

  @override
  Widget build(BuildContext context) {
    final relative = webDavPathSegments(_directory)
        .skip(webDavPathSegments(widget.rootUri).length)
        .join(' / ');
    final parent = _parent;
    return Scaffold(
      appBar: AppBar(
        title: Text(widget.selectDirectory ? '选择来源目录' : '浏览目录'),
        actions: [
          IconButton(
            tooltip: '刷新目录',
            onPressed: _loading ? null : () => _load(_directory),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: Column(
        children: [
          ListTile(
            leading: IconButton(
              tooltip: '上一级目录',
              onPressed: parent == null || _loading
                  ? null
                  : () => _load(parent),
              icon: const Icon(Icons.drive_folder_upload_outlined),
            ),
            title: Text(relative.isEmpty ? '来源根目录' : relative),
          ),
          const Divider(height: 1),
          Expanded(
            child: _loading
                ? const Center(child: CircularProgressIndicator())
                : _error != null
                ? Padding(
                    padding: const EdgeInsets.all(AppSpacing.lg),
                    child: EmptyState(
                      icon: Icons.cloud_off_outlined,
                      title: '无法读取目录',
                      message: _error,
                      actionLabel: '重试',
                      onAction: () => _load(_directory),
                    ),
                  )
                : _entries.isEmpty
                ? const Padding(
                    padding: EdgeInsets.all(AppSpacing.lg),
                    child: EmptyState(
                      icon: Icons.folder_open_outlined,
                      title: '这个目录是空的',
                    ),
                  )
                : ListView.builder(
                    itemCount: _entries.length,
                    itemBuilder: (context, index) {
                      final entry = _entries[index];
                      return ListTile(
                        leading: Icon(
                          entry.isDirectory
                              ? Icons.folder_outlined
                              : Icons.insert_drive_file_outlined,
                        ),
                        title: Text(entry.name),
                        trailing: entry.isDirectory
                            ? const Icon(Icons.chevron_right)
                            : null,
                        onTap: entry.isDirectory
                            ? () => _load(Uri.parse(entry.path))
                            : null,
                      );
                    },
                  ),
          ),
          if (widget.selectDirectory)
            SafeArea(
              top: false,
              minimum: const EdgeInsets.all(AppSpacing.lg),
              child: SizedBox(
                width: double.infinity,
                child: FilledButton(
                  onPressed: _loading || _error != null
                      ? null
                      : () => Navigator.of(context).pop(_directory),
                  child: const Text('选择当前目录'),
                ),
              ),
            ),
        ],
      ),
    );
  }
}
