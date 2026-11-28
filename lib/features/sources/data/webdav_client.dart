import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:isolate';
import 'dart:typed_data';

import 'package:xml/xml.dart';
import 'package:xml/xml_events.dart';

import '../domain/media_source_adapter.dart';
import '../domain/webdav_connection.dart';
import '../domain/webdav_source.dart';

class WebDavClient implements WebDavConnection {
  WebDavClient({
    required Uri rootUri,
    required WebDavCredentials credentials,
    this.timeout = const Duration(seconds: 12),
    this.maxResponseBytes = 2 * 1024 * 1024,
  }) : rootUri = parseWebDavAddress(rootUri.toString()),
       _credentials = credentials {
    credentials.validate();
  }

  final Uri rootUri;
  final WebDavCredentials _credentials;
  final Duration timeout;
  final int maxResponseBytes;
  final Set<HttpClient> _requests = {};
  bool _disposed = false;

  @override
  Future<void> testConnection() async {
    await _propfind(rootUri, depth: 0);
  }

  @override
  Future<List<MediaEntry>> listDirectory([Uri? directory]) async {
    final target = directory ?? rootUri;
    if (!isWithinWebDavRoot(rootUri, target)) {
      throw const WebDavFailure(WebDavFailureKind.invalidAddress);
    }
    return _propfind(webDavDirectoryUri(target), depth: 1);
  }

  Future<List<MediaEntry>> _propfind(Uri target, {required int depth}) async {
    if (_disposed) {
      throw const WebDavFailure(WebDavFailureKind.connection);
    }
    final client = HttpClient()
      ..connectionTimeout = timeout
      ..userAgent = 'EarHaven';
    _requests.add(client);
    try {
      return await _request(client, target, depth).timeout(timeout);
    } on TimeoutException {
      throw const WebDavFailure(WebDavFailureKind.timeout);
    } on HandshakeException {
      throw const WebDavFailure(WebDavFailureKind.certificate);
    } on SocketException {
      throw const WebDavFailure(WebDavFailureKind.connection);
    } on WebDavFailure {
      rethrow;
    } catch (_) {
      throw const WebDavFailure(WebDavFailureKind.invalidResponse);
    } finally {
      _requests.remove(client);
      client.close(force: true);
    }
  }

  Future<List<MediaEntry>> _request(
    HttpClient client,
    Uri target,
    int depth,
  ) async {
    final request = await client.openUrl('PROPFIND', target);
    // WebDAV can redirect a trailing slash or a login page. Requiring the final
    // configured URL prevents forwarding an Authorization header to any redirect.
    request.followRedirects = false;
    request.headers.set('Depth', depth.toString());
    request.headers.contentType = ContentType(
      'application',
      'xml',
      charset: 'utf-8',
    );
    if (_credentials.username.isNotEmpty) {
      final token = base64Encode(
        utf8.encode('${_credentials.username}:${_credentials.password}'),
      );
      request.headers.set(HttpHeaders.authorizationHeader, 'Basic $token');
    }
    request.write(
      '<?xml version="1.0" encoding="utf-8"?>'
      '<d:propfind xmlns:d="DAV:"><d:prop>'
      '<d:resourcetype/><d:getcontentlength/><d:getlastmodified/>'
      '</d:prop></d:propfind>',
    );
    final response = await request.close();
    final status = response.statusCode;
    if (status == 401) {
      throw const WebDavFailure(WebDavFailureKind.authentication);
    }
    if (status == 403) {
      throw const WebDavFailure(WebDavFailureKind.forbidden);
    }
    if (status == 404) {
      throw const WebDavFailure(WebDavFailureKind.notFound);
    }
    if (status >= 300 && status < 400) {
      throw const WebDavFailure(WebDavFailureKind.redirected);
    }
    if (status != 207) {
      throw const WebDavFailure(WebDavFailureKind.invalidResponse);
    }
    if (response.contentLength > maxResponseBytes) {
      throw const WebDavFailure(WebDavFailureKind.responseTooLarge);
    }
    final bytes = BytesBuilder(copy: false);
    await for (final chunk in response) {
      if (bytes.length + chunk.length > maxResponseBytes) {
        throw const WebDavFailure(WebDavFailureKind.responseTooLarge);
      }
      bytes.add(chunk);
    }
    final content = bytes.takeBytes();
    final root = rootUri;
    // Parsing shares the request's total deadline and runs away from the UI
    // isolate. The byte and element caps bound work if a request times out.
    return Isolate.run(() => _parseDirectory(content, root, target, depth));
  }

