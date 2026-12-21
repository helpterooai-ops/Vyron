import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import '../../core/bridge/vyron_bridge.dart';
import '../../core/config/vyron_config.dart';
import '../../core/theme/vyron_theme.dart';
import '../../core/widgets/vyron_glass.dart';
import '../../core/widgets/vyron_icons.dart';
import '../permissions/permissions_screen.dart';
import '../routines/routines_tab.dart';
import '../settings/settings_tab.dart';

class VyronShell extends ConsumerStatefulWidget {
  const VyronShell({super.key});

  @override
  ConsumerState<VyronShell> createState() => _VyronShellState();
}

class _VyronShellState extends ConsumerState<VyronShell> {
  int _tab = 0;
  bool _agentActive = false;
  bool _topBarOpen = false;
  Offset _orbOffset = const Offset(14, 270);

  final _commandController = TextEditingController();
  StreamSubscription<VyronEvent>? _eventsSub;
  String _liveStatus = 'ڤايرون في وضع السكون.. اضغط زر التشغيل للبدء';

  @override
  void initState() {
    super.initState();
    _syncNativeState();
  }

  Future<void> _syncNativeState() async {
    if (kIsWeb) return;
    final running = await VyronBridge.isAgentRunning();
    if (!mounted) return;
    setState(() {
      _agentActive = running;
      _liveStatus = running
          ? 'ڤايرون نشط ومستعد لاستقبال أوامرك مباشرة'
          : 'ڤايرون في وضع السكون.. اضغط زر التشغيل للبدء';
    });

    _eventsSub = VyronBridge.events.listen((event) {
      if (!mounted) return;
      ref.read(vyronConfigProvider.notifier).recordEvent(event);
      setState(() {
        if (event.type == 'service_state') {
          _agentActive = event.running;
        }
        if (event.message.isNotEmpty) {
          _liveStatus = event.message;
        }
      });
    });
  }

  Future<void> _toggleAgent() async {
    HapticFeedback.mediumImpact();
    final config = ref.read(vyronConfigProvider);

    if (!_agentActive) {
      if (!kIsWeb) {
        final perms = await VyronBridge.checkPermissions();
        if (!perms.allGranted) {
          if (!mounted) return;
          Navigator.of(context).pushReplacement(
            MaterialPageRoute(builder: (_) => const PermissionsScreen()),
          );
          return;
        }
        final ok = await VyronBridge.startAgent(config.toNativePayload());
        if (!mounted) return;
        setState(() {
          _agentActive = ok;
          _liveStatus = ok
              ? 'تم تفعيل ڤايرون — تحدّث مباشرة لتنفيذ أي مهمة'
              : 'تعذّر التشغيل، تأكد من صلاحية الظهور فوق التطبيقات';
        });
      } else {
        setState(() {
          _agentActive = true;
          _liveStatus = 'ڤايرون نشط.. جرّب تحريك نقطة التحكم أو لمسها';
        });
      }
    } else {
      await VyronBridge.stopAgent();
      if (!mounted) return;
      setState(() {
        _agentActive = false;
        _topBarOpen = false;
        _liveStatus = 'تم إيقاف ڤايرون بنجاح';
      });
    }
  }

  Future<void> _submitQuickCommand(String cmd) async {
    final text = cmd.trim();
    if (text.isEmpty) return;
    HapticFeedback.mediumImpact();
    setState(() {
      _liveStatus = 'جاري تنفيذ: «$text»';
      _commandController.clear();
      _topBarOpen = false;
    });
    if (!kIsWeb) {
      await VyronBridge.executeCommand(text);
    }
  }

