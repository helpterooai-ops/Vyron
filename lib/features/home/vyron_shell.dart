import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import '../../core/bridge/vyron_bridge.dart';
import '../../core/theme/vyron_theme.dart';
import '../../core/widgets/vyron_glass.dart';
import '../../core/widgets/vyron_icons.dart';
import '../onboarding/onboarding_screen.dart';
import '../permissions/permissions_screen.dart';

class VyronShell extends ConsumerStatefulWidget {
  const VyronShell({super.key});

  @override
  ConsumerState<VyronShell> createState() => _VyronShellState();
}

class _VyronShellState extends ConsumerState<VyronShell> {
  int _tab = 0;

  // الافتراضي يبدأ موقفاً (في وضع السكون) حتى يضغط المستخدم تشغيل
  bool _agentActive = false;
  bool _topBarOpen = false;
  bool _riskGate = true;
  bool _whisperMode = true;

  // موضع حر كامل للزر العائم (أفقياً وعمودياً في وضع المعاينة على الويب)
  Offset _orbOffset = const Offset(14, 270);

  final _commandController = TextEditingController();
  StreamSubscription>? _eventsSub;
  String _liveStatus = 'ڤايرون في وضع السكون.. اضغط زر الطاقة للتفعيل';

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
          ? 'ڤايرون نشط — الزر العائم جاهز فوق كل التطبيقات'
          : 'ڤايرون في وضع السكون.. اضغط زر الطاقة للتفعيل';
    });

    _eventsSub = VyronBridge.events.listen((event) {
      if (!mounted) return;
      final type = event['type']?.toString();
      final msg = event['message']?.toString();
      setState(() {
        if (type == 'service_state') {
          _agentActive = event['running'] == true;
        }
        if (msg != null && msg.isNotEmpty) {
          _liveStatus = msg;
        }
      });
    });
  }

  Future<void> _toggleAgent() async {
    HapticFeedback.mediumImpact();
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
        final ok = await VyronBridge.startAgent(
          riskGate: _riskGate,
          whisperMode: _whisperMode,
        );
        if (!mounted) return;
        setState(() {
          _agentActive = ok;
          _liveStatus = ok
              ? 'تم تشغيل ڤايرون — الزر العائم ظاهر الآن فوق كل التطبيقات'
              : 'تعذّر التشغيل، تأكد من صلاحية الظهور فوق التطبيقات';
        });
      } else {
        setState(() {
          _agentActive = true;
          _liveStatus = 'ڤايرون نشط.. اسحب الزر العائم لأي مكان أو المسه لفتح الشريط';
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

  Future<void> _syncConfig() async {
    await VyronBridge.updateConfig(
      riskGate: _riskGate,
      whisperMode: _whisperMode,
    );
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
            // محتوى التبويبات
            SafeArea(
              bottom: false,
              child: IndexedStack(
                index: _tab,
                children: [
                  _buildHomeTab(context, p, mode),
                  _buildSkillsTab(context, p),
                  _buildSettingsTab(context, p, mode),
                ],
              ),
            ),

            // الشريط السفلي الزجاجي المنحني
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

            // معاينة الزر العائم والشريط العلوي داخل التطبيق في وضع الويب فقط
            // (على أندرويد الفعلي يعملان على مستوى النظام بالكامل عبر VyronOverlayService)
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

            // الزر العائم الصغير بحرية تحريك كاملة في كل الاتجاهات (X و Y)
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

  Widget _buildHomeTab(BuildContext context, VyronPalette p, ThemeMode mode) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(22, 14, 22, 128),
      children: [
        // الهيدر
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
                      'VYRON OS AGENT',
                      style: Theme.of(context).textTheme.labelSmall?.copyWith(
                            color: p.textMuted,
                            letterSpacing: 1.4,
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

        const SizedBox(height: 26),

        // بطاقة التشغيل المركزية الزجاجية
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
                    ? 'الزر العائم ظاهر الآن ويمكنك تحريكه لأي مكان؛ المسه لفتح الشريط العلوي والتحدث مباشرة.'
                    : 'اضغط على زر الطاقة الزجاجي لتشغيل الوكيل وإظهار الزر العائم المصغّر.',
                textAlign: TextAlign.center,
                style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: p.textSecondary,
                      height: 1.65,
                    ),
              ),
            ],
          ),
        ),

        const SizedBox(height: 16),

        // بطاقة الحالة الحية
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
                      'الحالة الحية',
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

  Widget _buildSkillsTab(BuildContext context, VyronPalette p) {
    final skills = const [
      ('افتح واتساب', 'تشغيل تطبيق واتساب مباشرة عبر الوكيل'),
      ('افتح يوتيوب', 'فتح تطبيق يوتيوب فوراً'),
      ('افتح الإعدادات', 'الدخول السريع إلى إعدادات النظام'),
    ];

    return ListView(
      padding: const EdgeInsets.fromLTRB(22, 20, 22, 128),
      children: [
        Text(
          'المهارات السريعة',
          style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                fontWeight: FontWeight.w800,
              ),
        ),
        const SizedBox(height: 6),
        Text(
          'اضغط على أي مهارة لتجربة تنفيذها المباشر عبر ڤايرون.',
          style: Theme.of(context)
              .textTheme
              .bodySmall
              ?.copyWith(color: p.textSecondary),
        ),
        const SizedBox(height: 22),
        for (final item in skills) ...[
          VyronGlass(
            radius: 28,
            blur: 26,
            padding: const EdgeInsets.all(20),
            onTap: () {
              setState(() {
                _tab = 0;
                _liveStatus = 'تم تشغيل مهارة: «${item.$1}»';
              });
              VyronBridge.executeCommand(item.$1);
            },
            child: Row(
              children: [
                VyronGlass(
                  radius: 18,
                  blur: 14,
                  elevated: false,
                  tintColor: p.accent,
                  padding: const EdgeInsets.all(12),
                  child: VyronIcon(
                    VyronIcons.skills,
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
                        item.$1,
                        style: Theme.of(context)
                            .textTheme
                            .titleSmall
                            ?.copyWith(fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 4),
                      Text(
                        item.$2,
                        style: Theme.of(context)
                            .textTheme
                            .bodySmall
                            ?.copyWith(color: p.textSecondary),
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 14),
        ],
      ],
    );
  }

  Widget _buildSettingsTab(
    BuildContext context,
    VyronPalette p,
    ThemeMode mode,
  ) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(22, 20, 22, 128),
      children: [
        Text(
          'الإعدادات',
          style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                fontWeight: FontWeight.w800,
              ),
        ),
        const SizedBox(height: 22),
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 8),
          child: Column(
            children: [
              _SettingSwitchRow(
                title: 'الوضع الزجاجي الداكن',
                subtitle: 'الافتراضي هو الوضع الفاتح اللؤلؤي المشرق',
                value: mode == ThemeMode.dark,
                onChanged: (v) =>
                    ref.read(themeModeProvider.notifier).setDark(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'درع الأمان التفاعلي',
                subtitle: 'طلب تأكيد قبل الإرسال أو الحذف أو الاتصال',
                value: _riskGate,
                onChanged: (v) {
                  setState(() => _riskGate = v);
                  _syncConfig();
                },
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'الرد الصوتي المختصر',
                subtitle: 'إعلامك بالخطوات بكلمتين فقط أثناء التنفيذ',
                value: _whisperMode,
                onChanged: (v) {
                  setState(() => _whisperMode = v);
                  _syncConfig();
                },
              ),
            ],
          ),
        ),
        const SizedBox(height: 18),
        VyronGlassButton(
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
          onTap: () => Navigator.of(context).pushReplacement(
            MaterialPageRoute(builder: (_) => const OnboardingScreen()),
          ),
          child: const Text('إعادة عرض شاشات الترحيب'),
        ),
        const SizedBox(height: 12),
        VyronGlassButton(
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
          onTap: () => Navigator.of(context).pushReplacement(
            MaterialPageRoute(builder: (_) => const PermissionsScreen()),
          ),
          child: const Text('فحص الصلاحيات'),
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
    (VyronIcons.skills, 'المهارات'),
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

class _SettingSwitchRow extends StatelessWidget {
  final String title;
  final String subtitle;
  final bool value;
  final ValueChanged<bool> onChanged;

  const _SettingSwitchRow({
    required this.title,
    required this.subtitle,
    required this.value,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 15),
      child: Row(
        children: [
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
                const SizedBox(height: 3),
                Text(
                  subtitle,
                  style: Theme.of(context)
                      .textTheme
                      .bodySmall
                      ?.copyWith(color: p.textSecondary),
                ),
              ],
            ),
          ),
          const SizedBox(width: 12),
          VyronGlassSwitch(value: value, onChanged: onChanged),
        ],
      ),
    );
  }
}
