import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:earhaven/features/sources/data/webdav_client.dart';
import 'package:earhaven/features/sources/domain/webdav_source.dart';
import 'package:flutter_test/flutter_test.dart';

const _credentials = WebDavCredentials(
  username: 'test-reader',
  password: 'example-only-password',
);

Matcher _failure(WebDavFailureKind kind) => isA<WebDavFailure>()
    .having((error) => error.kind, 'kind', kind)
    .having(
      (error) => error.toString(),
      'redacted error',
      isNot(contains('password')),
    );

String _response(
  String href, {
  bool directory = true,
  String status = '200 OK',
}) =>
    '<d:response><d:href>$href</d:href><d:propstat><d:prop>'
    '<d:resourcetype>${directory ? '<d:collection/>' : ''}</d:resourcetype>'
    '<d:getcontentlength>42</d:getcontentlength>'
    '</d:prop><d:status>HTTP/1.1 $status</d:status></d:propstat></d:response>';

String _multistatus(Iterable<String> responses) =>
    '<?xml version="1.0" encoding="utf-8"?>'
    '<d:multistatus xmlns:d="DAV:">${responses.join()}</d:multistatus>';

Future<HttpServer> _server(Future<void> Function(HttpRequest) handler) async {
  final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
  server.listen((request) {
    // Timeouts deliberately close an active client before its handler responds.
    unawaited(handler(request).catchError((Object _) {}));
  });
  addTearDown(() => server.close(force: true));
  return server;
}

Uri _root(HttpServer server) => Uri(
  scheme: 'http',
  host: server.address.address,
  port: server.port,
  path: '/dav/',
);

void _xml(HttpRequest request, String body) {
  request.response.statusCode = 207;
  request.response.headers.contentType = ContentType(
    'application',
    'xml',
    charset: 'utf-8',
  );
  request.response.write(body);
}

