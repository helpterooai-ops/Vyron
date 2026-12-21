package com.vyron.vyron

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

class MainActivity : FlutterActivity() {

    private val methodChannelName = "com.vyron/agent"
    private val eventChannelName = "com.vyron/events"
    private val micRequestCode = 7701

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private var pendingMicResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        VyronEventBus.loadPersisted(this)

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, eventChannelName)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    VyronEventBus.eventSink = events
                }

                override fun onCancel(arguments: Any?) {
                    VyronEventBus.eventSink = null
                }
            })

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, methodChannelName)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "checkPermissions" -> {
                        result.success(
                            mapOf(
                                "accessibility" to isAccessibilityEnabled(),
                                "overlay" to canDrawOverlays(),
                                "microphone" to hasMicPermission()
                            )
                        )
                    }
                    "openAccessibilitySettings" -> {
                        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        result.success(true)
                    }
                    "openOverlaySettings" -> {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        ).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        result.success(true)
                    }
                    "requestMicrophone" -> {
                        if (hasMicPermission()) {
                            result.success(true)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            pendingMicResult = result
                            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                perms.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            requestPermissions(perms.toTypedArray(), micRequestCode)
                        } else {
                            result.success(true)
                        }
                    }
                    "isAgentRunning" -> {
                        result.success(VyronEventBus.isOverlayRunning)
                    }
                    "startAgent" -> {
                        VyronEventBus.applyConfig(this, call.arguments as? Map<*, *>)
                        if (!canDrawOverlays()) {
                            result.success(false)
                            return@setMethodCallHandler
                        }
                        val serviceIntent = Intent(this, VyronOverlayService::class.java)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(serviceIntent)
                        } else {
                            startService(serviceIntent)
                        }
                        result.success(true)
                    }
                    "stopAgent" -> {
                        stopService(Intent(this, VyronOverlayService::class.java))
                        result.success(true)
                    }
                    "updateConfig" -> {
                        VyronEventBus.applyConfig(this, call.arguments as? Map<*, *>)
                        result.success(true)
                    }
                    "testApiKey" -> {
                        val key = call.argument<String>("apiKey") ?: ""
                        bgExecutor.execute {
                            val testRes = VyronAiPlanner.testConnection(this, key)
                            mainHandler.post {
                                result.success(
                                    mapOf(
                                        "ok" to testRes.ok,
                                        "message" to testRes.message,
                                        "model" to testRes.model
                                    )
                                )
                            }
                        }
                    }
                    "getAiStats" -> {
                        VyronEventBus.loadPersisted(this)
                        result.success(
                            mapOf(
                                "tokens" to VyronEventBus.totalTokens,
                                "calls" to VyronEventBus.totalCalls,
                                "activeModel" to VyronEventBus.activeModel
                            )
                        )
                    }
                    "resetTokenStats" -> {
                        VyronEventBus.resetStats(this)
                        result.success(true)
                    }
                    "executeCommand" -> {
                        val cmd = call.argument<String>("command") ?: ""
                        val acc = VyronAccessibilityService.instance
                        if (acc != null) {
                            acc.executeCommand(cmd)
                            result.success(true)
                        } else {
                            VyronEventBus.emit("error", "فعّل صلاحية إمكانية الوصول أولاً")
                            result.success(false)
                        }
                    }
                    else -> result.notImplemented()
                }
            }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == micRequestCode) {
            pendingMicResult?.success(hasMicPermission())
            pendingMicResult = null
        }
    }

    private fun canDrawOverlays(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun hasMicPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (VyronAccessibilityService.instance != null) return true
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val expected = ComponentName(this, VyronAccessibilityService::class.java).flattenToString()
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            if (splitter.next().equals(expected, ignoreCase = true)) {
                return true
            }
        }
        return false
    }
}
