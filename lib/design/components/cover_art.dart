import 'package:flutter/material.dart';

import '../../app/theme/tokens.dart';

/// 占位封面：还没有真实图片时，用路径哈希生成一块稳定的低饱和色。
/// M2 接入真实封面后，这里会换成 Image + 缓存。
class CoverArt extends StatelessWidget {
  const CoverArt({
    this.seed = '',
    this.size = 48,
    this.radius = AppRadii.xs,
    this.icon,
    super.key,
  });

  final String seed;
  final double size;
  final double radius;
  final IconData? icon;

  static const List<Color> _palettes = <Color>[
    Color(0xFF241F3A),
    Color(0xFF1F2A2E),
    Color(0xFF2A2434),
    Color(0xFF2E2A22),
    Color(0xFF22303A),
    Color(0xFF2B2230),
  ];

  Color get _base => _palettes[seed.hashCode.abs() % _palettes.length];

  @override
  Widget build(BuildContext context) {
    final Color base = _base;
    final Color glow = Color.lerp(base, Colors.white, 0.22) ?? base;

    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        color: base,
        borderRadius: BorderRadius.circular(radius),
      ),
      clipBehavior: Clip.antiAlias,
      child: Stack(
        alignment: Alignment.center,
        children: [
          Positioned(
            right: -size * 0.18,
            bottom: -size * 0.22,
            child: Container(
              width: size * 0.72,
              height: size * 0.72,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: glow.withValues(alpha: 0.45),
              ),
            ),
          ),
          Icon(
            icon ?? Icons.graphic_eq,
            size: size * 0.34,
            color: Colors.white.withValues(alpha: 0.72),
          ),
        ],
      ),
    );
  }
}
