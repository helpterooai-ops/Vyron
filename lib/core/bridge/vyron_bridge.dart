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

class VyronBridge {
  static const MethodChannel _method = MethodChannel('com.vyron/agent');
  static const EventChannel _event = EventChannel('com.vyron/events');

  static Stream>? _cachedStream;

  static Stream> get events {
    if (kIsWeb) return const Stream.empty();
    _cachedStream ??= _event.receiveBroadcastStream().map((raw) {
      if (raw is Map) {
        return raw.map((k, v) => MapEntry(k.toString(), v));
      }
      return <String, dynamic>{'type': 'status', 'message': raw.toString()};
    });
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
      final res = await _method.invokeMapMethod<String, dynamic>(
        'checkPermissions',
      );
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

  static Future<bool> startAgent({
    required bool riskGate,
    required bool whisperMode,
  }) async {
    if (kIsWeb) return true;
    try {
      final started = await _method.invokeMethod<bool>('startAgent', {
        'riskGate': riskGate,
        'whisperMode': whisperMode,
      });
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

  static Future<void> updateConfig({
    required bool riskGate,
    required bool whisperMode,
  }) async {
    if (kIsWeb) return;
    try {
      await _method.invokeMethod('updateConfig', {
        'riskGate': riskGate,
        'whisperMode': whisperMode,
      });
    } catch (_) {}
  }

  static Future<void> executeCommand(String command) async {
    if (kIsWeb) return;
    try {
      await _method.invokeMethod('executeCommand', {'command': command});
    } catch (_) {}
  }
}