void main() {
  test('Depth 0 authenticates and verifies the requested collection', () async {
    String? authorization;
    String? depth;
    String? method;
    final server = await _server((request) async {
      authorization = request.headers.value(HttpHeaders.authorizationHeader);
      depth = request.headers.value('Depth');
      method = request.method;
      await request.drain<void>();
      _xml(request, _multistatus([_response('/dav/')]));
      await request.response.close();
    });
    final client = WebDavClient(
      rootUri: _root(server),
      credentials: _credentials,
    );
    addTearDown(client.dispose);
    await client.testConnection();
    expect(method, 'PROPFIND');
    expect(depth, '0');
    expect(
      authorization,
      'Basic ${base64Encode(utf8.encode('test-reader:example-only-password'))}',
    );
  });

  test('lists direct children with Chinese and percent paths and browses a subdirectory', () async {
    final paths = <String>[];
    final depths = <String?>[];
    final server = await _server((request) async {
      paths.add(request.uri.toString());
      depths.add(request.headers.value('Depth'));
      await request.drain<void>();
      final path = request.uri.path;
      _xml(
        request,
        _multistatus([
          _response(path),
          if (path == '/dav/') ...[
            _response('/dav/%E9%9B%A8%E5%A3%B0%20%25/'),
            _response('/dav/music.mp3', directory: false),
            _response('/dav/unknown/', status: '404 Not Found'),
          ],
        ]),
      );
      await request.response.close();
    });
    final client = WebDavClient(
      rootUri: _root(server),
      credentials: _credentials,
    );
    addTearDown(client.dispose);
    final entries = await client.listDirectory();
    expect(entries.map((entry) => entry.name), ['雨声 %', 'music.mp3']);
    expect(entries.first.isDirectory, isTrue);
    expect(entries.last.size, 42);
    expect(await client.listDirectory(Uri.parse(entries.first.path)), isEmpty);
    expect(paths, ['/dav/', '/dav/%E9%9B%A8%E5%A3%B0%20%25/']);
    expect(depths, ['1', '1']);
  });

  test(
    'rejects external and escaped hrefs while preserving valid siblings',
    () async {
      final server = await _server((request) async {
        await request.drain<void>();
        _xml(
          request,
          _multistatus([
            _response('/dav/'),
            _response('/dav/safe/'),
            _response('https://example.invalid/dav/external/'),
            _response('//example.invalid/dav/external/'),
            _response('/outside/'),
            _response('../outside/'),
            _response('/dav/%2e%2e/private/'),
            _response('/dav/encoded%2Fslash/'),
            _response('/dav/encoded%5Cslash/'),
            _response('/dav/deep/child/'),
            _response('/dav/query/?access=example'),
            _response('/dav/fragment/#example'),
          ]),
        );
        await request.response.close();
      });
      final client = WebDavClient(
        rootUri: _root(server),
        credentials: _credentials,
      );
      addTearDown(client.dispose);
      expect((await client.listDirectory()).map((entry) => entry.name), [
        'safe',
      ]);
      await expectLater(
        client.listDirectory(Uri.parse('https://example.invalid/')),
        throwsA(_failure(WebDavFailureKind.invalidAddress)),
      );
      await expectLater(
        client.listDirectory(_root(server).resolve('../private/')),
        throwsA(_failure(WebDavFailureKind.invalidAddress)),
      );
    },
  );

  for (final status in [401, 403, 404]) {
    test('maps HTTP $status to a credential-free error', () async {
      final server = await _server((request) async {
        await request.drain<void>();
        request.response.statusCode = status;
        request.response.write('private details must never appear in errors');
        await request.response.close();
      });
      final client = WebDavClient(
        rootUri: _root(server),
        credentials: _credentials,
      );
      addTearDown(client.dispose);
      final kind = switch (status) {
        401 => WebDavFailureKind.authentication,
        403 => WebDavFailureKind.forbidden,
        _ => WebDavFailureKind.notFound,
      };
      await expectLater(client.testConnection(), throwsA(_failure(kind)));
    });
  }

  test(
    'does not send credentials or requests to redirect destinations',
    () async {
      var redirectedRequests = 0;
      final destination = await _server((request) async {
        redirectedRequests++;
        await request.response.close();
      });
      final server = await _server((request) async {
        await request.drain<void>();
        request.response.statusCode = 307;
        request.response.headers.set(
          HttpHeaders.locationHeader,
          _root(destination),
        );
        await request.response.close();
      });
      final client = WebDavClient(
        rootUri: _root(server),
        credentials: _credentials,
      );
      addTearDown(client.dispose);
      await expectLater(
        client.testConnection(),
        throwsA(_failure(WebDavFailureKind.redirected)),
      );
      expect(redirectedRequests, 0);
    },
  );

  test('times out a response that keeps trickling bytes', () async {
    final server = await _server((request) async {
      await request.drain<void>();
      request.response.statusCode = 207;
      for (var index = 0; index < 30; index++) {
        request.response.write(' ');
        await request.response.flush();
        await Future<void>.delayed(const Duration(milliseconds: 20));
      }
      await request.response.close();
    });
    final client = WebDavClient(
      rootUri: _root(server),
      credentials: _credentials,
      timeout: const Duration(milliseconds: 100),
    );
    addTearDown(client.dispose);
    await expectLater(
      client.testConnection(),
      throwsA(_failure(WebDavFailureKind.timeout)),
    );
  });

  test('bounds a chunked XML response', () async {
    final server = await _server((request) async {
      await request.drain<void>();
      request.response.statusCode = 207;
      request.response.write('a' * 1025);
      await request.response.close();
    });
    final client = WebDavClient(
      rootUri: _root(server),
      credentials: _credentials,
      maxResponseBytes: 1024,
    );
    addTearDown(client.dispose);
    await expectLater(
      client.testConnection(),
      throwsA(_failure(WebDavFailureKind.responseTooLarge)),
    );
  });

  test('rejects excessive XML nesting before building a document', () async {
    final server = await _server((request) async {
      await request.drain<void>();
      _xml(request, '${'<nested>' * 65}${'</nested>' * 65}');
      await request.response.close();
    });
    final client = WebDavClient(
      rootUri: _root(server),
      credentials: _credentials,
    );
    addTearDown(client.dispose);
    await expectLater(
      client.testConnection(),
      throwsA(_failure(WebDavFailureKind.responseTooLarge)),
    );
  });

  for (final body in [
    '<html>Authentication portal</html>',
    '<!DOCTYPE doc [<!ENTITY x "example">]><doc>&x;</doc>',
    _multistatus([_response('/dav/file.mp3', directory: false)]),
  ]) {
    test('rejects an invalid or non-collection XML response', () async {
      final server = await _server((request) async {
        await request.drain<void>();
        _xml(request, body);
        await request.response.close();
      });
      final client = WebDavClient(
        rootUri: _root(server),
        credentials: _credentials,
      );
      addTearDown(client.dispose);
      await expectLater(
        client.testConnection(),
        throwsA(_failure(WebDavFailureKind.invalidResponse)),
      );
    });
  }

  test(
    'normalizes directory addresses and rejects credential-bearing input',
    () {
      expect(
        parseWebDavAddress('https://example.invalid/雨声 %/').toString(),
        'https://example.invalid/%E9%9B%A8%E5%A3%B0%20%25/',
      );
      for (final address in [
        'ftp://example.invalid/dav/',
        'https://example-user:example-password@example.invalid/dav/',
        'https://example.invalid/dav/?token=example',
        'https://example.invalid/dav/#example',
        'https://example.invalid/dav/encoded%2fslash/',
      ]) {
        expect(
          () => parseWebDavAddress(address),
          throwsA(_failure(WebDavFailureKind.invalidAddress)),
        );
      }
    },
  );
}
