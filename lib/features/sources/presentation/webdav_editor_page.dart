import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../app/theme/tokens.dart';
import '../../../design/components/empty_state.dart';
import '../application/webdav_providers.dart';
import '../domain/webdav_connection.dart';
import '../domain/webdav_source.dart';
import 'webdav_browser_page.dart';

class WebDavEditorPage extends ConsumerStatefulWidget {
  const WebDavEditorPage({this.source, super.key});

  final WebDavSource? source;

  @override
  ConsumerState<WebDavEditorPage> createState() => _WebDavEditorPageState();
}

class _WebDavEditorPageState extends ConsumerState<WebDavEditorPage> {
  final _form = GlobalKey<FormState>();
  final _name = TextEditingController();
  final _address = TextEditingController();
  final _username = TextEditingController();
  final _password = TextEditingController();
  bool _enabled = true;
  bool _loading = false;
  bool _credentialLoadFailed = false;
  bool _busy = false;
  bool _obscurePassword = true;
  bool _statusIsError = false;
  String? _status;
  WebDavConnection? _activeClient;

  @override
  void initState() {
    super.initState();
    final source = widget.source;
    if (source != null) {
      _name.text = source.name;
      _address.text = source.rootUri.toString();
      _enabled = source.isEnabled;
      _loading = true;
      _loadCredentials(source);
    }
  }

