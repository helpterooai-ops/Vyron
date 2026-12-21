import 'dart:math' as math;
import 'dart:ui';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../theme/vyron_theme.dart';

/// خلفية ضوئية ناعمة ومتحركة ببطء لإبراز انكسار الزجاج السائل الحقيقي
class VyronBackdrop extends StatefulWidget {
  final Widget child;
  const VyronBackdrop({super.key, required this.child});

  @override
  State<VyronBackdrop> createState() => _VyronBackdropState();
}

class _VyronBackdropState extends State<VyronBackdrop>
    with SingleTickerProviderStateMixin {
  late final AnimationController _controller;

  @override
  void initState() {
    super.initState();
    _controller = AnimationController(
      vsync: this,
      duration: const Duration(seconds: 16),
    )..repeat(reverse: true);
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final isDark = p.isDark;

    return Container(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topRight,
          end: Alignment.bottomLeft,
          colors: isDark
              ? const [Color(0xFF0B1120), Color(0xFF10192D), Color(0xFF090E1A)]
              : const [Color(0xFFF6F9FE), Color(0xFFE7EFFA), Color(0xFFF1F5FB)],
        ),
      ),
      child: Stack(
        fit: StackFit.expand,
        children: [
          AnimatedBuilder(
            animation: _controller,
            builder: (context, _) {
              final t = _controller.value;
              final driftX = math.sin(t * math.pi) * 26;
              final driftY = math.cos(t * math.pi) * 22;

              return Stack(
                fit: StackFit.expand,
                children: [
                  Positioned(
                    top: -110 + driftY,
                    right: -85 + driftX,
                    child: _AmbientOrb(
                      size: 360,
                      color: isDark
                          ? const Color(0xFF3B82F6).withAlpha(64)
                          : const Color(0xFF60A5FA).withAlpha(95),
                    ),
                  ),
                  Positioned(
                    bottom: -120 - driftY,
                    left: -95 - driftX,
                    child: _AmbientOrb(
                      size: 390,
                      color: isDark
                          ? const Color(0xFF818CF8).withAlpha(46)
                          : const Color(0xFFA5B4FC).withAlpha(88),
                    ),
                  ),
                  Positioned(
                    top: 230 - driftX * 0.6,
                    left: 30 + driftY * 0.8,
                    child: _AmbientOrb(
                      size: 270,
                      color: isDark
                          ? const Color(0xFF38BDF8).withAlpha(32)
                          : const Color(0xFFFFFFFF).withAlpha(235),
                    ),
                  ),
                ],
              );
            },
          ),
          widget.child,
        ],
      ),
    );
  }
}

class _AmbientOrb extends StatelessWidget {
  final double size;
  final Color color;
  const _AmbientOrb({required this.size, required this.color});

  @override
  Widget build(BuildContext context) {
    return IgnorePointer(
      child: Container(
        width: size,
        height: size,
        decoration: BoxDecoration(
          shape: BoxShape.circle,
          gradient: RadialGradient(
            colors: [color, color.withAlpha(0)],
            stops: const [0.0, 0.72],
          ),
        ),
      ),
    );
  }
}

/// ويدجت الزجاج السائل الأساسي مع دعم التأثيرات اللمسية الواقعية وملء العرض بالكامل
class VyronGlass extends StatefulWidget {
  final Widget child;
  final double radius;
  final double blur;
  final EdgeInsetsGeometry? padding;
  final EdgeInsetsGeometry? margin;
  final double? width;
  final double? height;
  final AlignmentGeometry? alignment;
  final bool elevated;
  final VoidCallback? onTap;
  final bool tactile;
  final Color? tintColor;

  const VyronGlass({
    super.key,
    required this.child,
    this.radius = 28,
    this.blur = 28,
    this.padding,
    this.margin,
    this.width,
    this.height,
    this.alignment,
    this.elevated = true,
    this.onTap,
    this.tactile = false,
    this.tintColor,
  });

  @override
  State<VyronGlass> createState() => _VyronGlassState();
}

class _VyronGlassState extends State<VyronGlass> {
  bool _pressed = false;
  Offset? _touchLocal;

  bool get _isInteractive => widget.onTap != null || widget.tactile;

