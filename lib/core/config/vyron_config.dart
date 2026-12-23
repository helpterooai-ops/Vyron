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
        id: map['id']?.toString() ??
            DateTime.now().millisecondsSinceEpoch.toString(),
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
  final bool apiVerified;
  final String providerMode; // 'unified' | 'dual'
  final String groundingBaseUrl;
  final String groundingApiKey;
  final String groundingModel;
  final bool groundingVerified;
  final bool wakeWordEnabled;
  final String sttProvider; // 'gemini_audio' | 'whisper_api'
  final String sttBaseUrl;
  final String sttApiKey;
  final String sttModel;
  final int maxSteps;
  final bool mediaProtection;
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
    this.apiVerified = false,
    this.providerMode = 'unified',
    this.groundingBaseUrl = 'https://openrouter.ai/api/v1',
    this.groundingApiKey = '',
    this.groundingModel = 'bytedance/ui-tars-1.5-7b',
    this.groundingVerified = false,
    this.wakeWordEnabled = true,
    this.sttProvider = 'gemini_audio',
    this.sttBaseUrl = 'https://api.groq.com/openai/v1/audio/transcriptions',
    this.sttApiKey = '',
    this.sttModel = 'whisper-large-v3-turbo',
    this.maxSteps = 12,
    this.mediaProtection = true,
    this.riskGate = true,
    this.whisperMode = true,
    this.autoListen = true,
    this.activeModel = '',
    this.totalTokens = 0,
    this.totalCalls = 0,
    this.routines = const [],
    this.logs = const [],
  });

  bool get hasApiKey => geminiApiKey.trim().isNotEmpty;

  // للتوافق مع بطاقة الحالة في الشاشة الرئيسية
  String get aiMode => providerMode;

  Map<String, dynamic> toNativePayload() => {
        'apiKey': geminiApiKey.trim(),
        'providerMode': providerMode,
        'groundingBaseUrl': groundingBaseUrl.trim(),
        'groundingApiKey': groundingApiKey.trim(),
        'groundingModel': groundingModel.trim(),
        'wakeWordEnabled': wakeWordEnabled,
        'sttProvider': sttProvider,
        'sttBaseUrl': sttBaseUrl.trim(),
        'sttApiKey': sttApiKey.trim(),
        'sttModel': sttModel.trim(),
        'maxSteps': maxSteps,
        'mediaProtection': mediaProtection,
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
    bool? apiVerified,
    String? providerMode,
    String? groundingBaseUrl,
    String? groundingApiKey,
    String? groundingModel,
    bool? groundingVerified,
    bool? wakeWordEnabled,
    String? sttProvider,
    String? sttBaseUrl,
    String? sttApiKey,
    String? sttModel,
    int? maxSteps,
    bool? mediaProtection,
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
      apiVerified: apiVerified ?? this.apiVerified,
      providerMode: providerMode ?? this.providerMode,
      groundingBaseUrl: groundingBaseUrl ?? this.groundingBaseUrl,
      groundingApiKey: groundingApiKey ?? this.groundingApiKey,
      groundingModel: groundingModel ?? this.groundingModel,
      groundingVerified: groundingVerified ?? this.groundingVerified,
      wakeWordEnabled: wakeWordEnabled ?? this.wakeWordEnabled,
      sttProvider: sttProvider ?? this.sttProvider,
      sttBaseUrl: sttBaseUrl ?? this.sttBaseUrl,
      sttApiKey: sttApiKey ?? this.sttApiKey,
      sttModel: sttModel ?? this.sttModel,
      maxSteps: maxSteps ?? this.maxSteps,
      mediaProtection: mediaProtection ?? this.mediaProtection,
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
  static const _kApiVerified = 'vyron_api_verified';
  static const _kProviderMode = 'vyron_provider_mode';
  static const _kGroundingBaseUrl = 'vyron_grounding_base_url';
  static const _kGroundingApiKey = 'vyron_grounding_api_key';
  static const _kGroundingModel = 'vyron_grounding_model';
  static const _kGroundingVerified = 'vyron_grounding_verified';
  static const _kWakeWord = 'vyron_wake_word_enabled';
  static const _kSttProvider = 'vyron_stt_provider';
  static const _kSttBaseUrl = 'vyron_stt_base_url';
  static const _kSttApiKey = 'vyron_stt_api_key';
  static const _kSttModel = 'vyron_stt_model';
  static const _kMaxSteps = 'vyron_max_steps';
  static const _kMediaProtection = 'vyron_media_protection';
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
      apiVerified: prefs.getBool(_kApiVerified) ?? false,
      providerMode: prefs.getString(_kProviderMode) ?? 'unified',
      groundingBaseUrl:
          prefs.getString(_kGroundingBaseUrl) ?? 'https://openrouter.ai/api/v1',
      groundingApiKey: prefs.getString(_kGroundingApiKey) ?? '',
      groundingModel:
          prefs.getString(_kGroundingModel) ?? 'bytedance/ui-tars-1.5-7b',
      groundingVerified: prefs.getBool(_kGroundingVerified) ?? false,
      wakeWordEnabled: prefs.getBool(_kWakeWord) ?? true,
      sttProvider: prefs.getString(_kSttProvider) ?? 'gemini_audio',
      sttBaseUrl: prefs.getString(_kSttBaseUrl) ??
          'https://api.groq.com/openai/v1/audio/transcriptions',
      sttApiKey: prefs.getString(_kSttApiKey) ?? '',
      sttModel: prefs.getString(_kSttModel) ?? 'whisper-large-v3-turbo',
      maxSteps: prefs.getInt(_kMaxSteps) ?? 12,
      mediaProtection: prefs.getBool(_kMediaProtection) ?? true,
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
    await prefs.setBool(_kApiVerified, state.apiVerified);
    await prefs.setString(_kProviderMode, state.providerMode);
    await prefs.setString(_kGroundingBaseUrl, state.groundingBaseUrl);
    await prefs.setString(_kGroundingApiKey, state.groundingApiKey);
    await prefs.setString(_kGroundingModel, state.groundingModel);
    await prefs.setBool(_kGroundingVerified, state.groundingVerified);
    await prefs.setBool(_kWakeWord, state.wakeWordEnabled);
    await prefs.setString(_kSttProvider, state.sttProvider);
    await prefs.setString(_kSttBaseUrl, state.sttBaseUrl);
    await prefs.setString(_kSttApiKey, state.sttApiKey);
    await prefs.setString(_kSttModel, state.sttModel);
    await prefs.setInt(_kMaxSteps, state.maxSteps);
    await prefs.setBool(_kMediaProtection, state.mediaProtection);
    await prefs.setBool(_kRiskGate, state.riskGate);
    await prefs.setBool(_kWhisper, state.whisperMode);
    await prefs.setBool(_kAutoListen, state.autoListen);
    await prefs.setString(
      _kRoutines,
      jsonEncode(state.routines.map((r) => r.toMap()).toList()),
    );
    await VyronBridge.updateConfig(state.toNativePayload());
  }

  Future<VyronApiTestResult> saveAndTestApiKey(String key) async {
    final trimmed = key.trim();
    state = state.copyWith(geminiApiKey: trimmed, apiVerified: false);
    await _persistAndSync();

    if (trimmed.isEmpty) {
      return const VyronApiTestResult(
        ok: false,
        message: 'تم مسح مفتاح Gemini',
      );
    }

    final result = await VyronBridge.testApiKey(trimmed);
    final stats = await VyronBridge.getAiStats();

    state = state.copyWith(
      apiVerified: result.ok,
      activeModel: result.model.isNotEmpty ? result.model : stats.activeModel,
      totalTokens: stats.totalTokens,
      totalCalls: stats.totalCalls,
    );
    await _persistAndSync();
    return result;
  }

  Future<VyronApiTestResult> saveAndTestGrounding({
    required String baseUrl,
    required String apiKey,
    required String model,
  }) async {
    state = state.copyWith(
      groundingBaseUrl: baseUrl.trim(),
      groundingApiKey: apiKey.trim(),
      groundingModel: model.trim(),
      groundingVerified: false,
    );
    await _persistAndSync();

    final result = await VyronBridge.testGroundingProvider(
      baseUrl: baseUrl.trim(),
      apiKey: apiKey.trim(),
      model: model.trim(),
    );
    state = state.copyWith(groundingVerified: result.ok);
    await _persistAndSync();
    return result;
  }

  Future<void> setProviderMode(String mode) async {
    state = state.copyWith(providerMode: mode == 'dual' ? 'dual' : 'unified');
    await _persistAndSync();
  }

  Future<void> saveSttConfig({
    required String provider,
    required String baseUrl,
    required String apiKey,
    required String model,
  }) async {
    state = state.copyWith(
      sttProvider: provider,
      sttBaseUrl: baseUrl.trim(),
      sttApiKey: apiKey.trim(),
      sttModel: model.trim(),
    );
    await _persistAndSync();
  }

  Future<void> setWakeWordEnabled(bool value) async {
    state = state.copyWith(wakeWordEnabled: value);
    await _persistAndSync();
  }

  Future<void> setMaxSteps(int steps) async {
    state = state.copyWith(maxSteps: steps);
    await _persistAndSync();
  }

  Future<void> setMediaProtection(bool value) async {
    state = state.copyWith(mediaProtection: value);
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
    final nextModel = event.model.isNotEmpty ? event.model : state.activeModel;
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

  Future<void> resetTokens() async {
    await VyronBridge.resetTokenStats();
    state = state.copyWith(totalTokens: 0, totalCalls: 0);
  }
}

final vyronConfigProvider =
    NotifierProvider<VyronConfigNotifier, VyronConfigState>(
  VyronConfigNotifier.new,
);
