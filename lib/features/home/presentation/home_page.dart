import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../app/local_playback_coordinator.dart';
import '../../../app/local_playback_navigation.dart';
import '../../library/application/library_providers.dart';
import '../../library/domain/audio_library.dart';
import '../../player/application/player_providers.dart';
import '../../settings/application/appearance_controller.dart';
import '../../settings/domain/appearance.dart';
import '../application/home_providers.dart';
import '../domain/home_library.dart';
import 'home_sections.dart';
import 'layouts/cards_home.dart';
import 'layouts/immersive_home.dart';
import 'layouts/list_home.dart';

class HomePage extends ConsumerWidget {
  const HomePage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final HomeLayout layout = ref.watch(
      appearanceProvider.select((AppearanceState state) => state.homeLayout),
    );
    final library = ref.watch(homeLibraryProvider);
    final controller = ref.watch(playerControllerProvider);
    final player = ref.watch(playerStateProvider).value ?? controller.state;
    void play(LibraryAudio track) =>
        unawaited(_playFromHome(context, ref, track, library.value));
    final featured = HomeFeaturedAudio(
      library: library,
      player: player,
      immersive: layout == HomeLayout.immersive,
      onPlay: play,
      onResume: () {
        if (!controller.state.playing) unawaited(controller.play());
        context.push('/player');
      },
    );
    final recent = HomeRecentAudio(
      library: library,
      onPlay: play,
      cards: layout == HomeLayout.cards,
      onRetry: () {
        ref.read(retryLibraryProvider)();
        ref.invalidate(homeLibraryProvider);
      },
    );

    return switch (layout) {
      HomeLayout.list => ListHome(featured: featured, recent: recent),
      HomeLayout.immersive => ImmersiveHome(featured: featured, recent: recent),
      HomeLayout.cards => CardsHome(featured: featured, recent: recent),
    };
  }
}

Future<void> _playFromHome(
  BuildContext context,
  WidgetRef ref,
  LibraryAudio selected,
  HomeLibrarySnapshot? library,
) async {
  final queue = <LibraryAudio>[];
  final seenTracks = <String>{};
  for (final track in library?.recent ?? const <LibraryAudio>[]) {
    if (seenTracks.add(track.id)) queue.add(track);
  }
  var index = queue.indexWhere(
    (track) => track.locationId == selected.locationId,
  );
  if (index < 0) {
    queue.removeWhere((track) => track.id == selected.id);
    queue.insert(0, selected);
    index = 0;
  }
  await playLocalAudioAndOpen(
    context: context,
    coordinator: ref.read(localPlaybackCoordinatorProvider),
    audio: queue,
    index: index,
  );
}
