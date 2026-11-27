import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../settings/application/appearance_controller.dart';
import '../../settings/domain/appearance.dart';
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

    return switch (layout) {
      HomeLayout.list => const ListHome(),
      HomeLayout.immersive => const ImmersiveHome(),
      HomeLayout.cards => const CardsHome(),
    };
  }
}
