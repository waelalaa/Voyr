package com.example.tripvalue

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.os.Handler
import android.os.Looper
import com.example.tripvalue.security.SecurityDiagnostics
import com.example.tripvalue.security.SecurityGuard
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import com.example.tripvalue.performance.PipelinePerformanceSnapshot

class MainActivity : FlutterActivity() {

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // Background security checks — never blocks UI or accessibility pipeline.
        SecurityGuard.initialize(applicationContext)
    }

    companion object {
        private const val OCR_CHANNEL = "com.tripvalue.app/ocr_monitor"
        private const val RIDE_EVENTS_CHANNEL = "com.tripvalue.app/ride_events"
        private const val SCREEN_CAPTURE_REQUEST_CODE = 7788
        private var pendingResult: MethodChannel.Result? = null
        private var rideEventSink: EventChannel.EventSink? = null
        private val queuedRideEvents = mutableListOf<Map<String, Any?>>()

        private val mainHandler = Handler(Looper.getMainLooper())

        fun sendRideData(data: Map<String, Any?>) {
            mainHandler.post {
                val sink = rideEventSink
                if (sink == null) {
                    queuedRideEvents.add(data)
                } else {
                    sink.success(data)
                }
            }
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        EventChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            RIDE_EVENTS_CHANNEL
        ).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                rideEventSink = events
                if (events != null && queuedRideEvents.isNotEmpty()) {
                    queuedRideEvents.forEach(events::success)
                    queuedRideEvents.clear()
                }
            }

            override fun onCancel(arguments: Any?) {
                rideEventSink = null
            }
        })

        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            OCR_CHANNEL
        ).setMethodCallHandler { call, result ->
            when (call.method) {
                "startMonitor" -> {
                    val manager =
                        getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

                    pendingResult = result

                    startActivityForResult(
                        manager.createScreenCaptureIntent(),
                        SCREEN_CAPTURE_REQUEST_CODE
                    )
                }

                "stopMonitor" -> {
                    stopService(Intent(this, OcrCaptureService::class.java))
                    result.success(true)
                }

                "getMonitorStatus" -> {
                    result.success(isOcrMonitorRunning())
                }

                "isAccessibilityEnabled" -> {
                    result.success(isTripValueAccessibilityEnabled())
                }

                "getAcceptanceDiagnostics" -> {
                    AcceptanceDiagnostics.appendSecurityReport(
                        this,
                        SecurityDiagnostics.collect(this),
                    )
                    result.success(AcceptanceDiagnostics.read(this))
                }

                "getPerformanceSnapshot" -> {
                    result.success(PipelinePerformanceSnapshot.collect(this))
                }

                "clearAcceptanceDiagnostics" -> {
                    AcceptanceDiagnostics.clear(this)
                    result.success(true)
                }

                "getPendingAcceptedRides" -> {
                    result.success(DurableRideEventStore.pending(this))
                }

                "ackAcceptedRide" -> {
                    val eventId = call.argument<String>("eventId").orEmpty()
                    DurableRideEventStore.acknowledge(this, eventId)
                    result.success(true)
                }

                "openUberDriver" -> {
                    val launchIntent = packageManager
                        .getLaunchIntentForPackage("com.ubercab.driver")

                    if (launchIntent == null) {
                        result.success(false)
                    } else {
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        startActivity(launchIntent)
                        result.success(true)
                    }
                }

                "openOverlaySettings" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    }
                    result.success(true)
                }

                "canDrawOverlay" -> {
                    val canDraw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        Settings.canDrawOverlays(this)
                    } else {
                        true
                    }
                    result.success(canDraw)
                }

                else -> result.notImplemented()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun isOcrMonitorRunning(): Boolean {
        val manager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == OcrCaptureService::class.java.name
        }
    }

    private fun isTripValueAccessibilityEnabled(): Boolean {
        val manager =
            getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        return manager
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { service ->
                service.resolveInfo.serviceInfo.packageName == packageName &&
                    service.resolveInfo.serviceInfo.name ==
                    MyAccessibilityService::class.java.name
            }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == SCREEN_CAPTURE_REQUEST_CODE) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                val serviceIntent = Intent(this, OcrCaptureService::class.java).apply {
                    putExtra("resultCode", resultCode)
                    putExtra("data", data)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }

                pendingResult?.success(true)
            } else {
                pendingResult?.success(false)
            }

            pendingResult = null
        }
    }
}
