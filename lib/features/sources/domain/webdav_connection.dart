import 'media_source_adapter.dart';
import 'webdav_source.dart';

abstract interface class WebDavConnection {
  Future<void> testConnection();

  Future<List<MediaEntry>> listDirectory([Uri? directory]);

  void dispose();
}

typedef WebDavConnectionFactory = WebDavConnection Function(
  Uri rootUri,
  WebDavCredentials credentials,
);
