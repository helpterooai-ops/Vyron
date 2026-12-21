package com.vyron.vyron

import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.EventChannel

object VyronEventBus {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var eventSink: EventChannel.EventSink? = null

    @Volatile
    var isOverlayRunning: Boolean = false

    @Volatile
    var riskGateEnabled: Boolean = true

    @Volatile
    var whisperModeEnabled: Boolean = true

    @Volatile
    var pendingSensitiveCommand: String? = null

    fun emit(type: String, message: String, running: Boolean = isOverlayRunning) {
        mainHandler.post {
            eventSink?.success(
                mapOf(
                    "type" to type,
                    "message" to message,
                    "running" to running
                )
            )
        }
    }
}
