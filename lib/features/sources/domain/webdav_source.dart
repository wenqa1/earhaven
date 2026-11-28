enum WebDavFailureKind {
  invalidAddress,
  invalidCredentials,
  authentication,
  forbidden,
  notFound,
  redirected,
  certificate,
  connection,
  timeout,
  invalidResponse,
  responseTooLarge,
  storage,
  missingCredentials,
  missingSource,
}

class WebDavFailure implements Exception {
  const WebDavFailure(this.kind);

  final WebDavFailureKind kind;

  String get message => switch (kind) {
    WebDavFailureKind.invalidAddress =>
      '请输入完整的 HTTP 或 HTTPS 目录地址，地址中不能包含账号、查询参数或片段。',
    WebDavFailureKind.invalidCredentials => '请检查用户名和密码，用户名不能包含冒号。',
    WebDavFailureKind.authentication => '认证失败，请检查用户名和密码。',
    WebDavFailureKind.forbidden => '该账号没有访问此目录的权限。',
    WebDavFailureKind.notFound => '找不到这个目录，请检查 WebDAV 地址。',
    WebDavFailureKind.redirected => '服务器要求跳转，请填写跳转后的 WebDAV 目录地址。',
    WebDavFailureKind.certificate => '无法验证服务器证书，请检查 HTTPS 证书配置。',
    WebDavFailureKind.connection => '无法连接服务器，请检查网络和 WebDAV 服务。',
    WebDavFailureKind.timeout => '连接超时，请稍后重试。',
    WebDavFailureKind.invalidResponse => '服务器未返回有效的 WebDAV 目录。',
    WebDavFailureKind.responseTooLarge => '目录响应过大，请选择范围更小的目录。',
    WebDavFailureKind.storage => '无法保存或读取来源，请检查本机存储后重试。',
    WebDavFailureKind.missingCredentials => '此来源需要重新填写账号和密码。',
    WebDavFailureKind.missingSource => '该来源已被移除，请返回来源列表。',
  };

  @override
  String toString() => 'WebDavFailure(${kind.name})';
}

class WebDavCredentials {
  const WebDavCredentials({required this.username, required this.password});

  final String username;
  final String password;

  void validate() {
    if (username.contains(':') ||
        username.contains(RegExp(r'[\x00-\x1f\x7f]')) ||
        username.length > 256 ||
        password.length > 4096 ||
        (username.isEmpty && password.isNotEmpty)) {
      throw const WebDavFailure(WebDavFailureKind.invalidCredentials);
    }
  }

  @override
  String toString() => 'WebDavCredentials(<redacted>)';
}

class WebDavSource {
  const WebDavSource({
    required this.id,
    required this.name,
    required this.rootUri,
    required this.isEnabled,
    this.credentialRef,
  });

  final String id;
  final String name;
  final Uri rootUri;
  final bool isEnabled;
  final String? credentialRef;
}

class WebDavSaveResult {
  const WebDavSaveResult({required this.source, this.cleanupPending = false});

  final WebDavSource source;
  final bool cleanupPending;
}

abstract interface class WebDavSourceRepository {
  Stream<List<WebDavSource>> watchSources();

  Future<WebDavCredentials> readCredentials(WebDavSource source);

  Future<WebDavSaveResult> save({
    String? id,
    required String name,
    required String address,
    required WebDavCredentials credentials,
    required bool isEnabled,
  });

  Future<void> setEnabled(String id, bool enabled);

  /// Returns true when unused credentials still need to be removed.
  Future<bool> remove(String id);

  Future<void> cleanupUnusedCredentials();
}

Uri parseWebDavAddress(String address) {
  try {
    final uri = Uri.parse(address.trim());
    if (!isWebDavUri(uri)) {
      throw const WebDavFailure(WebDavFailureKind.invalidAddress);
    }
    return webDavDirectoryUri(uri);
  } on FormatException {
    throw const WebDavFailure(WebDavFailureKind.invalidAddress);
  }
}

bool isWebDavUri(Uri uri) {
  if ((uri.scheme != 'https' && uri.scheme != 'http') ||
      !uri.hasAuthority ||
      uri.host.isEmpty ||
      uri.userInfo.isNotEmpty ||
      uri.hasQuery ||
      uri.hasFragment ||
      uri.port < 1 ||
      uri.port > 65535) {
    return false;
  }
  try {
    return uri.pathSegments.every(
      (segment) =>
          segment != '.' &&
          segment != '..' &&
          !segment.contains(RegExp(r'[/\\\x00-\x1f\x7f]')),
    );
  } on FormatException {
    return false;
  }
}

List<String> webDavPathSegments(Uri uri) =>
    uri.pathSegments.where((segment) => segment.isNotEmpty).toList();

Uri webDavDirectoryUri(Uri uri) =>
    uri.replace(pathSegments: [...webDavPathSegments(uri), '']);

bool sameWebDavOrigin(Uri first, Uri second) =>
    first.scheme == second.scheme &&
    first.host == second.host &&
    first.port == second.port;

bool isWithinWebDavRoot(Uri root, Uri target) {
  if (!isWebDavUri(target) || !sameWebDavOrigin(root, target)) return false;
  final rootSegments = webDavPathSegments(root);
  final targetSegments = webDavPathSegments(target);
  if (targetSegments.length < rootSegments.length) return false;
  for (var index = 0; index < rootSegments.length; index++) {
    if (rootSegments[index] != targetSegments[index]) return false;
  }
  return true;
}
