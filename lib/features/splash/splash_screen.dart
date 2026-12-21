import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../../core/bridge/vyron_bridge.dart';
import '../../core/theme/vyron_theme.dart';
import '../../core/widgets/vyron_glass.dart';
import '../../core/widgets/vyron_icons.dart';
import '../home/vyron_shell.dart';
import '../onboarding/onboarding_screen.dart';
import '../permissions/permissions_screen.dart';

class SplashScreen extends StatefulWidget {
  const SplashScreen({super.key});

  @override
  State<SplashScreen> createState() => _SplashScreenState();
}

class _SplashScreenState extends State<SplashScreen>
    with SingleTickerProviderStateMixin {
  late final AnimationController _controller;
  late final Animation<double> _scale;
  late final Animation<double> _opacity;

  @override
  void initState() {
    super.initState();
    _controller = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 950),
    );
    _scale = Tween<double>(begin: 0.82, end: 1.0).animate(
      CurvedAnimation(parent: _controller, curve: Curves.easeOutBack),
    );
    _opacity = Tween<double>(begin: 0.0, end: 1.0).animate(
      CurvedAnimation(parent: _controller, curve: Curves.easeOut),
    );
    _controller.forward();
    _boot();
  }

  Future<void> _boot() async {
    await Future.delayed(const Duration(milliseconds: 1700));
    if (!mounted) return;

    final prefs = await SharedPreferences.getInstance();
    final onboarded = prefs.getBool('vyron_onboarding_done') ?? false;

    Widget target = const OnboardingScreen();
    if (onboarded) {
      if (kIsWeb) {
        target = const VyronShell();
      } else {
        final perms = await VyronBridge.checkPermissions();
        target = perms.allGranted
            ? const VyronShell()
            : const PermissionsScreen();
      }
    }

    if (!mounted) return;
    Navigator.of(context).pushReplacement(
      PageRouteBuilder(
        transitionDuration: const Duration(milliseconds: 520),
        pageBuilder: (_, __, ___) => target,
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

    return Scaffold(
      body: VyronBackdrop(
        child: Center(
          child: FadeTransition(
            opacity: _opacity,
            child: ScaleTransition(
              scale: _scale,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Stack(
                    alignment: Alignment.center,
                    children: [
                      Container(
                        width: 158,
                        height: 158,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          gradient: RadialGradient(
                            colors: [
                              p.accent.withAlpha(p.isDark ? 75 : 52),
                              p.accent.withAlpha(0),
                            ],
                          ),
                        ),
                      ),
                      VyronGlass(
                        width: 112,
                        height: 112,
                        radius: 34,
                        blur: 30,
                        tintColor: p.accent,
                        alignment: Alignment.center,
                        child: VyronIcon(
                          VyronIcons.vyronMark,
                          size: 48,
                          color: p.accent,
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 26),
                  Text(
                    'ڤايرون',
                    style: Theme.of(context).textTheme.headlineMedium?.copyWith(
                          fontWeight: FontWeight.w800,
                          letterSpacing: 0.4,
                        ),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    'VYRON OS AGENT',
                    style: Theme.of(context).textTheme.labelMedium?.copyWith(
                          color: p.textMuted,
                          letterSpacing: 3.2,
                          fontWeight: FontWeight.w600,
                        ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
