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
    var isExecutingCommand: Boolean = false

    @Volatile
    var pendingSensitiveTarget: String? = null

    @Volatile
    var onExecutionStateChanged: ((Boolean) -> Unit)? = null

    fun setExecuting(executing: Boolean) {
        isExecutingCommand = executing
        mainHandler.post {
            onExecutionStateChanged?.invoke(executing)
        }
    }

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
