import 'dart:typed_data';

enum SourceKind { local, webdav, smb, ftp, sftp, subsonic }

class SourceCapabilities {
  const SourceCapabilities({
    required this.rangeRead,
    required this.write,
    required this.folderCover,
  });

  final bool rangeRead;
  final bool write;
  final bool folderCover;
}

class MediaEntry {
  const MediaEntry({
    required this.name,
    required this.path,
    required this.isDirectory,
    this.size = 0,
    this.modifiedAt,
  });

  final String name;
  final String path;
  final bool isDirectory;
  final int size;
  final DateTime? modifiedAt;
}

class StreamHandle {
  const StreamHandle({required this.uri, this.headers = const <String, String>{}});

  final String uri;
  final Map<String, String> headers;
}

/// 协议适配器：上层只认这个接口，WebDAV / SMB / SFTP / FTP / Subsonic 各写一个实现。
abstract interface class MediaSourceAdapter {
  String get sourceId;

  SourceKind get kind;

  SourceCapabilities get capabilities;

  Future<void> connect();

  Future<List<MediaEntry>> list(String path);

  Future<StreamHandle> open(String path);

  Future<Uint8List?> readSmall(
    String path, {
    int maxBytes = 2 * 1024 * 1024,
  });

  Future<void> dispose();
}