  @override
  void dispose() {
    _disposed = true;
    for (final request in _requests) {
      request.close(force: true);
    }
    _requests.clear();
  }
}

List<MediaEntry> _parseDirectory(
  Uint8List bytes,
  Uri root,
  Uri target,
  int depth,
) {
  final text = utf8.decode(bytes);
  if (text.contains(RegExp(r'<!DOCTYPE', caseSensitive: false))) {
    throw const WebDavFailure(WebDavFailureKind.invalidResponse);
  }
  var nesting = 0;
  var elements = 0;
  for (final event in parseEvents(text)) {
    if (event is XmlStartElementEvent) {
      elements++;
      if (!event.isSelfClosing) nesting++;
      if (elements > 10000 || nesting > 64) {
        throw const WebDavFailure(WebDavFailureKind.responseTooLarge);
      }
    } else if (event is XmlEndElementEvent) {
      nesting--;
    }
  }
  final document = XmlDocument.parse(text);
  final multistatus = document.rootElement;
  if (multistatus.localName != 'multistatus' ||
      multistatus.namespaceUri != 'DAV:') {
    throw const WebDavFailure(WebDavFailureKind.invalidResponse);
  }
  final entries = <String, MediaEntry>{};
  var foundDirectory = false;
  final targetSegments = webDavPathSegments(target);
  for (final response in multistatus.findElements(
    'response',
    namespaceUri: 'DAV:',
  )) {
    final href = response
        .getElement('href', namespaceUri: 'DAV:')
        ?.innerText
        .trim();
    if (href == null || href.isEmpty) continue;
    Uri uri;
    try {
      final reference = Uri.parse(href);
      // Reject credentials and reserved characters before resolving relative hrefs.
      if (reference.userInfo.isNotEmpty ||
          reference.hasQuery ||
          reference.hasFragment ||
          reference.pathSegments.any(
            (segment) =>
                segment == '..' ||
                segment == '.' ||
                segment.contains(RegExp(r'[/\\\x00-\x1f\x7f]')),
          )) {
        continue;
      }
      uri = target.resolveUri(reference);
    } on FormatException {
      continue;
    }
    if (!isWithinWebDavRoot(root, uri)) continue;
    final segments = webDavPathSegments(uri);
    final self =
        segments.length == targetSegments.length &&
        isWithinWebDavRoot(target, uri);
    final directChild =
        segments.length == targetSegments.length + 1 &&
        isWithinWebDavRoot(target, uri);
    if (!self && (depth == 0 || !directChild)) continue;
    final properties = <XmlElement>[];
    for (final propstat in response.findElements(
      'propstat',
      namespaceUri: 'DAV:',
    )) {
      final status = propstat
          .getElement('status', namespaceUri: 'DAV:')
          ?.innerText;
      if (status == null ||
          !RegExp(r'^HTTP/\S+\s+2\d\d(?:\s|$)').hasMatch(status.trim())) {
        continue;
      }
      final prop = propstat.getElement('prop', namespaceUri: 'DAV:');
      if (prop != null) properties.add(prop);
    }
    if (properties.isEmpty) continue;
    final isDirectory = properties.any(
      (prop) =>
          prop
              .getElement('resourcetype', namespaceUri: 'DAV:')
              ?.getElement('collection', namespaceUri: 'DAV:') !=
          null,
    );
    if (self) {
      foundDirectory = isDirectory;
      continue;
    }
    var size = 0;
    DateTime? modifiedAt;
    for (final prop in properties) {
      size =
          int.tryParse(
            prop
                    .getElement('getcontentlength', namespaceUri: 'DAV:')
                    ?.innerText ??
                '',
          ) ??
          size;
      final modified = prop
          .getElement('getlastmodified', namespaceUri: 'DAV:')
          ?.innerText;
      if (modified != null) {
        try {
          modifiedAt = HttpDate.parse(modified);
        } on HttpException {
          // Modification times are optional WebDAV metadata.
        }
      }
    }
    if (isDirectory) uri = webDavDirectoryUri(uri);
    entries[uri.toString()] = MediaEntry(
      name: segments.last,
      path: uri.toString(),
      isDirectory: isDirectory,
      size: size < 0 ? 0 : size,
      modifiedAt: modifiedAt,
    );
  }
  if (!foundDirectory) {
    throw const WebDavFailure(WebDavFailureKind.invalidResponse);
  }
  final result = entries.values.toList()
    ..sort((first, second) {
      if (first.isDirectory != second.isDirectory) {
        return first.isDirectory ? -1 : 1;
      }
      return first.name.toLowerCase().compareTo(second.name.toLowerCase());
    });
  return result;
}
