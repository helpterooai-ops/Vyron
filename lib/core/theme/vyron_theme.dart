import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:google_fonts/google_fonts.dart';

/// التحكم بالوضع الفاتح (افتراضي) والداكن في التطبيق بالكامل
class ThemeModeNotifier extends Notifier<ThemeMode> {
  @override
  ThemeMode build() => ThemeMode.light;

  void toggle() =>
      state = state == ThemeMode.dark ? ThemeMode.light : ThemeMode.dark;

  void setDark(bool isDark) =>
      state = isDark ? ThemeMode.dark : ThemeMode.light;
}

final themeModeProvider =
    NotifierProvider<ThemeModeNotifier, ThemeMode>(ThemeModeNotifier.new);

class VyronPalette {
  final bool isDark;
  const VyronPalette(this.isDark);

  static VyronPalette of(BuildContext context) =>
      VyronPalette(Theme.of(context).brightness == Brightness.dark);

  // الخلفية الأساسية (ثلجي لؤلؤي في الفاتح / أردوازي زجاجي في الداكن)
  Color get scaffoldBg =>
      isDark ? const Color(0xFF0C1220) : const Color(0xFFEEF3F9);

  // اللون المميز الزجاجي (أزرق جليدي أنيق)
  Color get accent =>
      isDark ? const Color(0xFF60A5FA) : const Color(0xFF2563EB);
  Color get accentSoft =>
      isDark ? const Color(0xFF93C5FD) : const Color(0xFF3B82F6);

  // النصوص
  Color get textPrimary =>
      isDark ? const Color(0xFFF8FAFC) : const Color(0xFF0F172A);
  Color get textSecondary =>
      isDark ? const Color(0xFFCBD5E1) : const Color(0xFF475569);
  Color get textMuted =>
      isDark ? const Color(0xFF94A3B8) : const Color(0xFF64748B);

  // طبقات الزجاج السائل الأساسية
  Color get glassTop => isDark
      ? const Color(0xFFFFFFFF).withAlpha(42)
      : const Color(0xFFFFFFFF).withAlpha(195);
  Color get glassBottom => isDark
      ? const Color(0xFFFFFFFF).withAlpha(14)
      : const Color(0xFFFFFFFF).withAlpha(95);

  // طبقة الكبسولة الزجاجية النشطة (للشريط السفلي والعناصر المفعّلة)
  Color get glassActiveTop => isDark
      ? const Color(0xFFFFFFFF).withAlpha(84)
      : const Color(0xFFFFFFFF).withAlpha(242);
  Color get glassActiveBottom => isDark
      ? const Color(0xFF93C5FD).withAlpha(42)
      : const Color(0xFFE0ECFF).withAlpha(175);

  // حواف انعكاس الزجاج (Specular Rim)
  Color get borderHighlight => isDark
      ? const Color(0xFFFFFFFF).withAlpha(125)
      : const Color(0xFFFFFFFF).withAlpha(252);
  Color get borderSubtle => isDark
      ? const Color(0xFFFFFFFF).withAlpha(28)
      : const Color(0xFF0F172A).withAlpha(20);

  // لمعان نقطة اللمس التفاعلية
  Color get touchSheen => isDark
      ? const Color(0xFFFFFFFF).withAlpha(100)
      : const Color(0xFFFFFFFF).withAlpha(220);

  // الظل المحيطي الناعم
  Color get shadow => isDark
      ? const Color(0xFF000000).withAlpha(120)
      : const Color(0xFF1E3A5F).withAlpha(24);
}

class VyronTheme {
  static ThemeData dark() => _build(Brightness.dark);
  static ThemeData light() => _build(Brightness.light);

  static ThemeData _build(Brightness brightness) {
    final isDark = brightness == Brightness.dark;
    final palette = VyronPalette(isDark);
    final base = isDark
        ? ThemeData.dark(useMaterial3: true)
        : ThemeData.light(useMaterial3: true);

    return base.copyWith(
      brightness: brightness,
      scaffoldBackgroundColor: palette.scaffoldBg,
      colorScheme: ColorScheme(
        brightness: brightness,
        primary: palette.accent,
        onPrimary: Colors.white,
        secondary: palette.accentSoft,
        onSecondary: palette.scaffoldBg,
        error: isDark ? const Color(0xFFFF7B7B) : const Color(0xFFDC2626),
        onError: Colors.white,
        surface: palette.scaffoldBg,
        onSurface: palette.textPrimary,
      ),
      textTheme: GoogleFonts.ibmPlexSansArabicTextTheme(base.textTheme).apply(
        bodyColor: palette.textPrimary,
        displayColor: palette.textPrimary,
      ),
      splashFactory: NoSplash.splashFactory,
      highlightColor: Colors.transparent,
    );
  }
}
