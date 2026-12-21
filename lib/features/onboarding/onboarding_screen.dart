import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import '../../core/theme/vyron_theme.dart';
import '../../core/widgets/vyron_glass.dart';
import '../../core/widgets/vyron_icons.dart';
import '../permissions/permissions_screen.dart';

class OnboardingScreen extends ConsumerStatefulWidget {
  const OnboardingScreen({super.key});

  @override
  ConsumerState<OnboardingScreen> createState() => _OnboardingScreenState();
}

class _OnboardingScreenState extends ConsumerState<OnboardingScreen> {
  final _controller = PageController(viewportFraction: 0.94);
  int _index = 0;

  final _slides = const [
    (
      icon: VyronIcons.vyronMark,
      badge: 'الجيل الجديد من التحكم',
      title: 'تحكّم بجوالك\nبصوتك فقط',
      desc:
          'ڤايرون يفهم الشاشة وينفّذ أوامرك لحظة كلامك؛ يفتح التطبيقات، يبحث، ويكتب بسلاسة طبيعية بدون لمس.',
    ),
    (
      icon: VyronIcons.layers,
      badge: 'حضور زجاجي غير مزعج',
      title: 'زر عائم خفي\nينسدل منه شريط ذكي',
      desc:
          'نقطة زجاجية صغيرة جداً تبقى هادئة على طرف شاشتك؛ وبلمسة واحدة يظهر شريط الأوامر العلوي ويختفي فور النقر خارجه.',
    ),
    (
      icon: VyronIcons.shield,
      badge: 'درع الأمان التفاعلي',
      title: 'يتوقف تلقائياً\nقبل القرارات الحساسة',
      desc:
          'لا يرسل رسالة ولا يحذف شيئاً قبل أخذ موافقتك المباشرة، لتبقى السيطرة الكاملة والخصوصية بيدك دائماً.',
    ),
  ];

  void _goNext() {
    if (_index < _slides.length - 1) {
      _controller.nextPage(
        duration: const Duration(milliseconds: 420),
        curve: Curves.easeOutCubic,
      );
    } else {
      _openPermissions();
    }
  }

