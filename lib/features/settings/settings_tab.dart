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
  bool _savedFeedback = false;
  bool _keyLoaded = false;

  @override
  void dispose() {
    _apiKeyController.dispose();
    super.dispose();
  }

  Future<void> _saveApiKey() async {
    FocusScope.of(context).unfocus();
    await ref
        .read(vyronConfigProvider.notifier)
        .setGeminiApiKey(_apiKeyController.text);
    if (!mounted) return;
    setState(() => _savedFeedback = true);
    Future.delayed(const Duration(seconds: 2), () {
      if (mounted) setState(() => _savedFeedback = false);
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

    return ListView(
      padding: const EdgeInsets.fromLTRB(22, 18, 22, 128),
      children: [
        Text(
          'الإعدادات والذكاء الهجين',
          style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                fontWeight: FontWeight.w800,
              ),
        ),
        const SizedBox(height: 6),
        Text(
          'اربط مفتاح Gemini وتحكّم في سلوك الوكيل وتوفير استهلاك التوكن.',
          style: Theme.of(context)
              .textTheme
              .bodySmall
              ?.copyWith(color: p.textSecondary),
        ),

        const SizedBox(height: 20),

        // 1) بطاقة مفتاح Gemini وتسلسل النماذج التلقائي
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
                        'مفتاح Gemini API',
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
                    tintColor: config.hasApiKey ? p.accent : null,
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 5,
                    ),
                    child: Text(
                      config.hasApiKey ? 'مفعّل' : 'غير مضاف',
                      style: Theme.of(context).textTheme.labelSmall?.copyWith(
                            color: config.hasApiKey ? p.accent : p.textMuted,
                            fontWeight: FontWeight.w800,
                          ),
                    ),
                  ),
                ],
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
                          hintText: 'AIzaSy...',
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
                onTap: _saveApiKey,
                child: Text(
                  _savedFeedback ? 'تم الحفظ والمزامنة بنجاح' : 'حفظ مفتاح الذكاء',
                ),
              ),
              const SizedBox(height: 16),
              Divider(color: p.borderSubtle, height: 1),
              const SizedBox(height: 14),
              Text(
                'تسلسل النماذج التلقائي (الأقل تكلفة أولاً)',
                style: Theme.of(context).textTheme.labelLarge?.copyWith(
                      fontWeight: FontWeight.w700,
                    ),
              ),
              const SizedBox(height: 4),
              Text(
                'ينتقل تلقائياً للنموذج التالي فور امتلاء حصة الدقيقة المجانية بدون توقف.',
                style: Theme.of(context)
                    .textTheme
                    .bodySmall
                    ?.copyWith(color: p.textSecondary),
              ),
              const SizedBox(height: 10),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (var i = 0; i < VyronConfigState.modelCascade.length; i++)
                    _ModelBadge(
                      rank: i + 1,
                      name: VyronConfigState.modelCascade[i],
                      active: config.activeModel ==
                          VyronConfigState.modelCascade[i],
                    ),
                ],
              ),
              const SizedBox(height: 16),
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'الاستهلاك التراكمي للذكاء',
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

        // 2) بطاقة تخصيص الذكاء الهجين وسرعة التفاعل
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.all(20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                'تخصيص الأداء والسرعة',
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
                'أقصى عدد خطوات للمهمة الواحدة',
                style: Theme.of(context)
                    .textTheme
                    .labelMedium
                    ?.copyWith(color: p.textSecondary),
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  for (final steps in const [5, 8, 10, 14]) ...[
                    _ChoiceChip(
                      label: '$steps خطوات',
                      selected: config.maxSteps == steps,
                      onTap: () => ref
                          .read(vyronConfigProvider.notifier)
                          .setMaxSteps(steps),
                    ),
                    if (steps != 14) const SizedBox(width: 6),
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

        // 3) إعدادات الصوت والأمان والمظهر
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 8),
          child: Column(
            children: [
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

class _ModelBadge extends StatelessWidget {
  final int rank;
  final String name;
  final bool active;

  const _ModelBadge({
    required this.rank,
    required this.name,
    required this.active,
  });

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    return VyronGlass(
      radius: 999,
      blur: 14,
      elevated: false,
      tintColor: active ? p.accent : null,
      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
      child: Text(
        '$rank. $name',
        textDirection: TextDirection.ltr,
        style: Theme.of(context).textTheme.labelSmall?.copyWith(
              color: active ? p.accent : p.textSecondary,
              fontWeight: active ? FontWeight.w800 : FontWeight.w600,
            ),
      ),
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