  @override
  void dispose() {
    _eventsSub?.cancel();
    _commandController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final mode = ref.watch(themeModeProvider);
    final config = ref.watch(vyronConfigProvider);
    final media = MediaQuery.of(context);

    final maxX = (media.size.width - 54).clamp(10.0, double.infinity);
    final minY = media.padding.top + 16;
    final maxY = (media.size.height - media.padding.bottom - 140)
        .clamp(minY + 10, double.infinity);
    final clampedX = _orbOffset.dx.clamp(10.0, maxX);
    final clampedY = _orbOffset.dy.clamp(minY, maxY);

    return Scaffold(
      body: VyronBackdrop(
        child: Stack(
          children: [
            SafeArea(
              bottom: false,
              child: IndexedStack(
                index: _tab,
                children: [
                  _buildHomeTab(context, p, mode, config),
                  RoutinesTab(
                    onCommandDispatched: (cmd) {
                      setState(() {
                        _tab = 0;
                        _liveStatus = 'جاري تنفيذ: «$cmd»';
                      });
                    },
                  ),
                  const SettingsTab(),
                ],
              ),
            ),

            // الشريط السفلي المنحني
            Positioned(
              left: 22,
              right: 22,
              bottom: media.padding.bottom + 18,
              child: _LiquidGlassDock(
                selectedIndex: _tab,
                onSelect: (i) {
                  HapticFeedback.selectionClick();
                  setState(() => _tab = i);
                },
              ),
            ),

            if (kIsWeb && _topBarOpen)
              Positioned.fill(
                child: GestureDetector(
                  behavior: HitTestBehavior.opaque,
                  onTap: () {
                    FocusScope.of(context).unfocus();
                    setState(() => _topBarOpen = false);
                  },
                  child: const SizedBox.expand(),
                ),
              ),

            if (kIsWeb)
              AnimatedPositioned(
                duration: const Duration(milliseconds: 340),
                curve: Curves.easeOutBack,
                top: _topBarOpen ? media.padding.top + 12 : -110,
                left: 16,
                right: 16,
                child: AnimatedOpacity(
                  duration: const Duration(milliseconds: 220),
                  opacity: _topBarOpen ? 1.0 : 0.0,
                  child: VyronGlass(
                    radius: 999,
                    blur: 34,
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 8,
                    ),
                    child: Row(
                      children: [
                        VyronGlass(
                          width: 40,
                          height: 40,
                          radius: 999,
                          blur: 16,
                          elevated: false,
                          tintColor: p.accent,
                          alignment: Alignment.center,
                          child: VyronIcon(
                            VyronIcons.pulse,
                            size: 18,
                            color: p.accent,
                          ),
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: TextField(
                            controller: _commandController,
                            onSubmitted: _submitQuickCommand,
                            style: Theme.of(context)
                                .textTheme
                                .bodyMedium
                                ?.copyWith(fontWeight: FontWeight.w600),
                            decoration: InputDecoration(
                              hintText: 'تحدّث أو اكتب أمراً لڤايرون...',
                              hintStyle: TextStyle(
                                color: p.textMuted,
                                fontSize: 13.5,
                              ),
                              border: InputBorder.none,
                              isDense: true,
                              contentPadding: const EdgeInsets.symmetric(
                                vertical: 8,
                              ),
                            ),
                          ),
                        ),
                        const SizedBox(width: 6),
                        VyronGlassButton(
                          primary: true,
                          padding: const EdgeInsets.symmetric(
                            horizontal: 16,
                            vertical: 10,
                          ),
                          onTap: () =>
                              _submitQuickCommand(_commandController.text),
                          child: const Text(
                            'نفّذ',
                            style: TextStyle(fontSize: 12.5),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),

            if (kIsWeb && _agentActive && !_topBarOpen)
              Positioned(
                left: clampedX,
                top: clampedY,
                child: GestureDetector(
                  onPanUpdate: (d) {
                    setState(() {
                      _orbOffset = Offset(
                        (clampedX + d.delta.dx).clamp(10.0, maxX),
                        (clampedY + d.delta.dy).clamp(minY, maxY),
                      );
                    });
                  },
                  child: VyronGlass(
                    width: 44,
                    height: 44,
                    radius: 999,
                    blur: 28,
                    tintColor: p.accent,
                    alignment: Alignment.center,
                    onTap: () => setState(() => _topBarOpen = true),
                    child: VyronIcon(
                      VyronIcons.vyronMark,
                      size: 18,
                      color: p.accent,
                    ),
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }

  Widget _buildHomeTab(
    BuildContext context,
    VyronPalette p,
    ThemeMode mode,
    VyronConfigState config,
  ) {
    final engineLabel = config.aiMode == 'local_only'
        ? 'الوضع المحلي السريع • 0 توكن'
        : config.apiVerified
            ? 'الذكاء الهجين متصل وجاهز للعمل'
            : config.hasApiKey
                ? 'المفتاح محفوظ — اضغط هنا لاختبار الاتصال'
                : 'أضف مفتاح الذكاء من الإعدادات لتفعيل المهام المركّبة';

    return ListView(
      padding: const EdgeInsets.fromLTRB(22, 14, 22, 128),
      children: [
        // الهيدر العربي الصافي
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Row(
              children: [
                VyronGlass(
                  radius: 16,
                  blur: 20,
                  elevated: false,
                  tintColor: p.accent,
                  padding: const EdgeInsets.all(10),
                  child: VyronIcon(
                    VyronIcons.vyronMark,
                    size: 20,
                    color: p.accent,
                  ),
                ),
                const SizedBox(width: 12),
                Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'ڤايرون',
                      style: Theme.of(context).textTheme.titleMedium?.copyWith(
                            fontWeight: FontWeight.w800,
                          ),
                    ),
                    Text(
                      'المساعد الصوتي المستقل',
                      style: Theme.of(context).textTheme.labelSmall?.copyWith(
                            color: p.textMuted,
                          ),
                    ),
                  ],
                ),
              ],
            ),
            VyronGlassButton(
              padding: const EdgeInsets.all(12),
              onTap: () => ref.read(themeModeProvider.notifier).toggle(),
              child: VyronIcon(
                mode == ThemeMode.dark ? VyronIcons.sun : VyronIcons.moon,
                size: 18,
              ),
            ),
          ],
        ),

        const SizedBox(height: 24),

        // بطاقة التشغيل المركزية
        VyronGlass(
          radius: 36,
          blur: 32,
          tactile: true,
          padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 30),
          child: Column(
            children: [
              Stack(
                alignment: Alignment.center,
                children: [
                  AnimatedContainer(
                    duration: const Duration(milliseconds: 360),
                    width: _agentActive ? 138 : 112,
                    height: _agentActive ? 138 : 112,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      gradient: RadialGradient(
                        colors: [
                          (_agentActive ? p.accent : p.textMuted)
                              .withAlpha(p.isDark ? 65 : 46),
                          Colors.transparent,
                        ],
                      ),
                    ),
                  ),
                  VyronGlass(
                    width: 106,
                    height: 106,
                    radius: 999,
                    blur: 24,
                    tintColor: _agentActive ? p.accent : null,
                    alignment: Alignment.center,
                    onTap: _toggleAgent,
                    child: VyronIcon(
                      VyronIcons.power,
                      size: 38,
                      color: _agentActive ? p.accent : p.textSecondary,
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 20),
              Text(
                _agentActive ? 'ڤايرون نشط الآن' : 'ڤايرون في وضع السكون',
                style: Theme.of(context).textTheme.titleLarge?.copyWith(
                      fontWeight: FontWeight.w800,
                    ),
              ),
              const SizedBox(height: 8),
              Text(
                _agentActive
                    ? 'تحدّث بأمرك مباشرة داخل أي تطبيق، وأثناء صوت الفيديو ابدأ بكلمة «ڤايرون».'
                    : 'اضغط زر التشغيل لتفعيل الاستماع المباشر وإظهار نقطة التحكم العائمة.',
                textAlign: TextAlign.center,
                style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: p.textSecondary,
                      height: 1.65,
                    ),
              ),
            ],
          ),
        ),

        const SizedBox(height: 14),

        // شارة حالة محرك الذكاء الهجين
        VyronGlass(
          radius: 24,
          blur: 24,
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 15),
          onTap: () => setState(() => _tab = 2),
          child: Row(
            children: [
              VyronGlass(
                radius: 14,
                blur: 14,
                elevated: false,
                tintColor: config.apiVerified ? p.accent : null,
                padding: const EdgeInsets.all(10),
                child: VyronIcon(
                  VyronIcons.spark,
                  size: 18,
                  color: config.apiVerified ? p.accent : p.textMuted,
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'حالة محرك الذكاء',
                      style: Theme.of(context)
                          .textTheme
                          .labelSmall
                          ?.copyWith(color: p.textMuted),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      engineLabel,
                      style: Theme.of(context)
                          .textTheme
                          .bodySmall
                          ?.copyWith(fontWeight: FontWeight.w700),
                    ),
                  ],
                ),
              ),
              VyronIcon(
                VyronIcons.arrowLeft,
                size: 16,
                color: p.textMuted,
              ),
            ],
          ),
        ),

        const SizedBox(height: 14),

        // بطاقة آخر نشاط
        VyronGlass(
          radius: 28,
          blur: 26,
          tactile: true,
          padding: const EdgeInsets.all(20),
          child: Row(
            children: [
              VyronGlass(
                radius: 18,
                blur: 14,
                elevated: false,
                tintColor: p.accent,
                padding: const EdgeInsets.all(12),
                child: VyronIcon(
                  VyronIcons.pulse,
                  size: 20,
                  color: p.accent,
                ),
              ),
              const SizedBox(width: 14),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'آخر نشاط',
                      style: Theme.of(context).textTheme.labelMedium?.copyWith(
                            color: p.textMuted,
                          ),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      _liveStatus,
                      style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                            fontWeight: FontWeight.w600,
                          ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

class _LiquidGlassDock extends StatelessWidget {
  final int selectedIndex;
  final ValueChanged<int> onSelect;

  const _LiquidGlassDock({
    required this.selectedIndex,
    required this.onSelect,
  });

  static const _items = [
    (VyronIcons.home, 'الرئيسية'),
    (VyronIcons.skills, 'الاختصارات'),
    (VyronIcons.settings, 'الإعدادات'),
  ];

  AlignmentDirectional _alignmentFor(int index) {
    switch (index) {
      case 0:
        return AlignmentDirectional.centerStart;
      case 1:
        return AlignmentDirectional.center;
      default:
        return AlignmentDirectional.centerEnd;
    }
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);

    return VyronGlass(
      radius: 999,
      blur: 34,
      padding: const EdgeInsets.all(6),
      child: SizedBox(
        height: 52,
        child: LayoutBuilder(
          builder: (context, constraints) {
            final itemWidth = constraints.maxWidth / _items.length;

            return Stack(
              children: [
                AnimatedAlign(
                  duration: const Duration(milliseconds: 340),
                  curve: Curves.easeOutBack,
                  alignment: _alignmentFor(selectedIndex),
                  child: SizedBox(
                    width: itemWidth,
                    height: double.infinity,
                    child: const VyronGlassActivePill(radius: 999),
                  ),
                ),
                Row(
                  children: List.generate(_items.length, (i) {
                    final selected = i == selectedIndex;
                    final item = _items[i];

                    return Expanded(
                      child: GestureDetector(
                        behavior: HitTestBehavior.opaque,
                        onTap: () => onSelect(i),
                        child: Center(
                          child: AnimatedScale(
                            scale: selected ? 1.04 : 0.96,
                            duration: const Duration(milliseconds: 220),
                            curve: Curves.easeOutCubic,
                            child: Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                VyronIcon(
                                  item.$1,
                                  size: 19,
                                  color: selected ? p.accent : p.textSecondary,
                                ),
                                const SizedBox(width: 6),
                                Text(
                                  item.$2,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: Theme.of(context)
                                      .textTheme
                                      .labelMedium
                                      ?.copyWith(
                                        color: selected
                                            ? p.accent
                                            : p.textSecondary,
                                        fontWeight: selected
                                            ? FontWeight.w800
                                            : FontWeight.w600,
                                      ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    );
                  }),
                ),
              ],
            );
          },
        ),
      ),
    );
  }
}