  void _openPermissions() {
    Navigator.of(context).pushReplacement(
      PageRouteBuilder(
        transitionDuration: const Duration(milliseconds: 420),
        pageBuilder: (_, __, ___) => const PermissionsScreen(),
        transitionsBuilder: (_, anim, __, child) => FadeTransition(
          opacity: CurvedAnimation(parent: anim, curve: Curves.easeOut),
          child: child,
        ),
      ),
    );
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final mode = ref.watch(themeModeProvider);

    return Scaffold(
      body: VyronBackdrop(
        child: SafeArea(
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 14),
            child: Column(
              children: [
                // الشريط العلوي
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 22),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.spaceBetween,
                    children: [
                      Row(
                        children: [
                          VyronGlass(
                            radius: 14,
                            blur: 20,
                            elevated: false,
                            padding: const EdgeInsets.all(9),
                            child: VyronIcon(
                              VyronIcons.vyronMark,
                              size: 18,
                              color: p.accent,
                            ),
                          ),
                          const SizedBox(width: 10),
                          Text(
                            'ڤايرون',
                            style: Theme.of(context)
                                .textTheme
                                .titleMedium
                                ?.copyWith(fontWeight: FontWeight.w800),
                          ),
                        ],
                      ),
                      Row(
                        children: [
                          VyronGlassButton(
                            padding: const EdgeInsets.all(11),
                            onTap: () =>
                                ref.read(themeModeProvider.notifier).toggle(),
                            child: VyronIcon(
                              mode == ThemeMode.dark
                                  ? VyronIcons.sun
                                  : VyronIcons.moon,
                              size: 17,
                            ),
                          ),
                          const SizedBox(width: 8),
                          VyronGlassButton(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 16,
                              vertical: 10,
                            ),
                            onTap: _openPermissions,
                            child: const Text('تخطي'),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),

                const Spacer(),

                // بطاقات الشرح الزجاجية ذات الطبقات العميقة والتفاعل اللمسي
                SizedBox(
                  height: 430,
                  child: PageView.builder(
                    controller: _controller,
                    itemCount: _slides.length,
                    onPageChanged: (i) => setState(() => _index = i),
                    itemBuilder: (context, i) {
                      final slide = _slides[i];
                      final isCurrent = i == _index;

                      return AnimatedScale(
                        scale: isCurrent ? 1.0 : 0.93,
                        duration: const Duration(milliseconds: 340),
                        curve: Curves.easeOutCubic,
                        child: AnimatedOpacity(
                          opacity: isCurrent ? 1.0 : 0.65,
                          duration: const Duration(milliseconds: 300),
                          child: Padding(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 6,
                              vertical: 10,
                            ),
                            child: VyronGlass(
                              radius: 38,
                              blur: 32,
                              tactile: true,
                              padding: const EdgeInsets.symmetric(
                                horizontal: 28,
                                vertical: 30,
                              ),
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  // طبقة عدسة كريستالية مزدوجة للأيقونة
                                  Stack(
                                    alignment: Alignment.center,
                                    children: [
                                      Container(
                                        width: 112,
                                        height: 112,
                                        decoration: BoxDecoration(
                                          shape: BoxShape.circle,
                                          gradient: RadialGradient(
                                            colors: [
                                              p.accent.withAlpha(
                                                  p.isDark ? 65 : 42),
                                              p.accent.withAlpha(0),
                                            ],
                                          ),
                                        ),
                                      ),
                                      VyronGlass(
                                        width: 88,
                                        height: 88,
                                        radius: 28,
                                        blur: 22,
                                        elevated: false,
                                        tintColor: p.accent,
                                        child: Center(
                                          child: VyronIcon(
                                            slide.icon,
                                            size: 36,
                                            color: p.accent,
                                          ),
                                        ),
                                      ),
                                    ],
                                  ),
                                  const SizedBox(height: 22),
                                  VyronGlass(
                                    radius: 999,
                                    blur: 16,
                                    elevated: false,
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 15,
                                      vertical: 7,
                                    ),
                                    child: Text(
                                      slide.badge,
                                      style: Theme.of(context)
                                          .textTheme
                                          .labelMedium
                                          ?.copyWith(
                                            color: p.accent,
                                            fontWeight: FontWeight.w700,
                                          ),
                                    ),
                                  ),
                                  const SizedBox(height: 18),
                                  Text(
                                    slide.title,
                                    textAlign: TextAlign.center,
                                    style: Theme.of(context)
                                        .textTheme
                                        .headlineSmall
                                        ?.copyWith(
                                          fontWeight: FontWeight.w800,
                                          height: 1.35,
                                        ),
                                  ),
                                  const SizedBox(height: 14),
                                  Text(
                                    slide.desc,
                                    textAlign: TextAlign.center,
                                    style: Theme.of(context)
                                        .textTheme
                                        .bodyMedium
                                        ?.copyWith(
                                          color: p.textSecondary,
                                          height: 1.65,
                                        ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      );
                    },
                  ),
                ),

                const SizedBox(height: 18),

                // مؤشر الصفحات الزجاجي
                VyronGlass(
                  radius: 999,
                  blur: 18,
                  elevated: false,
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 8,
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: List.generate(_slides.length, (i) {
                      final active = i == _index;
                      return AnimatedContainer(
                        duration: const Duration(milliseconds: 300),
                        curve: Curves.easeOutCubic,
                        margin: const EdgeInsets.symmetric(horizontal: 4),
                        width: active ? 28 : 8,
                        height: 8,
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          gradient: active
                              ? LinearGradient(
                                  colors: [p.accentSoft, p.accent],
                                )
                              : null,
                          color: active ? null : p.textMuted.withAlpha(75),
                        ),
                      );
                    }),
                  ),
                ),

                const Spacer(),

                // زر المتابعة الزجاجي
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 22),
                  child: VyronGlassButton(
                    width: double.infinity,
                    primary: true,
                    padding: const EdgeInsets.symmetric(vertical: 17),
                    onTap: _goNext,
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        Text(_index == _slides.length - 1
                            ? 'الانتقال للصلاحيات'
                            : 'التالي'),
                        const SizedBox(width: 8),
                        const VyronIcon(VyronIcons.arrowLeft, size: 18),
                      ],
                    ),
                  ),
                ),
                const SizedBox(height: 8),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
