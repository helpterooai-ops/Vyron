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
  final _geminiKeyCtrl = TextEditingController();
  final _groundingUrlCtrl = TextEditingController();
  final _groundingKeyCtrl = TextEditingController();
  final _groundingModelCtrl = TextEditingController();
  final _sttUrlCtrl = TextEditingController();
  final _sttKeyCtrl = TextEditingController();
  final _sttModelCtrl = TextEditingController();

  bool _obscureGemini = true;
  bool _obscureGrounding = true;
  bool _testingGemini = false;
  bool _testingGrounding = false;
  bool _fieldsLoaded = false;

  String? _geminiStatusMsg;
  bool? _geminiStatusOk;
  String? _groundingStatusMsg;
  bool? _groundingStatusOk;

  @override
  void dispose() {
    _geminiKeyCtrl.dispose();
    _groundingUrlCtrl.dispose();
    _groundingKeyCtrl.dispose();
    _groundingModelCtrl.dispose();
    _sttUrlCtrl.dispose();
    _sttKeyCtrl.dispose();
    _sttModelCtrl.dispose();
    super.dispose();
  }

  void _syncControllersOnce(VyronConfigState config) {
    if (_fieldsLoaded) return;
    if (config.geminiApiKey.isNotEmpty || config.groundingBaseUrl.isNotEmpty) {
      _geminiKeyCtrl.text = config.geminiApiKey;
      _groundingUrlCtrl.text = config.groundingBaseUrl;
      _groundingKeyCtrl.text = config.groundingApiKey;
      _groundingModelCtrl.text = config.groundingModel;
      _sttUrlCtrl.text = config.sttBaseUrl;
      _sttKeyCtrl.text = config.sttApiKey;
      _sttModelCtrl.text = config.sttModel;
      _fieldsLoaded = true;
    }
  }

  Future<void> _saveAndTestGemini() async {
    FocusScope.of(context).unfocus();
    setState(() {
      _testingGemini = true;
      _geminiStatusMsg = null;
      _geminiStatusOk = null;
    });

    final res = await ref
        .read(vyronConfigProvider.notifier)
        .saveAndTestApiKey(_geminiKeyCtrl.text);

    if (!mounted) return;
    setState(() {
      _testingGemini = false;
      _geminiStatusOk = res.ok;
      _geminiStatusMsg = res.message;
    });
  }

  Future<void> _saveAndTestGrounding() async {
    FocusScope.of(context).unfocus();
    setState(() {
      _testingGrounding = true;
      _groundingStatusMsg = null;
      _groundingStatusOk = null;
    });

    final res = await ref
        .read(vyronConfigProvider.notifier)
        .saveAndTestGrounding(
          baseUrl: _groundingUrlCtrl.text,
          apiKey: _groundingKeyCtrl.text,
          model: _groundingModelCtrl.text,
        );

    if (!mounted) return;
    setState(() {
      _testingGrounding = false;
      _groundingStatusOk = res.ok;
      _groundingStatusMsg = res.message;
    });
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final mode = ref.watch(themeModeProvider);
    final config = ref.watch(vyronConfigProvider);
    _syncControllersOnce(config);

    final geminiBadge = config.apiVerified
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
          'تهيئة محرك الرؤية المرن (الوضع الموحّد أو الثنائي) وخط الاستماع المحلي.',
          style: Theme.of(context)
              .textTheme
              .bodySmall
              ?.copyWith(color: p.textSecondary),
        ),

        const SizedBox(height: 20),

        // 1) بطاقة مفتاح Gemini الرئيسي (للتخطيط والتحقق والوضع الموحّد)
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
                        child: VyronIcon(VyronIcons.key, size: 18, color: p.accent),
                      ),
                      const SizedBox(width: 10),
                      Text(
                        'مفتاح Gemini الرئيسي',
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
                    padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                    child: Text(
                      geminiBadge,
                      style: Theme.of(context).textTheme.labelSmall?.copyWith(
                            color: config.apiVerified ? p.accent : p.textMuted,
                            fontWeight: FontWeight.w800,
                          ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              Text(
                'يُستخدم للتخطيط والتحقق (Reflector) وتشغيل الوضع الموحّد مع Mobile Computer Use.',
                style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: p.textSecondary,
                      height: 1.5,
                    ),
              ),
              const SizedBox(height: 14),
              _InputBox(
                controller: _geminiKeyCtrl,
                hint: 'ألصق مفتاح Google AI Studio هنا...',
                obscure: _obscureGemini,
                trailing: GestureDetector(
                  onTap: () => setState(() => _obscureGemini = !_obscureGemini),
                  child: Padding(
                    padding: const EdgeInsets.all(8),
                    child: VyronIcon(
                      VyronIcons.eye,
                      size: 18,
                      color: _obscureGemini ? p.textMuted : p.accent,
                    ),
                  ),
                ),
              ),
              const SizedBox(height: 12),
              VyronGlassButton(
                width: double.infinity,
                primary: true,
                padding: const EdgeInsets.symmetric(vertical: 13),
                onTap: _testingGemini ? null : _saveAndTestGemini,
                child: Text(
                  _testingGemini ? 'جاري فحص الاتصال...' : 'حفظ واختبار الاتصال',
                ),
              ),
              if (_geminiStatusMsg != null) ...[
                const SizedBox(height: 12),
                _StatusBanner(
                  message: _geminiStatusMsg!,
                  ok: _geminiStatusOk == true,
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
                    padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                    onTap: () => ref.read(vyronConfigProvider.notifier).resetTokens(),
                    child: const Text('تصفير', style: TextStyle(fontSize: 12)),
                  ),
                ],
              ),
            ],
          ),
        ),

        const SizedBox(height: 16),

        // 2) بطاقة اختيار بنية المزوّد (الوضع الموحد vs الوضع الثنائي)
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.all(20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                'بنية محرك الرؤية والتوطين',
                style: Theme.of(context).textTheme.titleSmall?.copyWith(
                      fontWeight: FontWeight.w800,
                    ),
              ),
              const SizedBox(height: 10),
              Row(
                children: [
                  _ChoiceChip(
                    label: 'موحّد (Gemini)',
                    selected: config.providerMode == 'unified',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setProviderMode('unified'),
                  ),
                  const SizedBox(width: 8),
                  _ChoiceChip(
                    label: 'ثنائي (Dual-Model)',
                    selected: config.providerMode == 'dual',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .setProviderMode('dual'),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              Text(
                config.providerMode == 'unified'
                    ? 'يطلب التخطيط والنقر في طلب واحد عبر Gemini 3.5+ Flash مع أداة Computer Use.'
                    : 'يخطّط ويتحقق عبر Gemini Flash ويوكل دقة النقر البصري لنموذج متخصص (UI-TARS / AutoGLM / Qwen3-VL).',
                style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: p.textSecondary,
                      height: 1.5,
                    ),
              ),
              if (config.providerMode == 'dual') ...[
                const SizedBox(height: 14),
                Divider(color: p.borderSubtle, height: 1),
                const SizedBox(height: 14),
                Text(
                  'مزوّد التوطين البصري (OpenAI-Compatible)',
                  style: Theme.of(context)
                      .textTheme
                      .labelMedium
                      ?.copyWith(fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 8),
                _InputBox(
                  controller: _groundingUrlCtrl,
                  hint: 'https://openrouter.ai/api/v1',
                ),
                const SizedBox(height: 8),
                _InputBox(
                  controller: _groundingModelCtrl,
                  hint: 'bytedance/ui-tars-1.5-7b أو qwen/qwen3-vl',
                ),
                const SizedBox(height: 8),
                _InputBox(
                  controller: _groundingKeyCtrl,
                  hint: 'مفتاح API لمزوّد التوطين...',
                  obscure: _obscureGrounding,
                  trailing: GestureDetector(
                    onTap: () =>
                        setState(() => _obscureGrounding = !_obscureGrounding),
                    child: Padding(
                      padding: const EdgeInsets.all(8),
                      child: VyronIcon(
                        VyronIcons.eye,
                        size: 18,
                        color: _obscureGrounding ? p.textMuted : p.accent,
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 10),
                VyronGlassButton(
                  width: double.infinity,
                  primary: true,
                  padding: const EdgeInsets.symmetric(vertical: 12),
                  onTap: _testingGrounding ? null : _saveAndTestGrounding,
                  child: Text(
                    _testingGrounding
                        ? 'جاري اختبار نموذج التوطين...'
                        : 'حفظ واختبار نموذج التوطين',
                  ),
                ),
                if (_groundingStatusMsg != null) ...[
                  const SizedBox(height: 10),
                  _StatusBanner(
                    message: _groundingStatusMsg!,
                    ok: _groundingStatusOk == true,
                  ),
                ],
              ],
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
                  for (final steps in const [8, 12, 16, 20]) ...[
                    _ChoiceChip(
                      label: '$steps خطوات',
                      selected: config.maxSteps == steps,
                      onTap: () => ref
                          .read(vyronConfigProvider.notifier)
                          .setMaxSteps(steps),
                    ),
                    if (steps != 20) const SizedBox(width: 6),
                  ],
                ],
              ),
            ],
          ),
        ),

        const SizedBox(height: 16),

        // 3) بطاقة محرك تحويل الصوت العربي (Native Audio / Whisper)
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.all(20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                'محرك تفريغ الصوت العربي (بعد Silero VAD)',
                style: Theme.of(context).textTheme.titleSmall?.copyWith(
                      fontWeight: FontWeight.w800,
                    ),
              ),
              const SizedBox(height: 10),
              Row(
                children: [
                  _ChoiceChip(
                    label: 'Gemini Audio',
                    selected: config.sttProvider == 'gemini_audio',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .saveSttConfig(
                          provider: 'gemini_audio',
                          baseUrl: _sttUrlCtrl.text,
                          apiKey: _sttKeyCtrl.text,
                          model: _sttModelCtrl.text,
                        ),
                  ),
                  const SizedBox(width: 8),
                  _ChoiceChip(
                    label: 'Whisper v3 Turbo',
                    selected: config.sttProvider == 'whisper_api',
                    onTap: () => ref
                        .read(vyronConfigProvider.notifier)
                        .saveSttConfig(
                          provider: 'whisper_api',
                          baseUrl: _sttUrlCtrl.text,
                          apiKey: _sttKeyCtrl.text,
                          model: _sttModelCtrl.text,
                        ),
                  ),
                ],
              ),
              if (config.sttProvider == 'whisper_api') ...[
                const SizedBox(height: 12),
                _InputBox(
                  controller: _sttUrlCtrl,
                  hint: 'https://api.groq.com/openai/v1/audio/transcriptions',
                ),
                const SizedBox(height: 8),
                _InputBox(
                  controller: _sttModelCtrl,
                  hint: 'whisper-large-v3-turbo',
                ),
                const SizedBox(height: 8),
                _InputBox(
                  controller: _sttKeyCtrl,
                  hint: 'مفتاح API لخدمة Whisper...',
                  obscure: true,
                ),
                const SizedBox(height: 10),
                VyronGlassButton(
                  width: double.infinity,
                  padding: const EdgeInsets.symmetric(vertical: 11),
                  onTap: () {
                    FocusScope.of(context).unfocus();
                    ref.read(vyronConfigProvider.notifier).saveSttConfig(
                          provider: 'whisper_api',
                          baseUrl: _sttUrlCtrl.text,
                          apiKey: _sttKeyCtrl.text,
                          model: _sttModelCtrl.text,
                        );
                  },
                  child: const Text('حفظ إعدادات Whisper'),
                ),
              ],
            ],
          ),
        ),

        const SizedBox(height: 16),

        // 4) إعدادات الاستماع المحلي وعزل الوسائط والأمان
        VyronGlass(
          radius: 30,
          blur: 26,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 8),
          child: Column(
            children: [
              _SettingSwitchRow(
                title: 'كلمة النداء المحلية (0 توكن أثناء الخمول)',
                subtitle: 'كشف محلي عبر openWakeWord قبل فتح Silero VAD وتركيز الصوت',
                value: config.wakeWordEnabled,
                onChanged: (v) => ref
                    .read(vyronConfigProvider.notifier)
                    .setWakeWordEnabled(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'الاستماع المستمر بدون لمس',
                subtitle: 'مراقبة صوتية محلية مستمرة عبر AudioRecord وRing Buffer',
                value: config.autoListen,
                onChanged: (v) =>
                    ref.read(vyronConfigProvider.notifier).setAutoListen(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'عزل صوت الوسائط بـ AudioFocus',
                subtitle: 'إيقاف/خفض صوت تيك توك ويوتيوب لحظياً عند سماع كلمة النداء فقط',
                value: config.mediaProtection,
                onChanged: (v) => ref
                    .read(vyronConfigProvider.notifier)
                    .setMediaProtection(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'درع الأمان التفاعلي',
                subtitle: 'إيقاف مؤقت وطلب تأكيد قبل الإرسال أو الحذف أو الدفع أو الاتصال',
                value: config.riskGate,
                onChanged: (v) =>
                    ref.read(vyronConfigProvider.notifier).setRiskGate(v),
              ),
              Divider(color: p.borderSubtle, height: 1),
              _SettingSwitchRow(
                title: 'الرد الصوتي المختصر',
                subtitle: 'تأكيد صوتي موجز عند اكتمال المهمة أو طلب التدخل',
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

class _InputBox extends StatelessWidget {
  final TextEditingController controller;
  final String hint;
  final bool obscure;
  final Widget? trailing;

  const _InputBox({
    required this.controller,
    required this.hint,
    this.obscure = false,
    this.trailing,
  });

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    return Container(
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
              controller: controller,
              obscureText: obscure,
              textDirection: TextDirection.ltr,
              style: Theme.of(context).textTheme.bodySmall,
              decoration: InputDecoration(
                hintText: hint,
                hintStyle: TextStyle(color: p.textMuted),
                border: InputBorder.none,
              ),
            ),
          ),
          if (trailing != null) trailing!,
        ],
      ),
    );
  }
}

class _StatusBanner extends StatelessWidget {
  final String message;
  final bool ok;

  const _StatusBanner({required this.message, required this.ok});

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final color = ok ? p.accent : const Color(0xFFDC2626);
    return VyronGlass(
      radius: 18,
      blur: 14,
      elevated: false,
      tintColor: color,
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
      child: Text(
        message,
        style: Theme.of(context).textTheme.bodySmall?.copyWith(
              color: color,
              fontWeight: FontWeight.w700,
              height: 1.45,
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
