import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import '../../core/config/vyron_config.dart';
import '../../core/theme/vyron_theme.dart';
import '../../core/widgets/vyron_glass.dart';
import '../../core/widgets/vyron_icons.dart';
import '../onboarding/onboarding_screen.dart';
import '../permissions/permissions_screen.dart';

class SettingsTab extends ConsumerStatefulWidget {
  const SettingsTab({super.key});

  @override
  ConsumerState<SettingsTab> createState() => _SettingsTabState();
}

class _SettingsTabState extends ConsumerState<SettingsTab> {
  final _apiKeyController = TextEditingController();
  bool _obscureKey = true;
  bool _testing = false;
  bool _keyLoaded = false;
  String? _statusMessage;
  bool? _statusSuccess;

  @override
  void dispose() {
    _apiKeyController.dispose();
    super.dispose();
  }

  Future<void> _saveAndTestKey() async {
    FocusScope.of(context).unfocus();
    setState(() {
      _testing = true;
      _statusMessage = null;
      _statusSuccess = null;
    });

    final result = await ref
        .read(vyronConfigProvider.notifier)
        .saveAndTestApiKey(_apiKeyController.text);

    if (!mounted) return;
    setState(() {
      _testing = false;
      _statusSuccess = result.ok;
      _statusMessage = result.message;
    });
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final mode = ref.watch(themeModeProvider);
    final config = ref.watch(vyronConfigProvider);

    if (!_keyLoaded && config.geminiApiKey.isNotEmpty) {
      _apiKeyController.text = config.geminiApiKey;
      _keyLoaded = true;
    }

    final statusBadgeText = config.apiVerified
        ? 'متصل'
        : config.hasApiKey
            ? 'غير مُختبَر'
            : 'غير مضاف';

    return ListView(
      padding: const EdgeInsets.fromLTRB(22, 18, 22, 128),
      children: [
        Text(
          'الإعدادات',
          style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                fontWeight: FontWeight.w800,
              ),
        ),
        const SizedBox(height: 6),
        Text(
          'إدارة مفتاح الذكاء الهجين وتخصيص أسلوب التحكم والاستماع.',
          style: Theme.of(context)
              .textTheme
              .bodySmall
              ?.copyWith(color: p.textSecondary),
        ),

        const SizedBox(height: 20),

        // 1) بطاقة ربط الذكاء الهجين واختبار المفتاح
        VyronGlass(
          radius: 30,
          blur: 28,
          padding: const EdgeInsets.all(20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Row(
                    children: [
                      VyronGlass(
                        radius: 14,
                        blur: 14,
                        elevated: false,
                        tintColor: p.accent,
                        padding: const EdgeInsets.all(9),
                        child: VyronIcon(
                          VyronIcons.key,
                          size: 18,
                          color: p.accent,
                        ),
                      ),
                      const SizedBox(width: 10),
                      Text(
                        'مفتاح الذكاء الهجين',
                        style: Theme.of(context)
                            .textTheme
                            .titleSmall
                            ?.copyWith(fontWeight: FontWeight.w800),
                      ),
                    ],
                  ),
                  VyronGlass(
                    radius: 999,
                    blur: 12,
                    elevated: false,
                    tintColor: config.apiVerified ? p.accent : null,
                    padding: const EdgeInsets.symmetric(
                      horizontal: 11,
                      vertical: 5,
                    ),
                    child: Text(
                      statusBadgeText,
                      style: Theme.of(context).textTheme.labelSmall?.copyWith(
                            color:
                                config.apiVerified ? p.accent : p.textMuted,
                            fontWeight: FontWeight.w800,
                          ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              Text(
                'يدعم مفاتيح Google الجديدة والقديمة مع اختيار تلقائي صامت لأقل النماذج استهلاكاً.',
                style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: p.textSecondary,
                      height: 1.5,
                    ),
              ),
              const SizedBox(height: 14),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                decoration: BoxDecoration(
                  color: p.isDark
                      ? Colors.white.withAlpha(14)
                      : Colors.white.withAlpha(165),
                  borderRadius: BorderRadius.circular(18),
                  border: Border.all(color: p.borderHighlight, width: 1),
                ),
                child: Row(
                  children: [
                    Expanded(
                      child: TextField(
                        controller: _apiKeyController,
                        obscureText: _obscureKey,
                        textDirection: TextDirection.ltr,
                        style: Theme.of(context).textTheme.bodySmall,
                        decoration: InputDecoration(
                          hintText: 'ألصق مفتاح API هنا...',
                          hintStyle: TextStyle(color: p.textMuted),
                          border: InputBorder.none,
                        ),
                      ),
                    ),
                    GestureDetector(
                      onTap: () => setState(() => _obscureKey = !_obscureKey),
                      child: Padding(
                        padding: const EdgeInsets.all(8),
                        child: VyronIcon(
                          VyronIcons.eye,
                          size: 18,
                          color: _obscureKey ? p.textMuted : p.accent,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 12),
              VyronGlassButton(
                width: double.infinity,
                primary: true,
                padding: const EdgeInsets.symmetric(vertical: 13),
                onTap: _testing ? null : _saveAndTestKey,
                child: Text(
                  _testing
                      ? 'جاري فحص الاتصال...'
                      : 'حفظ واختبار الاتصال',
                ),
              ),
              if (_statusMessage != null) ...[
                const SizedBox(height: 12),
                VyronGlass(
                  radius: 18,
                  blur: 14,
                  elevated: false,
                  tintColor: _statusSuccess == true
                      ? p.accent
                      : const Color(0xFFDC2626),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 14,
                    vertical: 10,
                  ),
                  child: Text(
                    _statusMessage!,
                    style: Theme.of(context).textTheme.bodySmall?.copyWith(
                          color: _statusSuccess == true
                              ? p.accent
                              : const Color(0xFFDC2626),
                          fontWeight: FontWeight.w700,
                          height: 1.45,
                        ),
                  ),
                ),
              ],
              const SizedBox(height: 16),
              Divider(color: p.borderSubtle, height: 1),
              const SizedBox(height: 14),
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'الاستهلاك التراكمي',
                        style: Theme.of(context)
                            .textTheme
                            .labelMedium
                            ?.copyWith(color: p.textMuted),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        '${config.totalTokens} توكن • ${config.totalCalls} طلب',
                        style: Theme.of(context)
                            .textTheme
                            .titleSmall
                            ?.copyWith(fontWeight: FontWeight.w800),
                      ),
                    ],
                  ),
                  VyronGlassButton(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 14,
                      vertical: 8,
                    ),
                    onTap: () =>
                        ref.read(vyronConfigProvider.notifier).resetTokens(),
                    child: const Text('تصفير', style: TextStyle(fontSize: 12)),
                  ),
                ],
              ),
            ],
          ),
        ),