  Future<void> _loadCredentials(WebDavSource source) async {
    setState(() {
      _loading = true;
      _credentialLoadFailed = false;
      _status = null;
    });
    try {
      final credentials = await ref
          .read(webDavRepositoryProvider)
          .readCredentials(source);
      if (mounted) {
        _username.text = credentials.username;
        _password.text = credentials.password;
      }
    } catch (error) {
      _showError(error);
      if (mounted) {
        setState(
          () => _credentialLoadFailed =
              error is! WebDavFailure ||
              error.kind != WebDavFailureKind.missingCredentials,
        );
      }
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  @override
  void dispose() {
    _activeClient?.dispose();
    _name.dispose();
    _address.dispose();
    _username.dispose();
    _password.dispose();
    super.dispose();
  }

  WebDavCredentials get _credentials =>
      WebDavCredentials(username: _username.text, password: _password.text);

  void _showError(Object error) {
    if (!mounted) return;
    setState(() {
      _statusIsError = true;
      _status = error is WebDavFailure ? error.message : '操作未完成，请重试。';
    });
  }

  void _clearStatus(String _) {
    if (_status != null) setState(() => _status = null);
  }

  Future<void> _test() async {
    setState(() {
      _busy = true;
      _status = null;
    });
    try {
      final client = _activeClient = ref.read(webDavClientFactoryProvider)(
        parseWebDavAddress(_address.text),
        _credentials,
      );
      await client.testConnection();
      if (mounted) {
        setState(() {
          _status = '连接成功，已确认目录访问权限。';
          _statusIsError = false;
        });
      }
    } catch (error) {
      _showError(error);
    } finally {
      _activeClient?.dispose();
      _activeClient = null;
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _chooseDirectory() async {
    try {
      final root = parseWebDavAddress(_address.text);
      final credentials = _credentials;
      credentials.validate();
      final selected = await Navigator.of(context).push<Uri>(
        MaterialPageRoute(
          builder: (_) => WebDavBrowserPage(
            rootUri: root,
            credentials: credentials,
            selectDirectory: true,
          ),
        ),
      );
      if (mounted && selected != null) {
        setState(() {
          _address.text = selected.toString();
          _status = null;
        });
      }
    } catch (error) {
      _showError(error);
    }
  }

  Future<void> _save() async {
    if (!_form.currentState!.validate()) return;
    setState(() {
      _busy = true;
      _status = null;
    });
    try {
      final result = await ref
          .read(webDavRepositoryProvider)
          .save(
            id: widget.source?.id,
            name: _name.text,
            address: _address.text,
            credentials: _credentials,
            isEnabled: _enabled,
          );
      if (mounted) Navigator.of(context).pop(result.cleanupPending);
    } catch (error) {
      _showError(error);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final editable = !_loading && !_busy;
    return Scaffold(
      appBar: AppBar(
        title: Text(widget.source == null ? '添加 WebDAV' : '编辑 WebDAV'),
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : _credentialLoadFailed
          ? Padding(
              padding: const EdgeInsets.all(AppSpacing.lg),
              child: EmptyState(
                icon: Icons.lock_outline,
                title: '无法读取登录凭据',
                message: _status,
                actionLabel: '重试',
                onAction: () => _loadCredentials(widget.source!),
              ),
            )
          : Form(
              key: _form,
              child: ListView(
                padding: const EdgeInsets.all(AppSpacing.lg),
                children: [
                  TextFormField(
                    controller: _name,
                    enabled: editable,
                    decoration: const InputDecoration(labelText: '来源名称'),
                    maxLength: 100,
                    validator: (value) => value == null || value.trim().isEmpty
                        ? '请输入来源名称'
                        : null,
                  ),
                  const SizedBox(height: AppSpacing.md),
                  TextFormField(
                    controller: _address,
                    enabled: editable,
                    decoration: const InputDecoration(
                      labelText: 'WebDAV 目录地址',
                      hintText: 'https://example.invalid/dav/',
                      errorMaxLines: 6,
                    ),
                    keyboardType: TextInputType.url,
                    autocorrect: false,
                    enableSuggestions: false,
                    onChanged: _clearStatus,
                    validator: (value) {
                      try {
                        parseWebDavAddress(value ?? '');
                        return null;
                      } on WebDavFailure catch (error) {
                        return error.message;
                      }
                    },
                  ),
                  const SizedBox(height: AppSpacing.md),
                  TextFormField(
                    controller: _username,
                    enabled: editable,
                    decoration: const InputDecoration(
                      labelText: '用户名',
                      helperText: '匿名访问时，用户名和密码均留空',
                      helperMaxLines: 3,
                      errorMaxLines: 3,
                    ),
                    autocorrect: false,
                    enableSuggestions: false,
                    enableIMEPersonalizedLearning: false,
                    onChanged: _clearStatus,
                    validator: (_) {
                      try {
                        _credentials.validate();
                        return null;
                      } on WebDavFailure catch (error) {
                        return error.message;
                      }
                    },
                  ),
                  const SizedBox(height: AppSpacing.md),
                  TextFormField(
                    controller: _password,
                    enabled: editable,
                    decoration: InputDecoration(
                      labelText: '密码',
                      suffixIcon: IconButton(
                        tooltip: _obscurePassword ? '显示密码' : '隐藏密码',
                        onPressed: editable
                            ? () => setState(
                                () => _obscurePassword = !_obscurePassword,
                              )
                            : null,
                        icon: Icon(
                          _obscurePassword
                              ? Icons.visibility_outlined
                              : Icons.visibility_off_outlined,
                        ),
                      ),
                    ),
                    obscureText: _obscurePassword,
                    autocorrect: false,
                    enableSuggestions: false,
                    enableIMEPersonalizedLearning: false,
                    onChanged: _clearStatus,
                  ),
                  const SizedBox(height: AppSpacing.md),
                  SwitchListTile.adaptive(
                    contentPadding: EdgeInsets.zero,
                    title: const Text('启用来源'),
                    value: _enabled,
                    onChanged: editable
                        ? (value) => setState(() => _enabled = value)
                        : null,
                  ),
                  const SizedBox(height: AppSpacing.md),
                  Wrap(
                    spacing: AppSpacing.sm,
                    runSpacing: AppSpacing.sm,
                    children: [
                      OutlinedButton.icon(
                        onPressed: editable ? _test : null,
                        icon: const Icon(Icons.wifi_tethering),
                        label: const Text('测试连接'),
                      ),
                      OutlinedButton.icon(
                        onPressed: editable ? _chooseDirectory : null,
                        icon: const Icon(Icons.folder_open_outlined),
                        label: const Text('选择目录'),
                      ),
                    ],
                  ),
                  if (_busy) ...[
                    const SizedBox(height: AppSpacing.md),
                    const LinearProgressIndicator(),
                  ],
                  if (_status != null) ...[
                    const SizedBox(height: AppSpacing.md),
                    Text(
                      _status!,
                      style: TextStyle(
                        color: _statusIsError
                            ? Theme.of(context).colorScheme.error
                            : null,
                      ),
                    ),
                  ],
                  const SizedBox(height: AppSpacing.lg),
                  FilledButton(
                    onPressed: editable ? _save : null,
                    child: const Text('保存来源'),
                  ),
                ],
              ),
            ),
    );
  }
}
