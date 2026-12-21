import 'package:flutter/material.dart';
import 'package:flutter_svg/flutter_svg.dart';

class VyronIcon extends StatelessWidget {
  final String svgData;
  final double size;
  final Color? color;

  const VyronIcon(
    this.svgData, {
    super.key,
    this.size = 22,
    this.color,
  });

  @override
  Widget build(BuildContext context) {
    final iconColor = color ?? IconTheme.of(context).color ?? Colors.white;
    return SvgPicture.string(
      svgData,
      width: size,
      height: size,
      colorFilter: ColorFilter.mode(iconColor, BlendMode.srcIn),
    );
  }
}

class VyronIcons {
  /// شعار ڤايرون الهندسي الجديد (نظيف، متوازن، مع نقطة تركيز مركزية)
  static const String vyronMark = '''
<svg viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">
  <path d="M5.5 7.5L16 25.5L26.5 7.5"/>
  <path d="M11.5 7.5L16 15.2L20.5 7.5"/>
  <circle cx="16" cy="7.5" r="1.4" fill="currentColor" stroke="none"/>
</svg>''';

  static const String home = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <path d="M3 10.5L12 3l9 7.5"/>
  <path d="M5.5 9.5V19a1.5 1.5 0 0 0 1.5 1.5h10a1.5 1.5 0 0 0 1.5-1.5V9.5"/>
</svg>''';

  static const String skills = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <path d="M13 2.5L4.5 13h6.5l-1 8.5L19.5 11H13l0-8.5z"/>
</svg>''';

  static const String settings = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <line x1="4" y1="7" x2="20" y2="7"/>
  <circle cx="9" cy="7" r="2.2" fill="currentColor"/>
  <line x1="4" y1="17" x2="20" y2="17"/>
  <circle cx="15" cy="17" r="2.2" fill="currentColor"/>
</svg>''';

  static const String mic = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
  <rect x="9" y="3" width="6" height="11" rx="3"/>
  <path d="M5.5 11.5a6.5 6.5 0 0 0 13 0"/>
  <line x1="12" y1="18" x2="12" y2="21.5"/>
</svg>''';

  static const String shield = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <path d="M12 3l7.5 3v5.5c0 4.7-3.2 8.2-7.5 9.5-4.3-1.3-7.5-4.8-7.5-9.5V6L12 3z"/>
  <path d="M9 12l2 2 4-4"/>
</svg>''';

  static const String layers = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <polygon points="12 3 21 8 12 13 3 8 12 3"/>
  <polyline points="3 12.5 12 17.5 21 12.5"/>
  <polyline points="3 17 12 22 21 17"/>
</svg>''';

  static const String accessibility = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <circle cx="12" cy="5.5" r="2"/>
  <path d="M4.5 9.5h15"/>
  <path d="M12 9.5v5"/>
  <path d="M9 20.5l3-6 3 6"/>
</svg>''';

  static const String sun = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <circle cx="12" cy="12" r="4"/>
  <path d="M12 2.5v2M12 19.5v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2.5 12h2M19.5 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/>
</svg>''';

  static const String moon = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <path d="M20 14.5A8.5 8.5 0 1 1 9.5 4a6.7 6.7 0 0 0 10.5 10.5z"/>
</svg>''';

  static const String power = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
  <path d="M12 3.5v7.5"/>
  <path d="M6.8 6.8a7.5 7.5 0 1 0 10.4 0"/>
</svg>''';

  static const String close = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
  <line x1="6" y1="6" x2="18" y2="18"/>
  <line x1="18" y1="6" x2="6" y2="18"/>
</svg>''';

  static const String check = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round">
  <polyline points="5 12.5 10 17.5 19.5 7.5"/>
</svg>''';

  static const String arrowLeft = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
  <line x1="19" y1="12" x2="5" y2="12"/>
  <polyline points="11 6 5 12 11 18"/>
</svg>''';

  static const String pulse = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
  <line x1="4" y1="12" x2="4" y2="12"/>
  <line x1="8" y1="8.5" x2="8" y2="15.5"/>
  <line x1="12" y1="5" x2="12" y2="19"/>
  <line x1="16" y1="8.5" x2="16" y2="15.5"/>
  <line x1="20" y1="11" x2="20" y2="13"/>
</svg>''';

  static const String spark = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9L12 3z"/>
  <path d="M19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16z"/>
</svg>''';

  static const String key = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <circle cx="8" cy="14" r="4"/>
  <path d="M11.2 11.2L20 3"/>
  <path d="M17 6l2.5 2.5"/>
  <path d="M14.5 8.5l2 2"/>
</svg>''';

  static const String plus = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
  <line x1="12" y1="5" x2="12" y2="19"/>
  <line x1="5" y1="12" x2="19" y2="12"/>
</svg>''';

  static const String trash = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <polyline points="4 7 20 7"/>
  <path d="M9 7V4.5h6V7"/>
  <path d="M6.5 7l1 13h9l1-13"/>
</svg>''';

  static const String history = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <circle cx="12" cy="12" r="8.5"/>
  <polyline points="12 7.5 12 12 15.5 14"/>
</svg>''';

  static const String eye = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
  <path d="M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z"/>
  <circle cx="12" cy="12" r="2.5"/>
</svg>''';

  static const String play = '''
<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
  <polygon points="7 5 19 12 7 19 7 5"/>
</svg>''';
}
