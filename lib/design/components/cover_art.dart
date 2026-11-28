import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../../app/theme/tokens.dart';

/// Locally drawn artwork for recordings that do not have a cover.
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

  static const _palettes = [
    (Color(0xFF50435E), Color(0xFFB36C6C), Color(0xFFF0C99E)),
    (Color(0xFF3B4365), Color(0xFF7688AB), Color(0xFFD2DAED)),
    (Color(0xFF294C55), Color(0xFF689186), Color(0xFFE0CC9D)),
    (Color(0xFF44384E), Color(0xFF896489), Color(0xFFF1C4C9)),
    (Color(0xFF5F443E), Color(0xFFA87552), Color(0xFFEDD7A6)),
    (Color(0xFF2C425A), Color(0xFF4E8394), Color(0xFFBBCED1)),
  ];

  @override
  Widget build(BuildContext context) {
    final variation = seed.codeUnits.fold<int>(
      0,
      (value, char) => ((value * 31) + char) & 0x7fffffff,
    );
    return ClipRRect(
      borderRadius: BorderRadius.circular(radius),
      child: CustomPaint(
        size: Size.square(size),
        painter: _SleevePainter(variation),
        child: SizedBox.square(
          dimension: size,
          child: icon == null
              ? null
              : Align(
                  alignment: const Alignment(-0.7, 0.72),
                  child: Icon(icon, size: size * 0.12, color: Colors.white70),
                ),
        ),
      ),
    );
  }
}

class _SleevePainter extends CustomPainter {
  const _SleevePainter(this.variation);
  final int variation;

  @override
  void paint(Canvas canvas, Size size) {
    final (ink, mid, light) =
        CoverArt._palettes[variation % CoverArt._palettes.length];
    final rect = Offset.zero & size;
    final paint = Paint()
      ..shader = LinearGradient(
        begin: Alignment.bottomLeft,
        end: Alignment.topRight,
        colors: [ink, mid, light],
      ).createShader(rect);
    canvas.drawRect(rect, paint);
    canvas.save();
    canvas.scale(size.width, size.height);
    final x = 0.24 + (variation ~/ 13 % 50) / 100;
    final y = 0.23 + (variation ~/ 19 % 25) / 100;
    paint
      ..shader = null
      ..color = light.withValues(alpha: 0.87);
    canvas.drawCircle(Offset(x, y), 0.12 + (variation % 10) / 100, paint);
    final phase = (variation % 63) / 10;
    for (var layer = 0; layer < 3; layer++) {
      final ridge = Path();
      for (var step = 0; step <= 48; step++) {
        final u = step / 48;
        final v =
            0.45 +
            layer * 0.16 +
            math.sin(u * 4.8 + phase + layer) * 0.12 +
            math.sin(u * 9.2 + phase) * 0.025;
        if (step == 0) {
          ridge.moveTo(u, v);
        } else {
          ridge.lineTo(u, v);
        }
      }
      ridge
        ..lineTo(1, 1)
        ..lineTo(0, 1)
        ..close();
      paint.color = Color.lerp(mid, ink, 0.35 + layer * 0.28)!;
      canvas.drawPath(ridge, paint);
    }
    canvas.restore();
  }

  @override
  bool shouldRepaint(_SleevePainter oldDelegate) =>
      oldDelegate.variation != variation;
}
