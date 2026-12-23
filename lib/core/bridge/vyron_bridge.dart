import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

class VyronPermissions {
  final bool accessibility;
  final bool overlay;
  final bool microphone;

  const VyronPermissions({
    required this.accessibility,
    required this.overlay,
    required this.microphone,
  });

  bool get allGranted => accessibility && overlay && microphone;
}

class VyronEvent {
  final String type;
  final String message;
  final bool running;
  final int tokens;
  final String model;

  const VyronEvent({
    required this.type,
    required this.message,
    required this.running,
    this.tokens = 0,
    this.model = '',
  });

  factory VyronEvent.fromRaw(dynamic raw) {
    if (raw is Map) {
      final t = raw['tokens'];
      return VyronEvent(
        type: raw['type']?.toString() ?? 'status',
        message: raw['message']?.toString() ?? '',
        running: raw['running'] == true,
        tokens: t is int ? t : int.tryParse(t?.toString() ?? '0') ?? 0,
        model: raw['model']?.toString() ?? '',
      );
    }
    return VyronEvent(
      type: 'status',
      message: raw?.toString() ?? '',
      running: false,
    );
  }
}

class VyronAiStats {
  final int totalTokens;
  final int totalCalls;
  final String activeModel;

  const VyronAiStats({
    required this.totalTokens,
    required this.totalCalls,
    required this.activeModel,
  });
}

class VyronApiTestResult {
  final bool ok;
  final String message;
  final String model;

  const VyronApiTestResult({
    required this.ok,
    required this.message,
    this.model = '',
  });
}

class VyronBridge {
  static const MethodChannel _method = MethodChannel('com.vyron/agent');
  static const EventChannel _event = EventChannel('com.vyron/events');

  static Stream<VyronEvent>? _cachedStream;

  static Stream<VyronEvent> get events {
    if (kIsWeb) return const Stream.empty();
    _cachedStream ??= _event
        .receiveBroadcastStream()
        .map((raw) => VyronEvent.fromRaw(raw));
    return _cachedStream!;
  }

  static Future<VyronPermissions> checkPermissions() async {
    if (kIsWeb) {
      return const VyronPermissions(
        accessibility: false,
        overlay: false,
        microphone: false,
      );
    }
    try {
      final raw = await _method.invokeMethod('checkPermissions');
      final res = raw is Map ? raw : null;
      return VyronPermissions(
        accessibility: res?['accessibility'] == true,
        overlay: res?['overlay'] == true,
        microphone: res?['microphone'] == true,
      );
    } catch (_) {
      return const VyronPermissions(
        accessibility: false,
        overlay: false,
        microphone: false,
      );
    }
  }

  static Future<void> openAccessibilitySettings() async {
    if (kIsWeb) return;
    await _method.invokeMethod('openAccessibilitySettings');
  }

  static Future<void> openOverlaySettings() async {
    if (kIsWeb) return;
    await _method.invokeMethod('openOverlaySettings');
  }

  static Future<bool> requestMicrophone() async {
    if (kIsWeb) return true;
    try {
      final ok = await _method.invokeMethod<bool>('requestMicrophone');
      return ok == true;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> isAgentRunning() async {
    if (kIsWeb) return false;
    try {
      final running = await _method.invokeMethod<bool>('isAgentRunning');
      return running == true;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> startAgent(Map<String, dynamic> config) async {
    if (kIsWeb) return true;
    try {
      final started = await _method.invokeMethod<bool>('startAgent', config);
      return started == true;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> stopAgent() async {
    if (kIsWeb) return true;
    try {
      final stopped = await _method.invokeMethod<bool>('stopAgent');
      return stopped == true;
    } catch (_) {
      return false;
    }
  }

  static Future<void> updateConfig(Map<String, dynamic> config) async {
    if (kIsWeb) return;
    try {
      await _method.invokeMethod('updateConfig', config);
    } catch (_) {}
  }

  static Future<VyronApiTestResult> testApiKey(String apiKey) async {
    if (kIsWeb) {
      return const VyronApiTestResult(
        ok: true,
        message: 'وضع المعاينة: تم حفظ المفتاح محلياً',
      );
    }
    try {
      final raw = await _method.invokeMethod('testApiKey', {
        'apiKey': apiKey.trim(),
      });
      final map = raw is Map ? raw : null;
      return VyronApiTestResult(
        ok: map?['ok'] == true,
        message: map?['message']?.toString() ?? 'تعذّر التحقق من المفتاح',
        model: map?['model']?.toString() ?? '',
      );
    } catch (_) {
      return const VyronApiTestResult(
        ok: false,
        message: 'تعذّر الاتصال بخدمة التحقق',
      );
    }
  }

  static Future<VyronApiTestResult> testGroundingProvider({
    required String baseUrl,
    required String apiKey,
    required String model,
  }) async {
    if (kIsWeb) {
      return const VyronApiTestResult(
        ok: true,
        message: 'وضع المعاينة: تم حفظ إعدادات التوطين محلياً',
      );
    }
    try {
      final raw = await _method.invokeMethod('testGroundingProvider', {
        'baseUrl': baseUrl.trim(),
        'apiKey': apiKey.trim(),
        'model': model.trim(),
      });
      final map = raw is Map ? raw : null;
      return VyronApiTestResult(
        ok: map?['ok'] == true,
        message: map?['message']?.toString() ?? 'تعذّر الاتصال بمزوّد التوطين',
        model: map?['model']?.toString() ?? '',
      );
    } catch (_) {
      return const VyronApiTestResult(
        ok: false,
        message: 'تعذّر اختبار مزوّد التوطين',
      );
    }
  }

  static Future<VyronAiStats> getAiStats() async {
    if (kIsWeb) {
      return const VyronAiStats(
        totalTokens: 0,
        totalCalls: 0,
        activeModel: '',
      );
    }
    try {
      final raw = await _method.invokeMethod('getAiStats');
      final map = raw is Map ? raw : null;
      return VyronAiStats(
        totalTokens: (map?['tokens'] as num?)?.toInt() ?? 0,
        totalCalls: (map?['calls'] as num?)?.toInt() ?? 0,
        activeModel: map?['activeModel']?.toString() ?? '',
      );
    } catch (_) {
      return const VyronAiStats(
        totalTokens: 0,
        totalCalls: 0,
        activeModel: '',
      );
    }
  }

  static Future<void> resetTokenStats() async {
    if (kIsWeb) return;
    try {
      await _method.invokeMethod('resetTokenStats');
    } catch (_) {}
  }

  static Future<void> executeCommand(String command) async {
    if (kIsWeb) return;
    try {
      await _method.invokeMethod('executeCommand', {'command': command});
    } catch (_) {}
  }

  static Future<void> cancelTask() async {
    if (kIsWeb) return;
    try {
      await _method.invokeMethod('cancelTask');
    } catch (_) {}
  }
}
