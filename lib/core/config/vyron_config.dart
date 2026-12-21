import 'dart:convert';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../bridge/vyron_bridge.dart';

class VoiceRoutine {
  final String id;
  final String trigger;
  final String instruction;
  final bool enabled;

  const VoiceRoutine({
    required this.id,
    required this.trigger,
    required this.instruction,
    this.enabled = true,
  });

  VoiceRoutine copyWith({
    String? trigger,
    String? instruction,
    bool? enabled,
  }) {
    return VoiceRoutine(
      id: id,
      trigger: trigger ?? this.trigger,
      instruction: instruction ?? this.instruction,
      enabled: enabled ?? this.enabled,
    );
  }

  Map<String, dynamic> toMap() => {
        'id': id,
        'trigger': trigger,
        'instruction': instruction,
        'enabled': enabled,
      };

  factory VoiceRoutine.fromMap(Map<String, dynamic> map) => VoiceRoutine(
        id: map['id']?.toString() ?? DateTime.now().millisecondsSinceEpoch.toString(),
        trigger: map['trigger']?.toString() ?? '',
        instruction: map['instruction']?.toString() ?? '',
        enabled: map['enabled'] != false,
      );
}

class AgentLogEntry {
  final String message;
  final String model;
  final int tokens;
  final DateTime timestamp;

  const AgentLogEntry({
    required this.message,
    required this.model,
    required this.tokens,
    required this.timestamp,
  });
}

class VyronConfigState {
  final String geminiApiKey;
  final String aiMode; // 'hybrid' | 'ai_only' | 'local_only'
  final int maxSteps;
  final String typingSpeed; // 'normal' | 'fast' | 'ultra'
  final bool riskGate;
  final bool whisperMode;
  final bool autoListen;
  final String activeModel;
  final int totalTokens;
  final int totalCalls;
  final List<VoiceRoutine> routines;
  final List<AgentLogEntry> logs;

  const VyronConfigState({
    this.geminiApiKey = '',
    this.aiMode = 'hybrid',
    this.maxSteps = 10,
    this.typingSpeed = 'fast',
    this.riskGate = true,
    this.whisperMode = true,
    this.autoListen = true,
    this.activeModel = 'gemini-2.5-flash-lite',
    this.totalTokens = 0,
    this.totalCalls = 0,
    this.routines = const [],
    this.logs = const [],
  });

  bool get hasApiKey => geminiApiKey.trim().isNotEmpty;

  static const List<String> modelCascade = [
    'gemini-2.5-flash-lite',
    'gemini-2.5-flash',
    'gemini-2.0-flash-lite',
    'gemini-2.0-flash',
  ];

  Map<String, dynamic> toNativePayload() => {
        'apiKey': geminiApiKey.trim(),
        'aiMode': aiMode,
        'maxSteps': maxSteps,
        'typingSpeed': typingSpeed,
        'riskGate': riskGate,
        'whisperMode': whisperMode,
        'autoListen': autoListen,
        'routinesJson': jsonEncode(
          routines
              .where((r) => r.enabled && r.trigger.trim().isNotEmpty)
              .map((r) => {
                    'trigger': r.trigger.trim(),
                    'instruction': r.instruction.trim(),
                  })
              .toList(),
        ),
      };

  VyronConfigState copyWith({
    String? geminiApiKey,
    String? aiMode,
    int? maxSteps,
    String? typingSpeed,
    bool? riskGate,
    bool? whisperMode,
    bool? autoListen,
    String? activeModel,
    int? totalTokens,
    int? totalCalls,
    List<VoiceRoutine>? routines,
    List<AgentLogEntry>? logs,
  }) {
    return VyronConfigState(
      geminiApiKey: geminiApiKey ?? this.geminiApiKey,
      aiMode: aiMode ?? this.aiMode,
      maxSteps: maxSteps ?? this.maxSteps,
      typingSpeed: typingSpeed ?? this.typingSpeed,
      riskGate: riskGate ?? this.riskGate,
      whisperMode: whisperMode ?? this.whisperMode,
      autoListen: autoListen ?? this.autoListen,
      activeModel: activeModel ?? this.activeModel,
      totalTokens: totalTokens ?? this.totalTokens,
      totalCalls: totalCalls ?? this.totalCalls,
      routines: routines ?? this.routines,
      logs: logs ?? this.logs,
    );
  }
}

class VyronConfigNotifier extends Notifier<VyronConfigState> {
  static const _kApiKey = 'vyron_gemini_api_key';
  static const _kAiMode = 'vyron_ai_mode';
  static const _kMaxSteps = 'vyron_max_steps';
  static const _kTypingSpeed = 'vyron_typing_speed';
  static const _kRiskGate = 'vyron_risk_gate';
  static const _kWhisper = 'vyron_whisper_mode';
  static const _kAutoListen = 'vyron_auto_listen';
  static const _kRoutines = 'vyron_voice_routines';

  static final List<VoiceRoutine> _defaultRoutines = [
    const VoiceRoutine(
      id: 'r_news',
      trigger: 'أخبار اليوم',
      instruction: 'افتح جوجل كروم وابحث عن آخر الأخبار اليوم',
    ),
    const VoiceRoutine(
      id: 'r_tiktok',
      trigger: 'وقتي الترفيهي',
      instruction: 'افتح تيك توك',
    ),
    const VoiceRoutine(
      id: 'r_comment',
      trigger: 'تعليق تشجيعي',
      instruction: 'ادخل التعليقات واكتب تعليق ما شاء الله مبدع استمر',
    ),
  ];

  @override
  VyronConfigState build() {
    _loadFromDisk();
    return VyronConfigState(routines: _defaultRoutines);
  }