        const SizedBox(height: 16),

        // 2) بطاقة تخصيص الذكاء الهجين وسرعة الأداء
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.all(20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                'تخصيص الأداء',
                style: Theme.of(context).textTheme.titleSmall?.copyWith(
                      fontWeight: FontWeight.w800,
                    ),
              ),
              const SizedBox(height: 14),
              Text(
                'وضع المحرك',
                style: Theme.of(context)
                    .textTheme
                    .labelMedium
                    ?.copyWith(color: p.textSecondary),
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  _ChoiceChip(
                    label: 'هجين ذكي',
                    selected: config.aiMode == 'hybrid',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setAiMode('hybrid'),
                  ),
                  const SizedBox(width: 8),
                  _ChoiceChip(
                    label: 'ذكاء كامل',
                    selected: config.aiMode == 'ai_only',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setAiMode('ai_only'),
                  ),
                  const SizedBox(width: 8),
                  _ChoiceChip(
                    label: 'محلي فقط',
                    selected: config.aiMode == 'local_only',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setAiMode('local_only'),
                  ),
                ],
              ),
              const SizedBox(height: 16),
              Text(
                'أقصى خطوات لكل مهمة',
                style: Theme.of(context)
                    .textTheme
                    .labelMedium
                    ?.copyWith(color: p.textSecondary),
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  for (final steps in const [6, 10, 14, 18]) ...[
                    _ChoiceChip(
                      label: '$steps خطوات',
                      selected: config.maxSteps == steps,
                      onTap: () => ref
                          .read(vyronConfigProvider.notifier)
                          .setMaxSteps(steps),
                    ),
                    if (steps != 18) const SizedBox(width: 6),
                  ],
                ],
              ),
              const SizedBox(height: 16),
              Text(
                'سرعة الكتابة البشرية',
                style: Theme.of(context)
                    .textTheme
                    .labelMedium
                    ?.copyWith(color: p.textSecondary),
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  _ChoiceChip(
                    label: 'طبيعي',
                    selected: config.typingSpeed == 'normal',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setTypingSpeed('normal'),
                  ),
                  const SizedBox(width: 8),
                  _ChoiceChip(
                    label: 'سريع',
                    selected: config.typingSpeed == 'fast',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setTypingSpeed('fast'),
                  ),
                  const SizedBox(width: 8),
                  _ChoiceChip(
                    label: 'فائق',
                    selected: config.typingSpeed == 'ultra',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setTypingSpeed('ultra'),
                  ),
                ],
              ),
            ],
          ),
        ),

        const SizedBox(height: 16),

        // 3) إعدادات السلوك البشري وحماية الصوت والأمان
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 8),
          child: Column(
            children: [
              _SettingSwitchRow(
                title: 'فتح التطبيقات بالبحث البشري',
                subtitle: 'الخروج والبحث عن التطبيق في القائمة والضغط عليه بالمؤشر',
                value: config.humanAppLaunch,
                onChanged: (v) => ref
                    .read(vyronConfigProvider.notifier)
                    .setHumanAppLaunch(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'حماية صوت الوسائط',
                subtitle: 'تجاهل صوت تيك توك ويوتيوب ما لم تبدأ الأمر بكلمة «ڤايرون»',
                value: config.mediaProtection,
                onChanged: (v) => ref
                    .read(vyronConfigProvider.notifier)
                    .setMediaProtection(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'الاستماع التلقائي المستمر',
                subtitle: 'استقبال أوامرك مباشرة بدون لمس نقطة التحكم',
                value: config.autoListen,
                onChanged: (v) =>
                    ref.read(vyronConfigProvider.notifier).setAutoListen(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'درع الأمان التفاعلي',
                subtitle: 'طلب تأكيد قبل الإرسال أو الحذف أو الاتصال',
                value: config.riskGate,
                onChanged: (v) =>
                    ref.read(vyronConfigProvider.notifier).setRiskGate(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'الرد الصوتي المختصر',
                subtitle: 'إعلامك بالخطوات بكلمتين فقط أثناء التنفيذ',
                value: config.whisperMode,
                onChanged: (v) =>
                    ref.read(vyronConfigProvider.notifier).setWhisperMode(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'الوضع الداكن',
                subtitle: 'التبديل بين المظهر الفاتح الافتراضي والمظهر الداكن',
                value: mode == ThemeMode.dark,
                onChanged: (v) =>
                    ref.read(themeModeProvider.notifier).setDark(v),
              ),
            ],
          ),
        ),

        const SizedBox(height: 16),

        VyronGlassButton(
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 15),
          onTap: () => Navigator.of(context).pushReplacement(
            MaterialPageRoute(builder: (_) => const OnboardingScreen()),
          ),
          child: const Text('إعادة عرض جولة التعريف'),
        ),
        const SizedBox(height: 10),
        VyronGlassButton(
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 15),
          onTap: () => Navigator.of(context).pushReplacement(
            MaterialPageRoute(builder: (_) => const PermissionsScreen()),
          ),
          child: const Text('فحص الصلاحيات'),
        ),
      ],
    );
  }
}

class _ChoiceChip extends StatelessWidget {
  final String label;
  final bool selected;
  final VoidCallback onTap;

  const _ChoiceChip({
    required this.label,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    return Expanded(
      child: GestureDetector(
        onTap: onTap,
        child: SizedBox(
          height: 38,
          child: Stack(
            alignment: Alignment.center,
            children: [
              Positioned.fill(
                child: selected
                    ? const VyronGlassActivePill(radius: 16)
                    : VyronGlass(
                        radius: 16,
                        blur: 14,
                        elevated: false,
                        child: const SizedBox.shrink(),
                      ),
              ),
              Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: Theme.of(context).textTheme.labelSmall?.copyWith(
                      color: selected ? p.accent : p.textSecondary,
                      fontWeight: selected ? FontWeight.w800 : FontWeight.w600,
                    ),
              ),
            ],
          ),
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
      padding: const EdgeInsets.symmetric(vertical: 14),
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
