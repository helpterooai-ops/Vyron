import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import '../../core/bridge/vyron_bridge.dart';
import '../../core/config/vyron_config.dart';
import '../../core/theme/vyron_theme.dart';
import '../../core/widgets/vyron_glass.dart';
import '../../core/widgets/vyron_icons.dart';

class RoutinesTab extends ConsumerStatefulWidget {
  final ValueChanged<String> onCommandDispatched;

  const RoutinesTab({
    super.key,
    required this.onCommandDispatched,
  });

  @override
  ConsumerState<RoutinesTab> createState() => _RoutinesTabState();
}

class _RoutinesTabState extends ConsumerState<RoutinesTab> {
  int _section = 0; // 0 = اختصاراتي الصوتية، 1 = السجل الحي

  Future<void> _showAddRoutineSheet() async {
    final triggerCtrl = TextEditingController();
    final instructionCtrl = TextEditingController();

    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) {
        final p = VyronPalette.of(ctx);
        final bottomInset = MediaQuery.of(ctx).viewInsets.bottom;

        return Padding(
          padding: EdgeInsets.fromLTRB(16, 16, 16, bottomInset + 20),
          child: VyronGlass(
            radius: 32,
            blur: 32,
            padding: const EdgeInsets.all(22),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    Text(
                      'إضافة اختصار صوتي جديد',
                      style: Theme.of(ctx).textTheme.titleMedium?.copyWith(
                            fontWeight: FontWeight.w800,
                          ),
                    ),
                    GestureDetector(
                      onTap: () => Navigator.of(ctx).pop(),
                      child: VyronIcon(
                        VyronIcons.close,
                        size: 20,
                        color: p.textSecondary,
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                Text(
                  'عندما تنطق عبارة التفعيل في أي مكان بالهاتف، ينفّذ ڤايرون المهمة المركّبة تلقائياً.',
                  style: Theme.of(ctx).textTheme.bodySmall?.copyWith(
                        color: p.textSecondary,
                        height: 1.5,
                      ),
                ),
                const SizedBox(height: 18),
                Text(
                  'عبارة التفعيل الصوتية',
                  style: Theme.of(ctx).textTheme.labelLarge?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                ),
                const SizedBox(height: 8),
                _GlassTextField(
                  controller: triggerCtrl,
                  hint: 'مثال: أخبار اليوم أو وضع التركيز',
                ),
                const SizedBox(height: 14),
                Text(
                  'المهمة التي ينفّذها ڤايرون',
                  style: Theme.of(ctx).textTheme.labelLarge?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                ),
                const SizedBox(height: 8),
                _GlassTextField(
                  controller: instructionCtrl,
                  hint: 'مثال: افتح جوجل كروم وابحث عن أسعار العملات اليوم',
                  maxLines: 3,
                ),
                const SizedBox(height: 20),
                VyronGlassButton(
                  width: double.infinity,
                  primary: true,
                  padding: const EdgeInsets.symmetric(vertical: 15),
                  onTap: () async {
                    if (triggerCtrl.text.trim().isEmpty ||
                        instructionCtrl.text.trim().isEmpty) {
                      return;
                    }
                    await ref.read(vyronConfigProvider.notifier).addRoutine(
                          triggerCtrl.text,
                          instructionCtrl.text,
                        );
                    if (ctx.mounted) Navigator.of(ctx).pop();
                  },
                  child: const Text('حفظ الاختصار الصوتي'),
                ),
              ],
            ),
          ),
        );
      },
    );

    triggerCtrl.dispose();
    instructionCtrl.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    final config = ref.watch(vyronConfigProvider);

    return ListView(
      padding: const EdgeInsets.fromLTRB(22, 18, 22, 128),
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'الاختصارات والسجل',
                    style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                          fontWeight: FontWeight.w800,
                        ),
                  ),
                  const SizedBox(height: 4),
                  Text(
                    'اربط عباراتك الصوتية بمهام متعددة الخطوات وتابع نشاط الوكيل.',
                    style: Theme.of(context)
                        .textTheme
                        .bodySmall
                        ?.copyWith(color: p.textSecondary),
                  ),
                ],
              ),
            ),
            if (_section == 0)
              VyronGlassButton(
                primary: true,
                padding: const EdgeInsets.all(12),
                onTap: _showAddRoutineSheet,
                child: const VyronIcon(VyronIcons.plus, size: 19),
              ),
          ],
        ),

        const SizedBox(height: 18),

        // مبدّل داخلي بين الاختصارات الصوتية والسجل الحي
        VyronGlass(
          radius: 999,
          blur: 24,
          elevated: false,
          padding: const EdgeInsets.all(5),
          child: Row(
            children: [
              _SegmentPill(
                label: 'اختصاراتي الصوتية',
                icon: VyronIcons.skills,
                selected: _section == 0,
                onTap: () => setState(() => _section = 0),
              ),
              _SegmentPill(
                label: 'السجل الحي',
                icon: VyronIcons.history,
                selected: _section == 1,
                onTap: () => setState(() => _section = 1),
              ),
            ],
          ),
        ),

        const SizedBox(height: 18),

        if (_section == 0) ...[
          if (config.routines.isEmpty)
            VyronGlass(
              radius: 28,
              blur: 24,
              padding: const EdgeInsets.all(28),
              child: Column(
                children: [
                  VyronIcon(VyronIcons.skills, size: 32, color: p.textMuted),
                  const SizedBox(height: 12),
                  Text(
                    'لا توجد اختصارات صوتية بعد',
                    style: Theme.of(context)
                        .textTheme
                        .titleSmall
                        ?.copyWith(fontWeight: FontWeight.w700),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    'أضف عبارة قصيرة لتنفيذ سلسلة مهام كاملة بصوتك من أي تطبيق.',
                    textAlign: TextAlign.center,
                    style: Theme.of(context)
                        .textTheme
                        .bodySmall
                        ?.copyWith(color: p.textSecondary),
                  ),
                ],
              ),
            )
          else
            for (final routine in config.routines) ...[
              VyronGlass(
                radius: 26,
                blur: 24,
                padding: const EdgeInsets.all(18),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Row(
                            children: [
                              VyronGlass(
                                radius: 12,
                                blur: 12,
                                elevated: false,
                                tintColor: routine.enabled ? p.accent : null,
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 10,
                                  vertical: 5,
                                ),
                                child: Text(
                                  '«${routine.trigger}»',
                                  style: Theme.of(context)
                                      .textTheme
                                      .labelLarge
                                      ?.copyWith(
                                        color: routine.enabled
                                            ? p.accent
                                            : p.textMuted,
                                        fontWeight: FontWeight.w800,
                                      ),
                                ),
                              ),
                            ],
                          ),
                        ),
                        VyronGlassSwitch(
                          value: routine.enabled,
                          onChanged: (v) => ref
                              .read(vyronConfigProvider.notifier)
                              .toggleRoutine(routine.id, v),
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    Text(
                      routine.instruction,
                      style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                            color: p.textSecondary,
                            height: 1.5,
                          ),
                    ),
                    const SizedBox(height: 14),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        VyronGlassButton(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 14,
                            vertical: 8,
                          ),
                          onTap: () {
                            widget.onCommandDispatched(routine.instruction);
                            VyronBridge.executeCommand(routine.instruction);
                          },
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              VyronIcon(
                                VyronIcons.play,
                                size: 14,
                                color: p.accent,
                              ),
                              const SizedBox(width: 6),
                              const Text(
                                'تجربة الآن',
                                style: TextStyle(fontSize: 12),
                              ),
                            ],
                          ),
                        ),
                        GestureDetector(
                          onTap: () => ref
                              .read(vyronConfigProvider.notifier)
                              .deleteRoutine(routine.id),
                          child: Padding(
                            padding: const EdgeInsets.all(8),
                            child: VyronIcon(
                              VyronIcons.trash,
                              size: 18,
                              color: p.textMuted,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 12),
            ],
        ] else ...[
          if (config.logs.isEmpty)
            VyronGlass(
              radius: 28,
              blur: 24,
              padding: const EdgeInsets.all(28),
              child: Column(
                children: [
                  VyronIcon(VyronIcons.history, size: 32, color: p.textMuted),
                  const SizedBox(height: 12),
                  Text(
                    'السجل فارغ حالياً',
                    style: Theme.of(context)
                        .textTheme
                        .titleSmall
                        ?.copyWith(fontWeight: FontWeight.w700),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    'سيظهر هنا كل أمر ينفّذه ڤايرون مع النموذج المستخدم وعدد التوكن بدقة.',
                    textAlign: TextAlign.center,
                    style: Theme.of(context)
                        .textTheme
                        .bodySmall
                        ?.copyWith(color: p.textSecondary),
                  ),
                ],
              ),
            )
          else
            for (final log in config.logs) ...[
              VyronGlass(
                radius: 22,
                blur: 22,
                padding: const EdgeInsets.all(16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      log.message,
                      style: Theme.of(context)
                          .textTheme
                          .bodyMedium
                          ?.copyWith(fontWeight: FontWeight.w600),
                    ),
                    const SizedBox(height: 8),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        Text(
                          log.tokens > 0
                              ? '${log.model} • ${log.tokens} توكن'
                              : '${log.model} • 0 توكن',
                          style: Theme.of(context)
                              .textTheme
                              .labelSmall
                              ?.copyWith(
                                color: p.accent,
                                fontWeight: FontWeight.w700,
                              ),
                        ),
                        Text(
                          '${log.timestamp.hour.toString().padLeft(2, '0')}:${log.timestamp.minute.toString().padLeft(2, '0')}',
                          style: Theme.of(context)
                              .textTheme
                              .labelSmall
                              ?.copyWith(color: p.textMuted),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 10),
            ],
        ],
      ],
    );
  }
}