  Future<void> _loadFromDisk() async {
    final prefs = await SharedPreferences.getInstance();
    final savedRoutinesRaw = prefs.getString(_kRoutines);
    List<VoiceRoutine> loadedRoutines = _defaultRoutines;

    if (savedRoutinesRaw != null && savedRoutinesRaw.isNotEmpty) {
      try {
        final decoded = jsonDecode(savedRoutinesRaw);
        if (decoded is List) {
          loadedRoutines = decoded
              .whereType()
              .map(
                (m) => VoiceRoutine.fromMap(
                  m.map((k, v) => MapEntry(k.toString(), v)),
                ),
              )
              .toList();
        }
      } catch (_) {}
    }

    final stats = await VyronBridge.getAiStats();

    state = state.copyWith(
      geminiApiKey: prefs.getString(_kApiKey) ?? '',
      aiMode: prefs.getString(_kAiMode) ?? 'hybrid',
      maxSteps: prefs.getInt(_kMaxSteps) ?? 10,
      typingSpeed: prefs.getString(_kTypingSpeed) ?? 'fast',
      riskGate: prefs.getBool(_kRiskGate) ?? true,
      whisperMode: prefs.getBool(_kWhisper) ?? true,
      autoListen: prefs.getBool(_kAutoListen) ?? true,
      activeModel: stats.activeModel,
      totalTokens: stats.totalTokens,
      totalCalls: stats.totalCalls,
      routines: loadedRoutines,
    );

    await VyronBridge.updateConfig(state.toNativePayload());
  }

  Future<void> _persistAndSync() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(_kApiKey, state.geminiApiKey);
    await prefs.setString(_kAiMode, state.aiMode);
    await prefs.setInt(_kMaxSteps, state.maxSteps);
    await prefs.setString(_kTypingSpeed, state.typingSpeed);
    await prefs.setBool(_kRiskGate, state.riskGate);
    await prefs.setBool(_kWhisper, state.whisperMode);
    await prefs.setBool(_kAutoListen, state.autoListen);
    await prefs.setString(
      _kRoutines,
      jsonEncode(state.routines.map((r) => r.toMap()).toList()),
    );
    await VyronBridge.updateConfig(state.toNativePayload());
  }

  Future<void> setGeminiApiKey(String key) async {
    state = state.copyWith(geminiApiKey: key.trim());
    await _persistAndSync();
  }

  Future<void> setAiMode(String mode) async {
    state = state.copyWith(aiMode: mode);
    await _persistAndSync();
  }

  Future<void> setMaxSteps(int steps) async {
    state = state.copyWith(maxSteps: steps);
    await _persistAndSync();
  }

  Future<void> setTypingSpeed(String speed) async {
    state = state.copyWith(typingSpeed: speed);
    await _persistAndSync();
  }

  Future<void> setRiskGate(bool value) async {
    state = state.copyWith(riskGate: value);
    await _persistAndSync();
  }

  Future<void> setWhisperMode(bool value) async {
    state = state.copyWith(whisperMode: value);
    await _persistAndSync();
  }

  Future<void> setAutoListen(bool value) async {
    state = state.copyWith(autoListen: value);
    await _persistAndSync();
  }

  Future<void> addRoutine(String trigger, String instruction) async {
    final cleanTrigger = trigger.trim();
    final cleanInstruction = instruction.trim();
    if (cleanTrigger.isEmpty || cleanInstruction.isEmpty) return;

    final item = VoiceRoutine(
      id: DateTime.now().millisecondsSinceEpoch.toString(),
      trigger: cleanTrigger,
      instruction: cleanInstruction,
    );
    state = state.copyWith(routines: [item, ...state.routines]);
    await _persistAndSync();
  }

  Future<void> toggleRoutine(String id, bool enabled) async {
    final updated = state.routines
        .map((r) => r.id == id ? r.copyWith(enabled: enabled) : r)
        .toList();
    state = state.copyWith(routines: updated);
    await _persistAndSync();
  }

  Future<void> deleteRoutine(String id) async {
    final updated = state.routines.where((r) => r.id != id).toList();
    state = state.copyWith(routines: updated);
    await _persistAndSync();
  }

  void recordEvent(VyronEvent event) {
    final nextModel =
        event.model.isNotEmpty ? event.model : state.activeModel;
    final nextTokens =
        event.tokens > 0 ? state.totalTokens + event.tokens : state.totalTokens;
    final nextCalls = event.tokens > 0 ? state.totalCalls + 1 : state.totalCalls;

    List<AgentLogEntry> nextLogs = state.logs;
    if (event.message.isNotEmpty && event.type != 'service_state') {
      final entry = AgentLogEntry(
        message: event.message,
        model: event.model.isNotEmpty ? event.model : 'محلي',
        tokens: event.tokens,
        timestamp: DateTime.now(),
      );
      nextLogs = [entry, ...state.logs].take(40).toList();
    }

    state = state.copyWith(
      activeModel: nextModel,
      totalTokens: nextTokens,
      totalCalls: nextCalls,
      logs: nextLogs,
    );
  }

  Future<void> refreshAiStats() async {
    final stats = await VyronBridge.getAiStats();
    state = state.copyWith(
      activeModel: stats.activeModel,
      totalTokens: stats.totalTokens,
      totalCalls: stats.totalCalls,
    );
  }

  Future<void> resetTokens() async {
    await VyronBridge.resetTokenStats();
    state = state.copyWith(totalTokens: 0, totalCalls: 0);
  }
}

final vyronConfigProvider =
    NotifierProvider<VyronConfigNotifier, VyronConfigState>(
  VyronConfigNotifier.new,
);
