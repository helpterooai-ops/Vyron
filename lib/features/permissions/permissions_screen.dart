import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../../core/bridge/vyron_bridge.dart';
import '../../core/theme/vyron_theme.dart';
import '../../core/widgets/vyron_glass.dart';
import '../../core/widgets/vyron_icons.dart';
import '../home/vyron_shell.dart';

class PermissionsScreen extends StatefulWidget {
  const PermissionsScreen({super.key});

  @override
  State<PermissionsScreen> createState() => _PermissionsScreenState();
}

class _PermissionsScreenState extends State<PermissionsScreen>
    with WidgetsBindingObserver {
  bool _accessibility = false;
  bool _overlay = false;
  bool _mic = false;

  bool get _allGranted => _accessibility && _overlay && _mic;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refreshPermissions();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshPermissions();
    }
  }

  Future<void> _refreshPermissions() async {
    if (kIsWeb) return;
    final status = await VyronBridge.checkPermissions();
    if (!mounted) return;
    setState(() {
      _accessibility = status.accessibility;
      _overlay = status.overlay;
      _mic = status.microphone;
    });
  }

  Future<void> _handleAccessibility() async {
    if (kIsWeb) {
      setState(() => _accessibility = !_accessibility);
      return;
    }
    await VyronBridge.openAccessibilitySettings();
  }

  Future<void> _handleOverlay() async {
    if (kIsWeb) {
      setState(() => _overlay = !_overlay);
      return;
    }
    await VyronBridge.openOverlaySettings();
  }

  Future<void> _handleMic() async {
    if (kIsWeb) {
      setState(() => _mic = !_mic);
      return;
    }
    final ok = await VyronBridge.requestMicrophone();
    if (!mounted) return;
    setState(() => _mic = ok);
    await _refreshPermissions();
  }

  Future<void> _enterApp() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool('vyron_onboarding_done', true);
    if (!mounted) return;
    Navigator.of(context).pushReplacement(
      PageRouteBuilder(
        transitionDuration: const Duration(milliseconds: 420),
        pageBuilder: (_, _, _) => const VyronShell(),
        transitionsBuilder: (_, anim, _, child) => FadeTransition(
          opacity: CurvedAnimation(parent: anim, curve: Curves.easeOut),
          child: child,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);

    return Scaffold(
      body: VyronBackdrop(
        child: SafeArea(
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 18),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const SizedBox(height: 8),
                VyronGlass(
                  radius: 20,
                  blur: 22,
                  elevated: false,
                  tintColor: p.accent,
                  padding: const EdgeInsets.all(14),
                  child: VyronIcon(
                    VyronIcons.vyronMark,
                    size: 26,
                    color: p.accent,
                  ),
                ),
                const SizedBox(height: 20),
                Text(
                  'تفعيل صلاحيات ڤايرون',
                  style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                        fontWeight: FontWeight.w800,
                      ),
                ),
                const SizedBox(height: 8),
                Text(
                  'امنح الصلاحيات الثلاث التالية ليتمكن ڤايرون من فهم الشاشة وتنفيذ أوامرك الصوتية فوق جميع التطبيقات.',
                  style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                        color: p.textSecondary,
                        height: 1.6,
                      ),
                ),
                const SizedBox(height: 24),
                _PermissionTile(
                  icon: VyronIcons.accessibility,
                  title: 'إمكانية الوصول',
                  subtitle: 'قراءة عناصر الشاشة وتنفيذ النقر والتمرير والكتابة',
                  granted: _accessibility,
                  onTap: _handleAccessibility,
                ),
                const SizedBox(height: 14),
                _PermissionTile(
                  icon: VyronIcons.layers,
                  title: 'الظهور فوق التطبيقات',
                  subtitle: 'عرض نقطة التحكم ومؤشر اللمس وشريط الأوامر السريع',
                  granted: _overlay,
                  onTap: _handleOverlay,
                ),
                const SizedBox(height: 14),
                _PermissionTile(
                  icon: VyronIcons.mic,
                  title: 'الميكروفون',
                  subtitle: 'الاستماع المباشر لأوامرك الصوتية وتنفيذها فوراً',
                  granted: _mic,
                  onTap: _handleMic,
                ),
                const Spacer(),
                if (!_allGranted)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 12),
                    child: Center(
                      child: Text(
                        kIsWeb
                            ? 'المس كل بطاقة للتجربة في وضع المعاينة'
                            : 'المس كل بطاقة لمنح الصلاحية ثم ارجع للتطبيق',
                        style: Theme.of(context)
                            .textTheme
                            .labelMedium
                            ?.copyWith(color: p.textMuted),
                      ),
                    ),
                  ),
                VyronGlassButton(
                  width: double.infinity,
                  primary: true,
                  padding: const EdgeInsets.symmetric(vertical: 17),
                  onTap: _allGranted ? _enterApp : null,
                  child: Text(
                    _allGranted ? 'الدخول إلى ڤايرون' : 'فعّل الصلاحيات للمتابعة',
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _PermissionTile extends StatelessWidget {
  final String icon;
  final String title;
  final String subtitle;
  final bool granted;
  final VoidCallback onTap;

  const _PermissionTile({
    required this.icon,
    required this.title,
    required this.subtitle,
    required this.granted,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);

    return VyronGlass(
      radius: 28,
      blur: 26,
      tintColor: granted ? p.accent : null,
      padding: const EdgeInsets.all(18),
      onTap: onTap,
      child: Row(
        children: [
          VyronGlass(
            radius: 18,
            blur: 16,
            elevated: false,
            tintColor: granted ? p.accent : null,
            padding: const EdgeInsets.all(12),
            child: VyronIcon(
              icon,
              size: 22,
              color: granted ? p.accent : p.textPrimary,
            ),
          ),
          const SizedBox(width: 14),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  title,
                  style: Theme.of(context).textTheme.titleSmall?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                ),
                const SizedBox(height: 4),
                Text(
                  subtitle,
                  style: Theme.of(context).textTheme.bodySmall?.copyWith(
                        color: p.textSecondary,
                        height: 1.45,
                      ),
                ),
              ],
            ),
          ),
          const SizedBox(width: 10),
          AnimatedContainer(
            duration: const Duration(milliseconds: 260),
            width: 34,
            height: 34,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              gradient: granted
                  ? LinearGradient(colors: [p.accentSoft, p.accent])
                  : null,
              color: granted ? null : p.glassTop,
              border: Border.all(
                color: granted ? Colors.white.withAlpha(200) : p.borderHighlight,
                width: 1.1,
              ),
              boxShadow: granted
                  ? [
                      BoxShadow(
                        color: p.accent.withAlpha(70),
                        blurRadius: 12,
                        offset: const Offset(0, 3),
                      ),
                    ]
                  : null,
            ),
            alignment: Alignment.center,
            child: granted
                ? const VyronIcon(VyronIcons.check, size: 17, color: Colors.white)
                : const SizedBox.shrink(),
          ),
        ],
      ),
    );
  }
}
