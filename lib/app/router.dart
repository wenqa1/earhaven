import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../features/home/presentation/home_page.dart';
import '../features/importing/presentation/audio_import_page.dart';
import '../features/library/presentation/library_page.dart';
import '../features/library/presentation/playlist_detail_page.dart';
import '../features/player/presentation/player_page.dart';
import '../features/settings/presentation/settings_page.dart';
import '../features/sources/presentation/webdav_sources_page.dart';
import 'shell/app_shell.dart';

final GlobalKey<NavigatorState> _rootNavigatorKey = GlobalKey<NavigatorState>(
  debugLabel: 'root',
);

final GoRouter appRouter = GoRouter(
  navigatorKey: _rootNavigatorKey,
  initialLocation: '/home',
  routes: [
    GoRoute(
      path: '/sources/webdav',
      parentNavigatorKey: _rootNavigatorKey,
      builder: (context, state) => const WebDavSourcesPage(),
    ),
    GoRoute(
      path: '/import/audio',
      parentNavigatorKey: _rootNavigatorKey,
      builder: (context, state) => const AudioImportPage(),
    ),
    StatefulShellRoute.indexedStack(
      builder: (context, state, shell) => AppShell(shell: shell),
      branches: [
        StatefulShellBranch(
          routes: [
            GoRoute(
              path: '/home',
              builder: (context, state) => const HomePage(),
            ),
          ],
        ),
        StatefulShellBranch(
          routes: [
            GoRoute(
              path: '/library',
              builder: (context, state) => const LibraryPage(),
              routes: [
                GoRoute(
                  path: 'playlists/:id',
                  parentNavigatorKey: _rootNavigatorKey,
                  builder: (context, state) =>
                      PlaylistDetailPage(id: state.pathParameters['id']!),
                ),
              ],
            ),
          ],
        ),
        StatefulShellBranch(
          routes: [
            GoRoute(
              path: '/settings',
              builder: (context, state) => const SettingsPage(),
            ),
          ],
        ),
      ],
    ),
    GoRoute(
      path: '/player',
      parentNavigatorKey: _rootNavigatorKey,
      builder: (context, state) => const PlayerPage(),
    ),
  ],
);