  void _handleDown(TapDownDetails details) {
    if (!_isInteractive) return;
    HapticFeedback.selectionClick();
    setState(() {
      _pressed = true;
      _touchLocal = details.localPosition;
    });
  }

  void _handleUp() {
    if (!_pressed) return;
    setState(() => _pressed = false);
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final borderRadius = BorderRadius.circular(widget.radius);

    final topColor = widget.tintColor != null
        ? Color.alphaBlend(
            widget.tintColor!.withAlpha(p.isDark ? 65 : 44),
            p.glassTop,
          )
        : p.glassTop;
    final bottomColor = widget.tintColor != null
        ? Color.alphaBlend(
            widget.tintColor!.withAlpha(p.isDark ? 34 : 22),
            p.glassBottom,
          )
        : p.glassBottom;

    final Widget glassBody = Container(
      width: widget.width,
      height: widget.height,
      margin: widget.margin,
      decoration: BoxDecoration(
        borderRadius: borderRadius,
        boxShadow: widget.elevated
            ? [
                BoxShadow(
                  color: p.shadow,
                  blurRadius: _pressed ? 18 : 30,
                  offset: Offset(0, _pressed ? 6 : 14),
                  spreadRadius: -6,
                ),
              ]
            : null,
      ),
      child: ClipRRect(
        borderRadius: borderRadius,
        child: BackdropFilter(
          filter: ImageFilter.blur(sigmaX: widget.blur, sigmaY: widget.blur),
          child: CustomPaint(
            foregroundPainter: _SpecularBorderPainter(
              radius: widget.radius,
              highlight: p.borderHighlight,
              subtle: p.borderSubtle,
              boosted: _pressed,
            ),
            child: Stack(
              fit: StackFit.passthrough,
              children: [
                Container(
                  width: widget.width,
                  height: widget.height,
                  alignment: widget.alignment,
                  padding: widget.padding,
                  decoration: BoxDecoration(
                    borderRadius: borderRadius,
                    gradient: LinearGradient(
                      begin: Alignment.topLeft,
                      end: Alignment.bottomRight,
                      colors: [
                        topColor,
                        bottomColor,
                        topColor.withAlpha(p.isDark ? 24 : 145),
                      ],
                      stops: const [0.0, 0.56, 1.0],
                    ),
                  ),
                  child: widget.child,
                ),
                if (_isInteractive && _touchLocal != null)
                  Positioned.fill(
                    child: IgnorePointer(
                      child: AnimatedOpacity(
                        duration: const Duration(milliseconds: 220),
                        opacity: _pressed ? 1.0 : 0.0,
                        child: CustomPaint(
                          painter: _LiquidTouchSheenPainter(
                            center: _touchLocal!,
                            color: p.touchSheen,
                          ),
                        ),
                      ),
                    ),
                  ),
              ],
            ),
          ),
        ),
      ),
    );

    if (!_isInteractive) return glassBody;

    return GestureDetector(
      behavior: HitTestBehavior.translucent,
      onTapDown: _handleDown,
      onTapUp: (_) => _handleUp(),
      onTapCancel: _handleUp,
      onTap: widget.onTap,
      child: AnimatedScale(
        scale: _pressed ? 0.972 : 1.0,
        duration: const Duration(milliseconds: 160),
        curve: Curves.easeOutBack,
        child: glassBody,
      ),
    );
  }
}

/// كبسولة زجاجية كريستالية منزلقة للعناصر النشطة
class VyronGlassActivePill extends StatelessWidget {
  final double radius;
  const VyronGlassActivePill({super.key, this.radius = 999});

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final borderRadius = BorderRadius.circular(radius);

