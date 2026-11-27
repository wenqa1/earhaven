/// 类型化错误：页面只认类型，不解析字符串。
/// 每个错误都带一句人话，UI 直接展示 `userMessage`。
sealed class AppException implements Exception {
  const AppException({this.detail});

  final String? detail;

  String get code;

  String get userMessage;

  @override
  String toString() => '$runtimeType($code)${detail == null ? '' : ': $detail'}';
}

final class AuthFailed extends AppException {
  const AuthFailed({super.detail});

  @override
  String get code => 'auth_failed';

  @override
  String get userMessage => '账号或密码不对，再试一次。';
}

final class NetworkUnreachable extends AppException {
  const NetworkUnreachable({super.detail});

  @override
  String get code => 'network_unreachable';

  @override
  String get userMessage => '连不上 NAS。确认手机和它连的是同一个 Wi-Fi，或者地址没有变。';
}

final class PermissionDenied extends AppException {
  const PermissionDenied({super.detail});

  @override
  String get code => 'permission_denied';

  @override
  String get userMessage => '这个文件夹没有给当前账号权限，去飞牛里把读取权限打开。';
}

final class CertificateRejected extends AppException {
  const CertificateRejected({super.detail});

  @override
  String get code => 'certificate_rejected';

  @override
  String get userMessage =>
      'NAS 的证书不被信任。可以在源设置里打开"忽略证书校验"，只对自己的 NAS 使用。';
}

final class NotFound extends AppException {
  const NotFound({super.detail});

  @override
  String get code => 'not_found';

  @override
  String get userMessage => '找不到这个文件，可能被移动或删除了。';
}

final class UnsupportedFormat extends AppException {
  const UnsupportedFormat({super.detail});

  @override
  String get code => 'unsupported_format';

  @override
  String get userMessage => '这个格式暂时不支持，换一个文件试试。';
}

final class UnknownFailure extends AppException {
  const UnknownFailure({required this.code, super.detail});

  @override
  final String code;

  @override
  String get userMessage => '出了点问题，稍后再试一次。';
}
