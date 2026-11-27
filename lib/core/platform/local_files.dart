import 'package:flutter/services.dart';

import '../errors/app_exception.dart';

class LocalFileEntry {
  const LocalFileEntry({
    required this.name,
    required this.uri,
    required this.isDirectory,
    this.size = 0,
  });

  final String name;
  final String uri;
  final bool isDirectory;
  final int size;
}

/// 本地文件访问。
/// Android 走 SAF（或用户显式授权的全盘模式）；iOS 只能走文档选择器 + bookmark。
abstract interface class LocalFiles {
  Future<bool> ensurePermission();

  Future<String?> pickDirectory();

  Future<List<LocalFileEntry>> list(String directoryUri);
}

class MethodChannelLocalFiles implements LocalFiles {
  const MethodChannelLocalFiles();

  static const MethodChannel _channel = MethodChannel(
    'com.pcxx.earhaven/local_files',
  );

  @override
  Future<bool> ensurePermission() async {
    try {
      return await _channel.invokeMethod<bool>('ensurePermission') ?? false;
    } on MissingPluginException {
      throw const PermissionDenied(detail: '本地文件通道尚未接入');
    } on PlatformException catch (error) {
      throw PermissionDenied(detail: error.message);
    }
  }

  @override
  Future<String?> pickDirectory() async {
    try {
      return await _channel.invokeMethod<String>('pickDirectory');
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  @override
  Future<List<LocalFileEntry>> list(String directoryUri) async {
    try {
      final List<Object?>? raw = await _channel.invokeListMethod<Object?>(
        'list',
        <String, Object?>{'uri': directoryUri},
      );
      if (raw == null) {
        return const <LocalFileEntry>[];
      }
      return raw
          .whereType<Map<Object?, Object?>>()
          .map((Map<Object?, Object?> item) {
            return LocalFileEntry(
              name: item['name'] as String? ?? '',
              uri: item['uri'] as String? ?? '',
              isDirectory: item['isDirectory'] as bool? ?? false,
              size: (item['size'] as num?)?.toInt() ?? 0,
            );
          })
          .toList(growable: false);
    } on MissingPluginException {
      return const <LocalFileEntry>[];
    } on PlatformException catch (error) {
      throw UnknownFailure(code: error.code, detail: error.message);
    }
  }
}