    return Container(
      decoration: BoxDecoration(
        borderRadius: borderRadius,
        boxShadow: [
          BoxShadow(
            color: p.isDark
                ? Colors.black.withAlpha(90)
                : p.accent.withAlpha(28),
            blurRadius: 16,
            offset: const Offset(0, 5),
            spreadRadius: -3,
          ),
        ],
      ),
      child: ClipRRect(
        borderRadius: borderRadius,
        child: BackdropFilter(
          filter: ImageFilter.blur(sigmaX: 18, sigmaY: 18),
          child: CustomPaint(
            foregroundPainter: _SpecularBorderPainter(
              radius: radius,
              highlight: p.borderHighlight,
              subtle: p.accent.withAlpha(p.isDark ? 70 : 48),
              boosted: true,
            ),
            child: Container(
              decoration: BoxDecoration(
                borderRadius: borderRadius,
                gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [
                    p.glassActiveTop,
                    p.glassActiveBottom,
                  ],
                ),
              ),
              child: Align(
                alignment: Alignment.topCenter,
                child: Container(
                  height: 16,
                  margin: const EdgeInsets.symmetric(horizontal: 10, vertical: 2),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [
                        Colors.white.withAlpha(p.isDark ? 95 : 220),
                        Colors.white.withAlpha(0),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _SpecularBorderPainter extends CustomPainter {
  final double radius;
  final Color highlight;
  final Color subtle;
  final bool boosted;

  _SpecularBorderPainter({
    required this.radius,
    required this.highlight,
    required this.subtle,
    this.boosted = false,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;
    final rrect = RRect.fromRectAndRadius(
      rect.deflate(0.65),
      Radius.circular(math.min(radius, size.shortestSide / 2)),
    );

    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = boosted ? 1.45 : 1.15
      ..shader = LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [
          highlight,
          subtle,
          subtle,
          highlight.withAlpha(boosted ? 200 : 120),
        ],
        stops: const [0.0, 0.34, 0.72, 1.0],
      ).createShader(rect);

    canvas.drawRRect(rrect, paint);
  }

  @override
  bool shouldRepaint(covariant _SpecularBorderPainter oldDelegate) =>
      oldDelegate.radius != radius ||
      oldDelegate.highlight != highlight ||
      oldDelegate.subtle != subtle ||
      oldDelegate.boosted != boosted;
}

class _LiquidTouchSheenPainter extends CustomPainter {
  final Offset center;
  final Color color;

  _LiquidTouchSheenPainter({required this.center, required this.color});

  @override
  void paint(Canvas canvas, Size size) {
    final radius = math.max(size.width, size.height) * 0.65;
    final rect = Rect.fromCircle(center: center, radius: radius);
    final paint = Paint()
      ..shader = RadialGradient(
        colors: [
          color,
          color.withAlpha((color.a * 255 * 0.35).round()),
          color.withAlpha(0),
        ],
        stops: const [0.0, 0.42, 1.0],
      ).createShader(rect);

    canvas.drawCircle(center, radius, paint);
  }

  @override
  bool shouldRepaint(covariant _LiquidTouchSheenPainter oldDelegate) =>
      oldDelegate.center != center || oldDelegate.color != color;
}

/// زر زجاجي سائل بتأثير لمسي مرن وتوسيط مضبوط
class VyronGlassButton extends StatefulWidget {
  final Widget child;
  final VoidCallback? onTap;
  final bool primary;
  final double radius;
  final EdgeInsetsGeometry padding;
  final double? width;

  const VyronGlassButton({
    super.key,
    required this.child,
    this.onTap,
    this.primary = false,
    this.radius = 999,
    this.padding = const EdgeInsets.symmetric(horizontal: 22, vertical: 14),
    this.width,
  });

  @override
  State<VyronGlassButton> createState() => _VyronGlassButtonState();
}

class _VyronGlassButtonState extends State<VyronGlassButton> {
  bool _pressed = false;
  Offset? _touchLocal;

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final enabled = widget.onTap != null;
    final borderRadius = BorderRadius.circular(widget.radius);

    final Widget inner = widget.primary
        ? Container(
            width: widget.width,
            decoration: BoxDecoration(
              borderRadius: borderRadius,
              boxShadow: [
                BoxShadow(
                  color: p.accent.withAlpha(p.isDark ? 80 : 62),
                  blurRadius: _pressed ? 14 : 26,
                  offset: Offset(0, _pressed ? 4 : 10),
                  spreadRadius: -4,
                ),
              ],
            ),
            child: ClipRRect(
              borderRadius: borderRadius,
              child: BackdropFilter(
                filter: ImageFilter.blur(sigmaX: 20, sigmaY: 20),
                child: CustomPaint(
                  foregroundPainter: _SpecularBorderPainter(
                    radius: widget.radius,
                    highlight: Colors.white.withAlpha(215),
                    subtle: Colors.white.withAlpha(55),
                    boosted: _pressed,
                  ),
                  child: Stack(
                    fit: StackFit.passthrough,
                    children: [
                      Container(
                        width: widget.width,
                        padding: widget.padding,
                        alignment: Alignment.center,
                        decoration: BoxDecoration(
                          borderRadius: borderRadius,
                          gradient: LinearGradient(
                            begin: Alignment.topLeft,
                            end: Alignment.bottomRight,
                            colors: [
                              p.accentSoft.withAlpha(235),
                              p.accent.withAlpha(225),
                            ],
                          ),
                        ),
                        child: DefaultTextStyle(
                          style:
                              Theme.of(context).textTheme.titleSmall!.copyWith(
                                    color: Colors.white,
                                    fontWeight: FontWeight.w700,
                                  ),
                          child: IconTheme(
                            data: const IconThemeData(
                              color: Colors.white,
                              size: 20,
                            ),
                            child: widget.child,
                          ),
                        ),
                      ),
                      if (_touchLocal != null)
                        Positioned.fill(
                          child: IgnorePointer(
                            child: AnimatedOpacity(
                              duration: const Duration(milliseconds: 200),
                              opacity: _pressed ? 1.0 : 0.0,
                              child: CustomPaint(
                                painter: _LiquidTouchSheenPainter(
                                  center: _touchLocal!,
                                  color: Colors.white.withAlpha(140),
                                ),
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
              ),
            ),
          )
        : VyronGlass(
            width: widget.width,
            alignment: Alignment.center,
            radius: widget.radius,
            blur: 24,
            elevated: false,
            padding: widget.padding,
            child: DefaultTextStyle(
              style: Theme.of(context).textTheme.titleSmall!.copyWith(
                    color: p.textPrimary,
                    fontWeight: FontWeight.w600,
                  ),
              child: IconTheme(
                data: IconThemeData(color: p.textPrimary, size: 20),
                child: widget.child,
              ),
            ),
          );

    return GestureDetector(
      onTapDown: !enabled
          ? null
          : (d) {
              HapticFeedback.lightImpact();
              setState(() {
                _pressed = true;
                _touchLocal = d.localPosition;
              });
            },
      onTapUp: !enabled ? null : (_) => setState(() => _pressed = false),
      onTapCancel: () => setState(() => _pressed = false),
      onTap: widget.onTap,
      child: AnimatedScale(
        scale: _pressed ? 0.955 : 1.0,
        duration: const Duration(milliseconds: 150),
        curve: Curves.easeOutBack,
        child: Opacity(
          opacity: enabled ? 1.0 : 0.45,
          child: inner,
        ),
      ),
    );
  }
}

/// مفتاح تبديل زجاجي سائل
class VyronGlassSwitch extends StatelessWidget {
  final bool value;
  final ValueChanged<bool> onChanged;

  const VyronGlassSwitch({
    super.key,
    required this.value,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);

    return GestureDetector(
      onTap: () {
        HapticFeedback.selectionClick();
        onChanged(!value);
      },
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 260),
        curve: Curves.easeOutCubic,
        width: 54,
        height: 32,
        padding: const EdgeInsets.all(3),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(999),
          gradient: LinearGradient(
            colors: value
                ? [p.accentSoft.withAlpha(210), p.accent.withAlpha(220)]
                : [p.glassTop, p.glassBottom],
          ),
          border: Border.all(
            color: value ? Colors.white.withAlpha(170) : p.borderHighlight,
            width: 1,
          ),
          boxShadow: [
            BoxShadow(
              color: value ? p.accent.withAlpha(55) : p.shadow,
              blurRadius: 12,
              offset: const Offset(0, 3),
            ),
          ],
        ),
        child: AnimatedAlign(
          duration: const Duration(milliseconds: 260),
          curve: Curves.easeOutBack,
          alignment: value
              ? AlignmentDirectional.centerEnd
              : AlignmentDirectional.centerStart,
          child: Container(
            width: 24,
            height: 24,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              color: Colors.white.withAlpha(245),
              boxShadow: [
                BoxShadow(
                  color: Colors.black.withAlpha(35),
                  blurRadius: 6,
                  offset: const Offset(0, 2),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