class _SegmentPill extends StatelessWidget {
  final String label;
  final String icon;
  final bool selected;
  final VoidCallback onTap;

  const _SegmentPill({
    required this.label,
    required this.icon,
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
          height: 42,
          child: Stack(
            alignment: Alignment.center,
            children: [
              if (selected) const Positioned.fill(child: VyronGlassActivePill()),
              Row(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  VyronIcon(
                    icon,
                    size: 16,
                    color: selected ? p.accent : p.textSecondary,
                  ),
                  const SizedBox(width: 6),
                  Text(
                    label,
                    style: Theme.of(context).textTheme.labelMedium?.copyWith(
                          color: selected ? p.accent : p.textSecondary,
                          fontWeight:
                              selected ? FontWeight.w800 : FontWeight.w600,
                        ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _GlassTextField extends StatelessWidget {
  final TextEditingController controller;
  final String hint;
  final int maxLines;

  const _GlassTextField({
    required this.controller,
    required this.hint,
    this.maxLines = 1,
  });

  @override
  Widget build(BuildContext context) {
    final p = VyronPalette.of(context);
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
      decoration: BoxDecoration(
        color: p.isDark
            ? Colors.white.withAlpha(14)
            : Colors.white.withAlpha(155),
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: p.borderHighlight, width: 1),
      ),
      child: TextField(
        controller: controller,
        maxLines: maxLines,
        style: Theme.of(context).textTheme.bodyMedium,
        decoration: InputDecoration(
          hintText: hint,
          hintStyle: TextStyle(color: p.textMuted, fontSize: 13),
          border: InputBorder.none,
        ),
      ),
    );
  }
}
