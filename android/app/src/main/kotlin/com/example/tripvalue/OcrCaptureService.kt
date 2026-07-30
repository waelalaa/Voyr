package com.example.tripvalue

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.tripvalue.accessibility.AccessibilityNodeReader
import com.example.tripvalue.detection.AccessibilityParser
import com.example.tripvalue.detection.DeviceProfile
import com.example.tripvalue.detection.RideDetectionCoordinator
import com.example.tripvalue.device.ProfileManager
import com.example.tripvalue.performance.CPUOptimizer
import com.example.tripvalue.performance.AdaptivePerformanceEngine
import com.example.tripvalue.performance.PerformanceManager
import com.example.tripvalue.performance.RuntimeMonitor
import com.example.tripvalue.profiling.RidePipelineProfiler
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

class OcrCaptureService : Service() {
    private class TrendArrowView(
        context: Context,
        private val pointsUp: Boolean,
        private val excellent: Boolean
    ) : View(context) {
        private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arrowPaint = Paint(outlinePaint)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val sidePaint = Paint(outlinePaint)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val coloredStroke = if (excellent) height * 0.18f else height * 0.15f
            outlinePaint.strokeWidth = coloredStroke + height * 0.075f
            outlinePaint.color = Color.parseColor("#66000000")
            arrowPaint.color = Color.WHITE
            arrowPaint.strokeWidth = coloredStroke
            fillPaint.color = Color.WHITE
            sidePaint.color = if (pointsUp) Color.parseColor("#FF65D06F") else Color.parseColor("#FF9E1022")
            sidePaint.strokeWidth = coloredStroke + height * 0.025f

            val left = width * 0.14f
            val right = width * 0.80f
            val top = height * 0.18f
            val bottom = height * 0.82f
            fun directionY(upValue: Float): Float =
                if (pointsUp) upValue else height - upValue
            val xs = floatArrayOf(
                left,
                width * 0.26f,
                width * 0.36f,
                width * 0.47f,
                width * 0.58f,
                width * 0.69f,
                right
            )
            val ys = floatArrayOf(
                directionY(bottom),
                directionY(height * 0.55f),
                directionY(height * 0.68f),
                directionY(height * 0.41f),
                directionY(height * 0.58f),
                directionY(height * 0.32f),
                directionY(top)
            )
            val path = Path()
            path.moveTo(xs.first(), ys.first())
            for (index in 1 until xs.size) path.lineTo(xs[index], ys[index])
            // Cheap 3D extrusion: three offset vector layers. This is drawn
            // only when the overlay appears and does not touch OCR frames.
            for (layer in 3 downTo 1) {
                canvas.save()
                canvas.translate(layer * height * 0.025f, layer * height * 0.035f)
                canvas.drawPath(path, sidePaint)
                canvas.restore()
            }
            canvas.drawPath(path, outlinePaint)
            canvas.drawPath(path, arrowPaint)

            val headSize = height * if (excellent) 0.38f else 0.34f
            val y4 = ys.last()
            fun arrowHead(size: Float) = Path().apply {
                moveTo(right + size * 0.48f, y4 + if (pointsUp) -size * 0.42f else size * 0.42f)
                lineTo(right - size * 0.60f, y4 + if (pointsUp) -size * 0.10f else size * 0.10f)
                lineTo(right + size * 0.12f, y4 + if (pointsUp) size * 0.60f else -size * 0.60f)
                close()
            }
            val sideHead = Paint(fillPaint).apply { setColor(sidePaint.color) }
            for (layer in 3 downTo 1) {
                canvas.save()
                canvas.translate(layer * height * 0.025f, layer * height * 0.035f)
                canvas.drawPath(arrowHead(headSize + height * 0.04f), sideHead)
                canvas.restore()
            }
            canvas.drawPath(arrowHead(headSize + height * 0.10f), Paint(fillPaint).apply { setColor(Color.WHITE) })
            canvas.drawPath(arrowHead(headSize), fillPaint)
        }
    }

    private data class EvaluationSettings(
        val minimumRate: Double,
        val maximumPickup: Double,
        val includePickup: Boolean,
        val enableTimeFilter: Boolean,
        val maxTripMinutes: Int
    )

    companion object {
        private val RESERVATION_DISTANCE_REGEX = Regex(
            """(\d+(?:\.\d+)?)\s*(?:\u0643\u0644\u0645|\u0643\u0645|km)""",
            RegexOption.IGNORE_CASE
        )
        private val RESERVATION_FARE_REGEX = Regex(
            """(\d+(?:\.\d+)?)\s*(?:\u062c\s*\.?\s*\u0645|egp)|(?:\u062c\s*\.?\s*\u0645|egp)\s*(\d+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE
        )
        private val ENGLISH_OFFER_FARE_REGEX = Regex(
            """(?:egp|e6p)\s*([0-9]{1,4}(?:[.,][0-9]{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        private val ENGLISH_OFFER_AWAY_REGEX = Regex(
            """\d+\s*min(?:s|5)?\s*\(\s*([0-9]+(?:\.[0-9]+)?)\s*km\s*\)\s*away""",
            RegexOption.IGNORE_CASE
        )
        private val ENGLISH_OFFER_TRIP_REGEX = Regex(
            """(\d+)\s*min(?:s|5)?\s*\(\s*([0-9]+(?:\.[0-9]+)?)\s*km\s*\)\s*trip""",
            RegexOption.IGNORE_CASE
        )
        private const val OVERLAY_STABLE_SCAN_INTERVAL_MS = 450L
        private const val SESSION_ML_KIT_CAP = 12
        @Volatile
        private var activeInstance: OcrCaptureService? = null

        fun isDecisionOverlayVisible(): Boolean =
            activeInstance?.overlayView != null

        fun wasDecisionOverlayRecentlyShown(): Boolean {
            val service = activeInstance ?: return false
            val shownAt = service.lastOverlayShownAtMs
            return shownAt > 0L &&
                SystemClock.elapsedRealtime() - shownAt <= 15_000L
        }

        fun dismissDecisionOverlay() {
            val service = activeInstance
            if (service == null) {
                Log.w("TripValueOCR", "OVERLAY_DISMISS_REQUEST_WITHOUT_ACTIVE_SERVICE")
                return
            }

            val dismissNow: () -> Unit = {
                service.suppressAndDismissOverlay("uber_action")
                service.removeOverlay()
                Log.d("TripValueOCR", "OVERLAY_DISMISSED_BY_UBER_ACTION")
                val dismissalGeneration = service.overlayGeneration
                service.mainHandler.postDelayed({
                    // Never let the safety fallback remove a newer offer that
                    // appeared immediately after X/Back on the previous card.
                    if (service.overlayGeneration == dismissalGeneration) {
                        service.removeOverlay()
                        Log.d("TripValueOCR", "OVERLAY_DISMISS_FALLBACK")
                    }
                }, 80L)
                Unit
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                dismissNow()
            } else {
                service.mainHandler.post(dismissNow)
            }
        }

        fun onNewAccessibilityOffer() {
            val service = activeInstance ?: return
            service.mainHandler.postAtFrontOfQueue {
                // New offer already started a RideSession and wrote PendingRide.
                // Only reset OCR presentation gates — do not finish/clear session.
                service.suppressOverlayUntilMs = 0L
                service.suppressedFare = Double.NaN
                service.suppressedPickup = Double.NaN
                service.suppressedTrip = Double.NaN
                service.sessionFullOcrUsed = false
                service.isProcessing = false
                service.clearOfferPresentationGate("new_accessibility_offer")
                service.resetOcrContentDedupState("new_accessibility_offer")
                service.rideDetectionCoordinator.invalidateCardCache("new_accessibility_offer")
                Log.d("TripValueOCR", "OFFER_PRESENTATION_GATE_CLEARED_NEW_OFFER")
                Log.d("TripValueOCR", "OVERLAY_SUPPRESSION_CLEARED_NEW_ACCESSIBILITY_OFFER")
                Log.i(
                    "TripValueOCR",
                    "New Ride Detected session=${RideSessionManager.currentSessionId()}"
                )

                if (showAccessibilityOfferIfComplete("accessibility_offer")) {
                    return@postAtFrontOfQueue
                }
                if (service.isCompactScreen()) {
                    service.showCompactPendingOfferFromStore("accessibility_offer")
                } else {
                    service.handler.post { service.captureAndAnalyze() }
                }
            }
        }

        fun onReservationCardOpened() {
            val service = activeInstance ?: return
            service.mainHandler.post {
                if (service.overlayView != null) {
                    Log.d("TripValueOCR", "RESERVATION_REOPEN_RESET_SKIPPED_OVERLAY_VISIBLE")
                    return@post
                }
                // The same reservation may legitimately be opened again from
                // Uber's booking list. Do not make that navigation wait for
                // the normal duplicate-offer timeout. This only resets the
                // presentation gate; it does not create or save a ride.
                service.clearOfferPresentationGate("reservation_reopen")
                service.suppressOverlayUntilMs = 0L
                service.suppressedFare = Double.NaN
                service.suppressedPickup = Double.NaN
                service.suppressedTrip = Double.NaN
                service.displayedReservationKey = ""
                service.displayedReservationTrip = null
                service.reservationMissingFrames = 0
                Log.d("TripValueOCR", "RESERVATION_REOPEN_GATE_RESET")
            }
        }

        fun showReservationFromAccessibility(fare: Double, trip: Double) {
            val service = activeInstance ?: return
            if (fare !in 10.0..7_000.0 || trip !in 0.1..500.0) return
            service.handler.post {
                service.clearOfferPresentationGate("reservation_accessibility")
                service.suppressOverlayUntilMs = 0L
                service.suppressedFare = Double.NaN
                service.suppressedPickup = Double.NaN
                service.suppressedTrip = Double.NaN
                Log.d(
                    "TripValueOCR",
                    "RESERVATION_ACCESSIBILITY_FAST_SHOW fare=$fare trip=$trip"
                )
                service.handleParsedRide(
                    ParsedRide(
                        fare = fare,
                        pickup = 0.0,
                        trip = trip,
                        requiresSecondFrame = false,
                        isReservation = true,
                        isCashPayment = MyAccessibilityService.parsePaymentMethodFromScreenText(
                            MyAccessibilityService.getLatestOfferScreenText()
                        ) ?: false
                    )
                )
            }
        }

        fun requestFastScanBurst() {
            val service = activeInstance ?: return
            val now = SystemClock.elapsedRealtime()
            // Accessibility can emit dozens of content-change events while
            // Uber builds one reservation screen. One wake-up is enough; the
            // regular capture loop owns subsequent frames.
            if (service.overlayView != null || service.overlayCloseView != null) return
            if (service.isProcessing || now - service.lastFastScanBurstAtMs < 250L) return
            if (MyAccessibilityService.shouldSkipOcrForCompleteA11yOffer()) {
                Log.d("TripValueOCR", "A11Y_PARSE_COMPLETE_SKIP_OCR source=fast_scan_burst")
                showAccessibilityOfferIfComplete("fast_scan_burst")
                return
            }
            if (!service.shouldWakeOcrFromAccessibility()) {
                Log.d("TripValueOCR", "FAST_SCAN_BURST_SKIPPED_UNCHANGED_A11Y")
                return
            }
            service.lastFastScanBurstAtMs = now
            service.consecutiveNoCardFrames = 0
            service.handler.post { service.captureAndAnalyze() }
            Log.d("TripValueOCR", "FAST_SCAN_BURST_REQUESTED_BY_ACCESSIBILITY")
        }

        /** First offer-card heuristic — start OCR immediately without stability settle. */
        fun requestImmediateCaptureOnOfferFirstSeen() {
            val service = activeInstance ?: return
            if (service.overlayView != null || service.overlayCloseView != null) return
            if (MyAccessibilityService.shouldSkipOcrForCompleteA11yOffer()) {
                Log.d("TripValueOCR", "A11Y_PARSE_COMPLETE_SKIP_OCR source=offer_first_seen")
                showAccessibilityOfferIfComplete("offer_first_seen")
                return
            }
            service.consecutiveNoCardFrames = 0
            service.handler.post { service.captureAndAnalyze() }
            Log.d("TripValueOCR", "OFFER_FIRST_SEEN_IMMEDIATE_CAPTURE")
        }

        /**
         * Present the overlay directly from accessibility when fare, distances,
         * and payment are already known — max one OCR per ride.
         */
        fun showAccessibilityOfferIfComplete(source: String): Boolean {
            if (!MyAccessibilityService.shouldSkipOcrForCompleteA11yOffer()) return false
            val service = activeInstance ?: return false
            service.mainHandler.post {
                if (service.isCompactScreen()) {
                    service.showCompactPendingOfferFromStore(source)
                } else {
                    service.showPendingOfferFromAccessibility(source)
                }
            }
            return true
        }
    }

    private var overlaySuppressedForCapture = false
    private var pendingOverlayAfterCapture: ParsedRide? = null


    private val channelId = "tripvalue_ocr_monitor"
    private val notificationId = 3001

    private var mediaProjection: MediaProjection? = null
    private var mediaProjectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val handlerThread = HandlerThread("TripValueOcrThread")
    private lateinit var handler: Handler
    private val ocrCallbackExecutor = Executor { command -> handler.post(command) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayWatchdogRunnable: Runnable? = null
    private val scanLoopRunnable = object : Runnable {
        override fun run() {
            captureAndAnalyze()
            val adaptive = PerformanceManager.getAdaptiveParams()
            val perfSettings = PerformanceManager.getOptimizerSettings()
            val idleMs = adaptive?.effectiveIdleScanIntervalMs()
                ?: perfSettings?.idleScanIntervalMs
                ?: 120L
            val overlayMs = adaptive?.overlayScanIntervalMs
                ?: perfSettings?.overlayScanIntervalMs
                ?: 100L
            val noCardMs = adaptive?.effectiveNoCardScanIntervalMs()
                ?: perfSettings?.noCardScanIntervalMs
                ?: 220L
            handler.postDelayed(
                this,
                when {
                    isDecisionOverlayVisible() && currentOverlayIsReservation -> 180L
                    isDecisionOverlayVisible() && overlayShownWithValidParse ->
                        OVERLAY_STABLE_SCAN_INTERVAL_MS
                    isDecisionOverlayVisible() -> overlayMs
                    consecutiveNoCardFrames >= 4 -> noCardMs
                    else -> idleMs
                }
            )
        }
    }

    private var isProcessing = false
    private var sessionFullOcrUsed = false
    private var lastKey = ""
    private var lastSentAt = 0L
    private var lastDebugSavedAt = 0L
    @Volatile
    private var suppressOverlayUntilMs = 0L
    @Volatile
    private var suppressedPickup = Double.NaN
    @Volatile
    private var suppressedTrip = Double.NaN
    @Volatile
    private var suppressedFare = Double.NaN
    @Volatile
    private var lastOverlayFare = Double.NaN
    @Volatile
    private var lastOverlayPickup = Double.NaN
    @Volatile
    private var lastOverlayTrip = Double.NaN
    @Volatile
    private var lockedOverlayFareTrust = FareTrust.TEXT
    private var unconfirmedRide: ParsedRide? = null
    private var unconfirmedRideAtMs = 0L
    private var currentFrameCashPayment = false
    @Volatile
    private var lastPaymentCardKey = ""
    @Volatile
    private var lastPaymentCardCash: Boolean? = null
    @Volatile
    private var consecutiveNoCardFrames = 0
    private var sessionOcrFailureCount = 0
    private var lastFullOcrStartedAtMs = 0L
    @Volatile
    private var lastFastScanBurstAtMs = 0L
    private var lastFrameContentHash = 0
    private var lastOverlayWatchContentHash = 0
    private var lastA11yScreenHashForOcrWake = 0
    private var sessionMlKitExecutionCount = 0
    private var overlayShownWithValidParse = false
    private var sessionNeedsDistanceRetry = false
    @Volatile
    private var paymentDetectionGeneration = 0L
    private val paymentReaderBusy = AtomicBoolean(false)
    private val tesseractIdleReleaseRunnable = Runnable {
        if (paymentReaderBusy.get()) {
            scheduleTesseractIdleRelease()
        } else {
            TesseractPriceReader.release()
        }
    }
    private var currentFrameTripMinutes: Int? = null
    private var currentOverlayIsEnglishOffer = false
    private var currentOverlayIsReservation = false
    @Volatile
    private var displayedReservationKey = ""
    @Volatile
    private var displayedReservationTrip: Double? = null
    @Volatile
    private var reservationMissingFrames = 0

    @Volatile
    private var overlayView: View? = null
    @Volatile
    private var overlayCloseView: View? = null
    @Volatile
    private var overlayPaymentView: TextView? = null
    private var overlayAutoHideRunnable: Runnable? = null
    private var windowManager: WindowManager? = null
    @Volatile
    private var overlayHoldUntilMs = 0L
    @Volatile
    private var lastOverlayShownAtMs = 0L
    @Volatile
    private var overlayGeneration = 0L
    @Volatile
    private var overlayDismissedAtMs = 0L
    private var overlayMissingCardFrames = 0
    @Volatile
    private var overlayDismissQueued = false
    @Volatile
    private var overlayActionInProgress = false
    @Volatile
    private var serviceDestroyed = false

    private val overlayShowAnimationMs = 70L
    private val overlayHideAnimationMs = 80L
    private val overlayActionHideMs = 0L
    private val overlayAutoHideMs = 7_000L
    private val reservationOverlayAutoHideMs = 8_000L

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private lateinit var rideDetectionCoordinator: RideDetectionCoordinator

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ProfileManager.initialize(this)
        PerformanceManager.initialize(this)
        rideDetectionCoordinator = RideDetectionCoordinator(this)
        RideSessionManager.registerOcrClearHook { resetOcrRideSessionState() }
        handlerThread.start()
        handler = Handler(handlerThread.looper)
        PerformanceManager.getAdaptiveParams()?.let { params ->
            Process.setThreadPriority(handlerThread.threadId, params.threadPriority)
        }
        // Load the generic digit classifier before the first Uber card. The
        // first real offer must not pay the asset decoding/warm-up cost.
        handler.post { ArabicDigitImageReader.preload(this) }
        // Pre-warm Arabic Tesseract so payment-crop reads avoid 10+ s cold init.
        handler.post { TesseractPriceReader.warmUp(this) }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:ocr-monitor"
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode =
            intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED)
                ?: Activity.RESULT_CANCELED

        val data = intent?.getParcelableExtra<Intent>("data")

        // A MediaProjection permission token can only be used once. Android
        // must not recreate this service with a null/stale intent because that
        // crashes the whole app process and takes Accessibility down with it.
        if (resultCode != Activity.RESULT_OK || data == null) {
            Log.w("TripValueOCR", "OCR_SERVICE_IGNORED_INVALID_RESTART")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        startForeground(
            notificationId,
            buildNotification(
                if (prefersArabic()) {
                    "TripValue يراقب عروض أوبر"
                } else {
                    "TripValue OCR is watching Uber offers"
                }
            )
        )

        try {
            startProjection(resultCode, data)
        } catch (error: SecurityException) {
            Log.e("TripValueOCR", "MEDIA_PROJECTION_TOKEN_REJECTED", error)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startProjection(resultCode: Int, data: Intent) {
        val manager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        mediaProjection = manager.getMediaProjection(resultCode, data)

        mediaProjectionCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                Log.d("TripValueOCR", "MediaProjection stopped")
                if (!serviceDestroyed) showMonitorStoppedNotification()
                cleanupProjection()
                stopSelf()
            }
        }

        mediaProjection?.registerCallback(mediaProjectionCallback!!, handler)

        val metrics = DisplayMetrics()
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)

        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "TripValueOcrDisplay",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )

        handler.postDelayed(scanLoopRunnable, 80)
    }

    private fun captureAndAnalyze() {
        if (isProcessing) return
        if (!MyAccessibilityService.isOcrCaptureForegroundAllowed()) return

        // Keep scanning while the banner is visible. This is the reliable
        // fallback when Uber emits no Accessibility event for X/Accept. We do
        // not parse a new ride from these frames; we only verify that the
        // underlying Uber request card still exists.

        val reader = imageReader ?: return
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return

        isProcessing = true

        try {
            val bitmap = imageToBitmap(image)
            image.close()

            if (bitmap == null) {
                isProcessing = false
                return
            }

            val frameContentHash = computeFrameContentHash(bitmap)

            // Once a ride has already been parsed, we only need to know whether
            // Uber's card is still on screen. Running full-screen OCR here made
            // X/Accept dismissal wait more than a second on some phones. A
            // normal offer lives in the lower part of the screen, so monitor a
            // much smaller bitmap at a faster cadence. Reservation cards keep
            // the full frame because their layout is taller.
            if (overlayView != null || overlayCloseView != null) {
                processOverlayVisibilityFrame(bitmap, frameContentHash)
                return
            }

            if (
                MyAccessibilityService.shouldSkipOcrForCompleteA11yOffer() &&
                    !sessionFullOcrUsed
            ) {
                Log.d("TripValueOCR", "A11Y_PARSE_COMPLETE_SKIP_OCR source=capture_loop")
                sessionFullOcrUsed = true
                showAccessibilityOfferIfComplete("capture_loop")
                isProcessing = false
                bitmap.recycle()
                return
            }

            if (sessionFullOcrUsed && overlayShownWithValidParse) {
                Log.d("TripValueOCR", "OCR_SKIPPED_SESSION_ALREADY_ANALYZED")
                isProcessing = false
                bitmap.recycle()
                return
            }

            val adaptive = PerformanceManager.getAdaptiveParams()
            val minOcrInterval = adaptive?.effectiveOcrMinIntervalMs() ?: 120L
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastFullOcrStartedAtMs < minOcrInterval) {
                isProcessing = false
                bitmap.recycle()
                return
            }

            if (shouldSkipMlKitForDuplicateContent(frameContentHash)) {
                isProcessing = false
                bitmap.recycle()
                return
            }

            if (shouldSkipMlKitForSessionCap(frameContentHash, adaptive)) {
                isProcessing = false
                bitmap.recycle()
                return
            }

            if (shouldSkipFullOcrForFreshAccessibility(adaptive)) {
                Log.d("TripValueOCR", "ADAPTIVE_SKIP_FULL_OCR a11y_fresh failures=$sessionOcrFailureCount")
                sessionFullOcrUsed = true
                if (isCompactScreen(bitmap.height)) {
                    showCompactPendingOfferFromStore("adaptive_skip_ocr")
                } else {
                    showPendingOfferFromAccessibility("adaptive_skip_ocr")
                }
                isProcessing = false
                bitmap.recycle()
                return
            }

            if (
                adaptive != null &&
                sessionOcrFailureCount >= adaptive.ocrMaxRetriesPerSession &&
                RideSessionManager.isActive()
            ) {
                if (shouldSkipFullOcrForFreshAccessibility(adaptive)) {
                    Log.d("TripValueOCR", "ADAPTIVE_SKIP_FULL_OCR retry_cap_a11y")
                    if (isCompactScreen(bitmap.height)) {
                        showCompactPendingOfferFromStore("adaptive_retry_cap")
                    }
                } else {
                    Log.d(
                        "TripValueOCR",
                        "ADAPTIVE_OCR_SESSION_CAP failures=$sessionOcrFailureCount max=${adaptive.ocrMaxRetriesPerSession}"
                    )
                }
                isProcessing = false
                bitmap.recycle()
                return
            }

            lastFullOcrStartedAtMs = nowMs
            sessionFullOcrUsed = true
            recordMlKitExecutionStarted(frameContentHash)
            val ocrFrameStartedAt = SystemClock.elapsedRealtime()
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener(ocrCallbackExecutor) { fullResult ->
                    RidePipelineProfiler.addStageDuration(
                        RidePipelineProfiler.Stage.OCR,
                        SystemClock.elapsedRealtime() - ocrFrameStartedAt
                    )
                    RuntimeMonitor.recordOcrFrameDuration(
                        SystemClock.elapsedRealtime() - ocrFrameStartedAt
                    )
                    val fullText = normalizeText(fullResult.text)
                    val reservationVisible = looksLikeReservationRequest(fullText)
                    val compactScreen = isCompactScreen(bitmap.height)
                    // Compact phones: OCR often misses Arabic card anchors while
                    // accessibility already cached the offer. Never treat a stale
                    // PendingRideStore entry alone as "ready" — that blocked
                    // card_gone and re-fed Ride #N-1 on the next request.
                    val accessibilityOfferReady = compactScreen &&
                        (
                            MyAccessibilityService.getFreshAccessibilityOffer() != null ||
                                (
                                    RideSessionManager.isActive() &&
                                        PendingRideStore.hasFresh() &&
                                        AccessibilityParser.parse(
                                            MyAccessibilityService.getLatestOfferScreenText()
                                        ) != null
                                    )
                            )
                    if (reservationVisible) {
                        reservationMissingFrames = 0
                    } else {
                        reservationMissingFrames = (reservationMissingFrames + 1).coerceAtMost(3)
                        if (reservationMissingFrames >= 2 && displayedReservationKey.isNotEmpty()) {
                            Log.d(
                                "TripValueOCR",
                                "RESERVATION_PRESENTATION_GATE_CLEARED_CARD_GONE key=$displayedReservationKey"
                            )
                            displayedReservationKey = ""
                            displayedReservationTrip = null
                        }
                    }
                    val frameLooksLikeCard =
                        looksLikeRideRequest(fullText) ||
                            reservationVisible ||
                            looksLikeEnglishOfferForVisibility(fullText) ||
                            accessibilityOfferReady
                    if (frameLooksLikeCard) consecutiveNoCardFrames = 0
                    if (
                        frameLooksLikeCard
                    ) {
                        saveDebugBitmapIfNeeded(bitmap, bitmap)
                    }
                    val paymentGeneration = if (paymentReaderBusy.get()) {
                        paymentDetectionGeneration
                    } else {
                        paymentDetectionGeneration + 1L
                    }
                    paymentDetectionGeneration = paymentGeneration
                    val ocrCashPayment = detectsCashPayment(fullText)
                    val accessibilityCashPayment =
                        MyAccessibilityService.hasCashPaymentOnUberScreen()
                    val paymentCardKey = Regex("""\d+(?:\.\d+)?""")
                        .findAll(fullText)
                        .map { it.value }
                        .take(8)
                        .joinToString("|")
                    if (paymentCardKey != lastPaymentCardKey) {
                        lastPaymentCardKey = paymentCardKey
                        lastPaymentCardCash = null
                    }
                    currentFrameCashPayment =
                        ocrCashPayment || accessibilityCashPayment || lastPaymentCardCash == true
                    val reservationPaymentLayout = looksLikeReservationRequest(fullText)
                    currentFrameTripMinutes = extractTripMinutes(fullText)
                    Log.d(
                        "TripValueOCR",
                        "PAYMENT_METHOD_DETECTED=${if (currentFrameCashPayment) "cash" else "electronic"} " +
                            "ocr=$ocrCashPayment tess=sync_crop " +
                            "accessibility=$accessibilityCashPayment tripMinutes=$currentFrameTripMinutes"
                    )
                    Log.d("TripValueOCR", fullText)

                    if (overlayView != null || overlayCloseView != null) {
                        // Full-screen OCR callbacks can finish after the overlay
                        // is already visible. Card-gone dismissal is owned by
                        // processOverlayVisibilityFrame so a stale parse pass
                        // cannot hide a freshly confirmed offer.
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    if (looksLikeReservationRequest(fullText)) {
                        val reservationTrip = extractReservationTrip(fullText)
                        // Reservation pages can remain open after the banner
                        // auto-hides. Avoid rerunning the expensive fare digit
                        // reader for the booking that was already presented.
                        // Accessibility resets this gate when a booking opens.
                        if (
                            displayedReservationKey.isNotEmpty() &&
                            reservationTrip != null &&
                            displayedReservationTrip?.let {
                                kotlin.math.abs(reservationTrip - it) <= 0.05
                            } == true
                        ) {
                            Log.d(
                                "TripValueOCR",
                                "RESERVATION_ALREADY_PRESENTED_FAST_SKIP trip=$reservationTrip"
                            )
                            isProcessing = false
                            bitmap.recycle()
                            return@addOnSuccessListener
                        }
                        var reservation = parseReservation(fullText)
                        if (reservation == null && reservationTrip != null) {
                            val fareRects = listOfNotNull(
                                findReservationFareImageRect(
                                    fullResult,
                                    bitmap.width,
                                    bitmap.height
                                )
                            )
                            var imageFare: Double? = null
                            for ((attempt, fareRect) in fareRects.withIndex()) {
                                imageFare = ArabicDigitImageReader.detect(
                                    context = this,
                                    source = bitmap,
                                    fareRect = fareRect,
                                    pickup = 0.0,
                                    trip = reservationTrip,
                                    reservationMode = true
                                )
                                Log.d(
                                    "TripValueOCR",
                                    "RESERVATION_FARE_IMAGE_ATTEMPT=${attempt + 1}/${fareRects.size} rect=$fareRect result=$imageFare"
                                )
                                if (imageFare != null) break
                            }
                            if (imageFare != null) {
                                reservation = ParsedRide(
                                    fare = imageFare,
                                    pickup = 0.0,
                                    trip = reservationTrip,
                                    // The reservation reader is already locked
                                    // to the dedicated fare and distance rows.
                                    // Show the decision on the first safe pixel
                                    // read so short-lived booking cards are not
                                    // missed while waiting for another frame.
                                    requiresSecondFrame = false,
                                    isReservation = true
                                )
                            }
                        }
                        if (reservation != null) {
                            Log.d(
                                "TripValueOCR",
                                "RESERVATION_PARSED fare=${reservation.fare} trip=${reservation.trip}"
                            )
                        showParsedRideAfterCleanCapture(
                            reservation,
                            bitmap = bitmap,
                            fullResult = fullResult,
                            ocrText = fullText,
                            reservationLayout = true
                        )
                        } else {
                            Log.d(
                                "TripValueOCR",
                                "RESERVATION_MISSING_VALUE trip=$reservationTrip"
                            )
                        }
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    // English Uber cards expose three strong textual anchors:
                    // EGP fare, "(x km) away", and "(x km) trip". Parse that
                    // layout before the generic Arabic/image path so a Boost+
                    // amount cannot be mistaken for the fare and the fare
                    // cannot leak into the distance list on the next frame.
                    parseEnglishOfferCard(fullText)?.let { englishRide ->
                        Log.d(
                            "TripValueOCR",
                            "FAST_PARSED_ENGLISH_CARD fare=${englishRide.fare} " +
                                "pickup=${englishRide.pickup} trip=${englishRide.trip} " +
                                "cash=${englishRide.isCashPayment}"
                        )
                        showParsedRideAfterCleanCapture(
                            englishRide,
                            bitmap = bitmap,
                            fullResult = fullResult,
                            ocrText = fullText
                        )
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    if (accessibilityOfferReady && !looksLikeRideRequest(fullText)) {
                        Log.d("TripValueOCR", "COMPACT_ACCESSIBILITY_BYPASS")
                    }

                    if (!looksLikeRideRequest(fullText) && !accessibilityOfferReady) {
                        if (compactScreen) {
                            // Compact phones: OCR anchors are often garbled on A04s.
                            // Keep parsing fallbacks alive instead of exiting early.
                            Log.d("TripValueOCR", "COMPACT_OCR_FALLBACK_NO_CARD_ANCHORS")
                            // Only clear the presentation gate once the overlay is
                            // already gone. Garbled OCR on a visible card must not
                            // reopen the same physical offer.
                            if (
                                overlayView == null &&
                                overlayCloseView == null
                            ) {
                                consecutiveNoCardFrames =
                                    (consecutiveNoCardFrames + 1).coerceAtMost(20)
                                if (consecutiveNoCardFrames == 2 &&
                                    (lastKey.isNotEmpty() || RideSessionManager.isActive())
                                ) {
                                    Log.d(
                                        "TripValueOCR",
                                        "OFFER_PRESENTATION_GATE_CLEARED_CARD_GONE key=$lastKey"
                                    )
                                    finishCurrentRideSession("card_gone")
                                }
                            }
                        } else {
                            Log.d("TripValueOCR", "FAST_NOT_REQUEST_CARD")
                            consecutiveNoCardFrames = (consecutiveNoCardFrames + 1).coerceAtMost(20)
                            if (consecutiveNoCardFrames == 2 &&
                                (lastKey.isNotEmpty() || RideSessionManager.isActive())
                            ) {
                                Log.d("TripValueOCR", "OFFER_PRESENTATION_GATE_CLEARED_CARD_GONE key=$lastKey")
                                finishCurrentRideSession("card_gone")
                            }
                            isProcessing = false
                            bitmap.recycle()
                            return@addOnSuccessListener
                        }
                    }

                    // Distances are already reliable from the full OCR.
                    // Do NOT OCR distance rectangles anymore.
                    val cleanFullText = stripOwnOverlayLines(fullText)
                    RidePipelineProfiler.recordRideDetectionToParseStart()
                    val parsedTextCard = RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_PARSING) {
                        RideCardParser.parseFromTextResult(fullResult)
                    }
                    if (parsedTextCard?.source == "spatial_fare_near_uber_card") {
                        // ML Kit can repeatedly turn clear Arabic fare glyphs
                        // into another valid-looking decimal (98.16 -> 94.11).
                        // Use this text only as a spatial anchor; the pixel
                        // reader below is authoritative for Arabic card fares.
                        Log.d(
                            "TripValueOCR",
                            "SKIP_SPATIAL_TEXT_FARE_USE_IMAGE fare=${parsedTextCard.fare}"
                        )
                    }
                    tryAccessibilityArabicOffer()?.let { accessibilityRide ->
                        Log.d(
                            "TripValueOCR",
                            "FAST_ACCESSIBILITY_OFFER fare=${accessibilityRide.fare} " +
                                "pickup=${accessibilityRide.pickup} trip=${accessibilityRide.trip}"
                        )
                        showParsedRideAfterCleanCapture(
                            accessibilityRide,
                            bitmap = bitmap,
                            fullResult = fullResult,
                            ocrText = fullText
                        )
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    parsedTextCard
                        ?.takeUnless { it.source == "spatial_fare_near_uber_card" }
                        ?.let { ride ->
                            Log.d(
                                "TripValueOCR",
                                "FAST_PARSED_RIDE_CARD fare=${ride.fare} pickup=${ride.pickup} " +
                                    "trip=${ride.trip} source=${ride.source}"
                            )
                            showParsedRideAfterCleanCapture(
                                RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_OBJECT_CREATION) {
                                    ParsedRide(
                                        fare = ride.fare,
                                        pickup = ride.pickup,
                                        trip = ride.trip
                                    )
                                },
                                bitmap = bitmap,
                                fullResult = fullResult,
                                ocrText = fullText
                            )
                            isProcessing = false
                            bitmap.recycle()
                            return@addOnSuccessListener
                        }

                    val standardDistances = extractDistances(cleanFullText)
                    if (standardDistances.size < 2) {
                        Log.d("TripValueOCR", "FAST_DISTANCES_MISSING")
                        sessionNeedsDistanceRetry = true
                        recordSessionOcrFailure(adaptive)
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    if (
                        processStandardArabicFarePath(
                            bitmap = bitmap,
                            fullResult = fullResult,
                            parsedTextCard = parsedTextCard,
                            distances = standardDistances,
                            ocrText = cleanFullText
                        )
                    ) {
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    var distances = extractDistances(cleanFullText)
                    if (distances.size < 2) {
                        Log.d("TripValueOCR", "FAST_ANCHOR_DISTANCES_MISSING")
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    val anchor = findUberAnchor(fullResult)

                    if (anchor == null) {
                        Log.d("TripValueOCR", "FAST_ANCHOR_NOT_FOUND")
                        isProcessing = false
                        bitmap.recycle()
                        return@addOnSuccessListener
                    }

                    val rects = makeAnchorRects(anchor, bitmap.width, bitmap.height)
                    val fareBitmap = cropAnchorRect(bitmap, rects.fare, 1, "fare")
                    saveAnchorDebugBitmapIfNeeded(fareBitmap, 1, "fare")

                    recordMlKitExecutionStarted(frameContentHash)
                    val anchorOcrStartedAt = SystemClock.elapsedRealtime()
                    recognizer.process(InputImage.fromBitmap(fareBitmap, 0))
                        .addOnSuccessListener(ocrCallbackExecutor) { fareResult ->
                            RidePipelineProfiler.addStageDuration(
                                RidePipelineProfiler.Stage.OCR,
                                SystemClock.elapsedRealtime() - anchorOcrStartedAt
                            )
                            val fare = VisualPriceReader.detect(fareBitmap, fareResult.text, distances[0], distances[1])
                                ?: PricePatternReader.detect(fareResult.text, distances[0], distances[1], fareBitmap)
                                ?: PriceDetector.detectFare(fareBitmap, fareResult.text)
                                ?: extractAnchorPrice(fareResult.text)

                            if (fare != null && isPlausibleRideValue(fare, distances[0], distances[1])) {
                                Log.d(
                                    "TripValueOCR",
                                    "FAST_PARSED_ANCHOR_FARE fare=$fare pickup=${distances[0]} trip=${distances[1]}"
                                )

                                showParsedRideAfterCleanCapture(
                                    ParsedRide(
                                        fare = fare,
                                        pickup = distances[0],
                                        trip = distances[1],
                                        requiresSecondFrame = false,
                                        fareTrust = FareTrust.DIGIT
                                    ),
                                    bitmap = bitmap,
                                    fullResult = fullResult,
                                    ocrText = cleanFullText
                                )
                            } else if (fare != null) {
                                Log.d("TripValueOCR", "FAST_ANCHOR_FARE_REJECTED fare=$fare distances=$distances")
                            } else {
                                Log.d(
                                    "TripValueOCR",
                                    "FAST_PRICE_MISSING_RETRY_NEXT_FRAME distances=$distances"
                                )
                            }

                            isProcessing = false
                            fareBitmap.recycle()
                            bitmap.recycle()
                        }
                        .addOnFailureListener(ocrCallbackExecutor) {
                            Log.e("TripValueOCR", "Fast anchor fare OCR failed", it)
                            isProcessing = false
                            fareBitmap.recycle()
                            bitmap.recycle()
                        }
                }
                .addOnFailureListener(ocrCallbackExecutor) {
                    Log.e("TripValueOCR", "Fast full OCR failed", it)
                    isProcessing = false
                    bitmap.recycle()
                }
        } catch (e: Exception) {
            try {
                image.close()
            } catch (_: Exception) {
            }

            Log.e("TripValueOCR", "Capture failed", e)
            isProcessing = false
        }
    }

    private fun processOverlayVisibilityFrame(source: Bitmap, frameContentHash: Int) {
        val watchedGeneration = overlayGeneration
        val watchedRide = PresentedRideStore.snapshotFresh()
            ?: PendingRideStore.snapshotFresh()
        val isReservation = currentOverlayIsReservation ||
            PendingRideStore.snapshotFresh()?.isReservation == true
        val overlayAgeMs = SystemClock.elapsedRealtime() - lastOverlayShownAtMs
        // Compact phones: never leave the first banner up indefinitely if OCR
        // keeps false-positive "card still visible" reads on garbled frames.
        if (
            isCompactScreen(source.height) &&
            overlayAgeMs > overlayAutoHideMs + overlayShowAnimationMs + 500L
        ) {
            mainHandler.post {
                if (
                    overlayGeneration == watchedGeneration &&
                    (overlayView != null || overlayCloseView != null)
                ) {
                    clearOfferPresentationGate("compact_overlay_max_age")
                    removeOverlay()
                    Log.d("TripValueOCR", "COMPACT_OVERLAY_MAX_AGE_DISMISS ageMs=$overlayAgeMs")
                }
            }
            isProcessing = false
            if (!source.isRecycled) source.recycle()
            return
        }
        // Once a fare is confirmed and shown, ignore garbled OCR misses for a
        // few seconds. Real Accept/X still dismiss through Accessibility.
        if (overlayAgeMs in 0L..4_000L) {
            overlayMissingCardFrames = 0
            isProcessing = false
            if (!source.isRecycled) source.recycle()
            return
        }
        // Long-distance cards are taller and Uber moves the product anchor
        // above the normal 42% crop boundary (for example the 609.77 / 96 km
        // card). Cropping that layout cut "UberX Saver" in half and produced
        // a false card-gone signal immediately after showing the overlay.
        val tallLongDistanceCard =
            (!lastOverlayTrip.isNaN() && lastOverlayTrip >= 30.0) ||
                (!lastOverlayFare.isNaN() && lastOverlayFare >= 300.0)
        val compactScreen = isCompactScreen(source.height)
        val cropTop = if (
            isReservation ||
            currentOverlayIsEnglishOffer ||
            tallLongDistanceCard ||
            compactScreen
        ) {
            0
        } else {
            (source.height * 0.42f).toInt()
        }
        val watchBitmap = if (cropTop > 0 && cropTop < source.height) {
            Bitmap.createBitmap(source, 0, cropTop, source.width, source.height - cropTop)
        } else {
            source
        }

        val watchHash = if (watchBitmap === source) {
            frameContentHash
        } else {
            computeFrameContentHash(watchBitmap)
        }
        if (watchHash == lastOverlayWatchContentHash) {
            Log.d("TripValueOCR", "OCR_SKIPPED_OVERLAY_STABLE hash=$watchHash")
            isProcessing = false
            if (watchBitmap !== source && !watchBitmap.isRecycled) watchBitmap.recycle()
            if (!source.isRecycled) source.recycle()
            return
        }

        recordMlKitExecutionStarted(watchHash, overlayWatch = true)
        recognizer.process(InputImage.fromBitmap(watchBitmap, 0))
            .addOnSuccessListener(ocrCallbackExecutor) { result ->
                val withoutOwnBanner = stripOwnOverlayLines(normalizeText(result.text))
                val ocrCardVisible = looksLikeOfferCardForOverlayWatch(withoutOwnBanner)
                // A04s OCR often false-positives card anchors; trust accessibility
                // on compact when deciding whether the Uber card is still present.
                val cardVisible = if (compactScreen) {
                    ocrCardVisible && MyAccessibilityService.hasVisibleOfferCardOnScreen()
                } else {
                    ocrCardVisible
                }
                if (!cardVisible) {
                    overlayMissingCardFrames += 1
                    Log.d(
                        "TripValueOCR",
                        "OVERLAY_FAST_CARD_MISSING_FRAME=$overlayMissingCardFrames"
                    )
                    // One transitional/radar frame frequently hides most of
                    // the next Uber card while it is still on screen. Never
                    // dismiss a newly presented offer from that single OCR
                    // miss. Real Accept/Match/X actions still use the separate
                    // immediate Accessibility path, so their close speed is
                    // unchanged.
                    val requiredMissingFrames = when {
                        isReservation -> 12
                        compactScreen -> 10
                        else -> 8
                    }
                    if (overlayMissingCardFrames >= requiredMissingFrames) {
                        MyAccessibilityService.onOfferCardGoneConfirmedByOcr(watchedRide)
                        requestOverlayDismiss(
                            "fast_ocr_offer_card_disappeared",
                            watchedGeneration
                        )
                        Log.d("TripValueOCR", "OVERLAY_FAST_HIDE_CARD_GONE")
                    }
                } else {
                    overlayMissingCardFrames = 0
                    Log.d("TripValueOCR", "OVERLAY_FAST_CARD_STILL_VISIBLE")
                }
            }
            .addOnFailureListener(ocrCallbackExecutor) {
                Log.e("TripValueOCR", "Overlay visibility OCR failed", it)
            }
            .addOnCompleteListener(ocrCallbackExecutor) {
                isProcessing = false
                if (watchBitmap !== source && !watchBitmap.isRecycled) watchBitmap.recycle()
                if (!source.isRecycled) source.recycle()
            }
    }

    private fun isCompactScreen(screenHeightPx: Int = resources.displayMetrics.heightPixels): Boolean =
        DeviceProfile.isCompactScreen(screenHeightPx)

    private fun computeFrameContentHash(bitmap: Bitmap): Int {
        val sampleW = 16
        val sampleH = 16
        val thumb = Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, false)
        val pixels = IntArray(sampleW * sampleH)
        thumb.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        if (thumb !== bitmap && !thumb.isRecycled) thumb.recycle()
        var hash = 17
        for (pixel in pixels) {
            hash = 31 * hash + (pixel and 0x00FFFFFF)
        }
        return hash
    }

    private fun resetOcrContentDedupState(reason: String) {
        lastFrameContentHash = 0
        lastOverlayWatchContentHash = 0
        lastA11yScreenHashForOcrWake = 0
        sessionMlKitExecutionCount = 0
        overlayShownWithValidParse = false
        sessionNeedsDistanceRetry = false
        Log.d("TripValueOCR", "OCR_CONTENT_DEDUP_RESET reason=$reason")
    }

    private fun shouldWakeOcrFromAccessibility(): Boolean {
        val hash = AccessibilityNodeReader.contentHash(
            MyAccessibilityService.getLatestOfferScreenText()
        )
        if (hash == 0) return true
        if (hash == lastA11yScreenHashForOcrWake) return false
        lastA11yScreenHashForOcrWake = hash
        return true
    }

    private fun shouldSkipMlKitForDuplicateContent(contentHash: Int): Boolean {
        if (contentHash == 0) return false
        if (overlayShownWithValidParse && !sessionNeedsDistanceRetry) {
            Log.d("TripValueOCR", "OCR_SKIPPED_OVERLAY_STABLE hash=$contentHash")
            return true
        }
        if (contentHash != lastFrameContentHash) return false
        Log.d(
            "TripValueOCR",
            "OCR_SKIPPED_DUPLICATE_CONTENT hash=$contentHash runs=$sessionMlKitExecutionCount"
        )
        return true
    }

    private fun shouldSkipMlKitForSessionCap(
        contentHash: Int,
        adaptive: AdaptivePerformanceEngine.Params?
    ): Boolean {
        val cap = adaptive?.ocrMaxRetriesPerSession?.coerceIn(8, SESSION_ML_KIT_CAP)
            ?: SESSION_ML_KIT_CAP
        if (sessionMlKitExecutionCount < cap) return false
        val contentChanged = contentHash != lastFrameContentHash
        if (contentChanged && sessionNeedsDistanceRetry) return false
        Log.d(
            "TripValueOCR",
            "OCR_SKIPPED_SESSION_CAP runs=$sessionMlKitExecutionCount cap=$cap " +
                "needsRetry=$sessionNeedsDistanceRetry changed=$contentChanged"
        )
        return true
    }

    private fun recordMlKitExecutionStarted(contentHash: Int, overlayWatch: Boolean = false) {
        if (overlayWatch) {
            lastOverlayWatchContentHash = contentHash
        } else {
            lastFrameContentHash = contentHash
        }
        sessionMlKitExecutionCount++
        RidePipelineProfiler.incrementOcrExecutions()
    }

    private fun shouldSkipFullOcrForFreshAccessibility(
        adaptive: AdaptivePerformanceEngine.Params?
    ): Boolean {
        if (adaptive?.skipOcrWhenA11yFresh != true) return false
        if (MyAccessibilityService.getFreshAccessibilityOffer() != null) return true
        if (!RideSessionManager.isActive()) return false
        val pending = PendingRideStore.snapshotFresh()?.takeIf { !it.isReservation } ?: return false
        val parsed =
            AccessibilityParser.parse(MyAccessibilityService.getLatestOfferScreenText())
                ?: return false
        return kotlin.math.abs(parsed.fare - pending.fare) <= 0.08 &&
            kotlin.math.abs(parsed.pickup - pending.pickup) <= 0.20 &&
            kotlin.math.abs(parsed.trip - pending.trip) <= 0.20
    }

    private fun recordSessionOcrFailure(adaptive: AdaptivePerformanceEngine.Params?) {
        sessionOcrFailureCount++
        val max = adaptive?.ocrMaxRetriesPerSession ?: return
        if (sessionOcrFailureCount >= max) {
            Log.d(
                "TripValueOCR",
                "ADAPTIVE_OCR_RETRY_CAP_REACHED failures=$sessionOcrFailureCount max=$max"
            )
        }
    }

    private fun clearSessionOcrFailures() {
        sessionOcrFailureCount = 0
        sessionNeedsDistanceRetry = false
    }

    private fun clearOfferPresentationGate(reason: String) {
        lastKey = ""
        lastSentAt = 0L
        lockedOverlayFareTrust = FareTrust.TEXT
        unconfirmedRide = null
        unconfirmedRideAtMs = 0L
        // Stale lastOverlay* values poison same-card / locked-fare checks on
        // the next Uber request. Always wipe them when the gate reopens.
        lastOverlayFare = Double.NaN
        lastOverlayPickup = Double.NaN
        lastOverlayTrip = Double.NaN
        pendingOverlayAfterCapture = null
        Log.d("TripValueOCR", "OCR Reset reason=$reason")
        overlayShownWithValidParse = false
    }

    /** Full per-ride wipe used when an offer session ends (card gone / dismiss). */
    private fun resetOcrRideSessionState() {
        isProcessing = false
        sessionFullOcrUsed = false
        lastFastScanBurstAtMs = 0L
        overlayActionInProgress = false
        overlayDismissQueued = false
        overlaySuppressedForCapture = false
        overlayMissingCardFrames = 0
        lastOverlayShownAtMs = 0L
        overlayDismissedAtMs = 0L
        overlayHoldUntilMs = 0L
        paymentDetectionGeneration += 1L
        currentFrameTripMinutes = null
        currentOverlayIsEnglishOffer = false
        displayedReservationKey = ""
        displayedReservationTrip = null
        reservationMissingFrames = 0
        overlayAutoHideRunnable?.let(mainHandler::removeCallbacks)
        overlayAutoHideRunnable = null
        overlayWatchdogRunnable?.let { handler.removeCallbacks(it) }
        overlayWatchdogRunnable = null
        clearOfferPresentationGate("session_finished")
        resetOcrContentDedupState("session_finished")
        PaymentCache.clear()
        lastPaymentCardCash = null
        lastPaymentCardKey = ""
        suppressOverlayUntilMs = 0L
        suppressedFare = Double.NaN
        suppressedPickup = Double.NaN
        suppressedTrip = Double.NaN
        consecutiveNoCardFrames = 0
        sessionOcrFailureCount = 0
        lastFullOcrStartedAtMs = 0L
        pendingOverlayAfterCapture = null
        rideDetectionCoordinator.invalidateCardCache("session_finished")
        Log.d("TripValueOCR", "FULL_RESET reason=session_finished")
        Log.d("TripValueOCR", "LIFECYCLE_RESET reason=session_finished")
        Log.d("TripValueOCR", "Overlay Cleared reason=session_finished")
    }

    private fun finishCurrentRideSession(reason: String) {
        RideSessionManager.finishSession(reason)
    }

    /** Auto-hide / card-gone: end session so Ride #2 cannot inherit stale gates. */
    private fun finishSessionAfterOverlayHidden(reason: String) {
        if (
            RideSessionManager.isActive() ||
            lastKey.isNotEmpty() ||
            PendingRideStore.hasFresh()
        ) {
            finishCurrentRideSession(reason)
        }
    }

    private fun offerPresentationKey(parsed: ParsedRide): String =
        "${parsed.isReservation}-${parsed.fare}-${parsed.pickup}-${parsed.trip}"

    /** Binds presentation to a new session when fare/distances identify a different card. */
    private fun ensureSessionForPresentation(parsed: ParsedRide, key: String): RideSessionManager.RideSession {
        val presented = PresentedRideStore.snapshotFresh()
        val differentFromPresented = presented != null &&
            (
                kotlin.math.abs(parsed.fare - presented.fare) > 0.08 ||
                    kotlin.math.abs(parsed.pickup - presented.pickup) > 0.20 ||
                    kotlin.math.abs(parsed.trip - presented.trip) > 0.20
                )
        val differentFromLastOverlay =
            !lastOverlayFare.isNaN() &&
                (
                    kotlin.math.abs(parsed.fare - lastOverlayFare) > 0.08 ||
                        kotlin.math.abs(parsed.pickup - lastOverlayPickup) > 0.20 ||
                        kotlin.math.abs(parsed.trip - lastOverlayTrip) > 0.20
                    )
        val differentFromLastKey = lastKey.isNotEmpty() && key != lastKey
        return if (
            RideSessionManager.isActive() &&
            (differentFromPresented || differentFromLastOverlay || differentFromLastKey)
        ) {
            RideSessionManager.startNewSession("ocr_different_offer")
        } else {
            RideSessionManager.ensureActiveSession("ocr_present")
        }
    }

    /**
     * Non-compact phones keep the one-banner-per-card gate until card_gone
     * clears lastKey. Compact phones allow the same key again after 10 s.
     */
    private fun shouldSkipDuplicatePresentation(
        key: String,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (key != lastKey) return false
        if (isCompactScreen()) {
            return now - lastSentAt <= 10_000L
        }
        Log.d("TripValueOCR", "SHOW_SKIPPED_ALREADY_PRESENTED key=$key")
        return true
    }

    private enum class FareTrust {
        TEXT,
        ACCESSIBILITY,
        DIGIT
    }

    /** Compact phones: single fast path from PendingRideStore on accessibility offer. */
    private fun showCompactPendingOfferFromStore(source: String) {
        val pending = PendingRideStore.snapshotFresh()?.takeIf { !it.isReservation }
        if (pending == null) {
            handler.post { captureAndAnalyze() }
            return
        }
        val overlayVisible = overlayView != null || overlayCloseView != null
        val replacingOffer = overlayVisible &&
            (
                lastOverlayFare.isNaN() ||
                    kotlin.math.abs(pending.fare - lastOverlayFare) > 0.08 ||
                    kotlin.math.abs(pending.pickup - lastOverlayPickup) > 0.20 ||
                    kotlin.math.abs(pending.trip - lastOverlayTrip) > 0.20
                )
        if (replacingOffer) {
            clearOfferPresentationGate("compact_new_offer")
            suppressOverlayUntilMs = 0L
            suppressedFare = Double.NaN
            suppressedPickup = Double.NaN
            suppressedTrip = Double.NaN
            removeOverlay()
            Log.d("TripValueOCR", "COMPACT_OVERLAY_REPLACED source=$source fare=${pending.fare}")
            Log.i(
                "TripValueOCR",
                "Overlay Updated session=${RideSessionManager.currentSessionId()} " +
                    "source=$source fare=${pending.fare}"
            )
        }
        RideSessionManager.ensureActiveSession("compact_pending_offer")
        RideSessionManager.updateState(
            RideSessionState.ANALYZING,
            "compact source=$source fare=${pending.fare}"
        )
        val parsedRide = RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_OBJECT_CREATION) {
            ParsedRide(
                fare = pending.fare,
                pickup = pending.pickup,
                trip = pending.trip,
                requiresSecondFrame = false,
                fareTrust = FareTrust.ACCESSIBILITY,
                isCashPayment = pending.isCashPayment
            )
        }
        Log.d(
            "TripValueOCR",
            "COMPACT_PENDING_OFFER source=$source fare=${pending.fare} " +
                "pickup=${pending.pickup} trip=${pending.trip}"
        )
        handleParsedRide(
            parsedRide,
            compactForceReplace = replacingOffer
        )
    }

    /** All phones: present a fully parsed accessibility offer without OCR. */
    private fun showPendingOfferFromAccessibility(source: String) {
        val pending = PendingRideStore.snapshotFresh()?.takeIf { !it.isReservation }
            ?: MyAccessibilityService.getFreshAccessibilityOffer()?.takeIf { !it.isReservation }
        if (pending == null) {
            handler.post { captureAndAnalyze() }
            return
        }
        val overlayVisible = overlayView != null || overlayCloseView != null
        val replacingOffer = overlayVisible &&
            (
                lastOverlayFare.isNaN() ||
                    kotlin.math.abs(pending.fare - lastOverlayFare) > 0.08 ||
                    kotlin.math.abs(pending.pickup - lastOverlayPickup) > 0.20 ||
                    kotlin.math.abs(pending.trip - lastOverlayTrip) > 0.20
                )
        if (replacingOffer) {
            clearOfferPresentationGate("accessibility_new_offer")
            removeOverlay()
        }
        RideSessionManager.ensureActiveSession("accessibility_pending_offer")
        RideSessionManager.updateState(
            RideSessionState.ANALYZING,
            "accessibility source=$source fare=${pending.fare}"
        )
        val parsedRide = RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_OBJECT_CREATION) {
            ParsedRide(
                fare = pending.fare,
                pickup = pending.pickup,
                trip = pending.trip,
                requiresSecondFrame = false,
                fareTrust = FareTrust.ACCESSIBILITY,
                isCashPayment = pending.isCashPayment
            )
        }
        Log.d(
            "TripValueOCR",
            "ACCESSIBILITY_PENDING_OFFER source=$source fare=${pending.fare} " +
                "pickup=${pending.pickup} trip=${pending.trip}"
        )
        handleParsedRide(
            parsedRide,
            compactForceReplace = replacingOffer
        )
    }

    /** Non-compact phones: accessibility text is fast and reliable when present. */
    private fun tryAccessibilityArabicOffer(): ParsedRide? {
        MyAccessibilityService.getFreshAccessibilityOffer()?.let { fresh ->
            return RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_OBJECT_CREATION) {
                ParsedRide(
                    fare = fresh.fare,
                    pickup = fresh.pickup,
                    trip = fresh.trip,
                    requiresSecondFrame = false,
                    fareTrust = FareTrust.ACCESSIBILITY,
                    isCashPayment = fresh.isCashPayment
                )
            }
        }

        // After a finished session, stale pending / screen text must never
        // re-feed Ride #N-1 into the next analysis cycle.
        if (!RideSessionManager.isActive()) {
            return null
        }

        val screenParsed =
            AccessibilityParser.parse(MyAccessibilityService.getLatestOfferScreenText())
                ?: return null

        PendingRideStore.snapshotFresh()?.takeIf { !it.isReservation }?.let { pending ->
            val matchesScreen =
                kotlin.math.abs(screenParsed.fare - pending.fare) <= 0.08 &&
                    kotlin.math.abs(screenParsed.pickup - pending.pickup) <= 0.20 &&
                    kotlin.math.abs(screenParsed.trip - pending.trip) <= 0.20
            if (matchesScreen) {
                return ParsedRide(
                    fare = pending.fare,
                    pickup = pending.pickup,
                    trip = pending.trip,
                    requiresSecondFrame = false,
                    fareTrust = FareTrust.ACCESSIBILITY,
                    isCashPayment = pending.isCashPayment
                )
            }
            Log.d(
                "TripValueOCR",
                "STALE_PENDING_IGNORED pendingFare=${pending.fare} screenFare=${screenParsed.fare}"
            )
        }

        return ParsedRide(
            fare = screenParsed.fare,
            pickup = screenParsed.pickup,
            trip = screenParsed.trip,
            requiresSecondFrame = false,
            fareTrust = FareTrust.ACCESSIBILITY,
            isCashPayment =
                MyAccessibilityService.parsePaymentMethodFromScreenText(
                    MyAccessibilityService.getLatestOfferScreenText()
                ) ?: false
        )
    }

    /**
     * A71 golden path: digit OCR first, then text/full fare fallbacks.
     * Returns true when a fare was shown.
     */
    private fun processStandardArabicFarePath(
        bitmap: Bitmap,
        fullResult: Text,
        parsedTextCard: RideCardParser.RideValues?,
        distances: List<Double>,
        ocrText: String
    ): Boolean {
        val fareRects = listOfNotNull(
            findFareImageRect(fullResult, expandOcrBlock = true),
            findFareImageRect(fullResult, expandOcrBlock = false),
            findFareImageRect(fullResult, forceProductAnchor = true)
        ).distinctBy { "${it.left}:${it.top}:${it.right}:${it.bottom}" }

        val imageFareCandidates = mutableListOf<Double>()
        for ((attempt, fareRect) in fareRects.withIndex()) {
            val detectedFare = ArabicDigitImageReader.detect(
                context = this,
                source = bitmap,
                fareRect = fareRect,
                pickup = distances[0],
                trip = distances[1]
            )
            Log.d(
                "TripValueOCR",
                "FARE_IMAGE_ATTEMPT=${attempt + 1}/${fareRects.size} rect=$fareRect result=$detectedFare"
            )
            detectedFare?.let(imageFareCandidates::add)
            if (attempt == 0 && detectedFare != null) break
        }
        selectCompleteFareCandidate(imageFareCandidates)?.let { imageFare ->
            Log.d(
                "TripValueOCR",
                "FAST_PARSED_DIGIT_IMAGE_FARE fare=$imageFare pickup=${distances[0]} trip=${distances[1]}"
            )
            showParsedRideAfterCleanCapture(
                ParsedRide(
                    fare = imageFare,
                    pickup = distances[0],
                    trip = distances[1],
                    requiresSecondFrame = false,
                    fareTrust = FareTrust.DIGIT
                ),
                bitmap = bitmap,
                fullResult = fullResult,
                ocrText = ocrText
            )
            return true
        }

        val textFare = if (parsedTextCard?.source == "spatial_fare_near_uber_card") {
            Log.d(
                "TripValueOCR",
                "SKIP_ARABIC_SPATIAL_TEXT_FALLBACK fare=${parsedTextCard.fare}"
            )
            null
        } else {
            findBestTextFareFromBlocks(fullResult, distances[0], distances[1])
        }
        if (textFare != null) {
            Log.d(
                "TripValueOCR",
                "FAST_PARSED_TEXT_FARE fare=$textFare pickup=${distances[0]} trip=${distances[1]}"
            )
            showParsedRideAfterCleanCapture(
                ParsedRide(
                    fare = textFare,
                    pickup = distances[0],
                    trip = distances[1]
                ),
                bitmap = bitmap,
                fullResult = fullResult,
                ocrText = ocrText
            )
            return true
        }

        val fullFare = detectPriceV2FromBlocks(fullResult, bitmap.width, bitmap.height)
        if (fullFare != null && isPlausibleRideValue(fullFare, distances[0], distances[1])) {
            Log.d(
                "TripValueOCR",
                "FAST_PARSED_FULL_FARE fare=$fullFare pickup=${distances[0]} trip=${distances[1]}"
            )
            showParsedRideAfterCleanCapture(
                ParsedRide(
                    fare = fullFare,
                    pickup = distances[0],
                    trip = distances[1]
                ),
                bitmap = bitmap,
                fullResult = fullResult,
                ocrText = ocrText
            )
            return true
        } else if (fullFare != null) {
            Log.d("TripValueOCR", "FAST_FULL_FARE_REJECTED fare=$fullFare distances=$distances")
        }
        return false
    }

    private fun cropUberOfferArea(bitmap: Bitmap): Bitmap {
        // PriceDetector V2: one OCR pass on full screen.
        return bitmap
    }

    private fun saveDebugBitmapIfNeeded(fullBitmap: Bitmap, ocrBitmap: Bitmap) {
        if (CPUOptimizer.shouldDeferDebugScreenshots()) return
        val now = System.currentTimeMillis()
        if (now - lastDebugSavedAt < 60000) return

        lastDebugSavedAt = now

        try {
            val dir = File(
                getExternalFilesDir(null),
                "tripvalue_ocr_debug"
            )

            if (!dir.exists()) {
                dir.mkdirs()
            }

            // Keep diagnostics useful without letting screenshots consume
            // gigabytes and slow OCR down on phones with limited storage.
            dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("ocr_") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(22)
                ?.forEach { it.delete() }

            val fullFile = File(dir, "ocr_full_${now}.jpg")
            FileOutputStream(fullFile).use { output ->
                fullBitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
            }

            val cropFile = File(dir, "ocr_crop_${now}.jpg")
            FileOutputStream(cropFile).use { output ->
                ocrBitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)
            }

            Log.d("TripValueOCR", "DEBUG_FULL=${fullFile.absolutePath}")
            Log.d("TripValueOCR", "DEBUG_CROP=${cropFile.absolutePath}")

            showDebugNotification(cropFile.absolutePath)
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Debug screenshot save failed", e)
        }
    }

    private fun showDebugNotification(path: String) {
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("TripValue OCR Debug")
            .setContentText("Crop saved")
            .setStyle(NotificationCompat.BigTextStyle().bigText(path))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(3003, notification)
    }

    private fun cropFareOnlyArea(bitmap: Bitmap): Bitmap {
        return try {
            val width = bitmap.width
            val height = bitmap.height

            // Big fare crop v2.
            // Previous crop was too low and caught rating 4.xx + bottom of price.
            // Move up to capture the full bold fare line.
            val left = (width * 0.18).toInt()
            val top = (height * 0.545).toInt()
            val cropWidth = (width * 0.78).toInt()
            val cropHeight = (height * 0.145).toInt()

            val safeLeft = left.coerceIn(0, width - 1)
            val safeTop = top.coerceIn(0, height - 1)
            val safeWidth = cropWidth.coerceAtMost(width - safeLeft).coerceAtLeast(1)
            val safeHeight = cropHeight.coerceAtMost(height - safeTop).coerceAtLeast(1)

            val crop = Bitmap.createBitmap(
                bitmap,
                safeLeft,
                safeTop,
                safeWidth,
                safeHeight
            )

            Log.d(
                "TripValueOCR",
                "FARE_BIG_CROP_V2 left=$safeLeft top=$safeTop width=$safeWidth height=$safeHeight source=${width}x$height"
            )

            preprocessFareBitmapForOcr(crop)
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Fare big crop v2 failed, using raw bitmap", e)
            bitmap
        }
    }

    private fun preprocessFareBitmapForOcr(source: Bitmap): Bitmap {
        // Upscale + gentle grayscale/contrast for the big fare digits only.
        // We avoid hard thresholding because Arabic/large Uber digits lose shapes.
        val scale = 4
        val scaled = Bitmap.createScaledBitmap(
            source,
            source.width * scale,
            source.height * scale,
            false
        )

        val output = Bitmap.createBitmap(
            scaled.width,
            scaled.height,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(output)
        val paint = Paint()
        canvas.drawBitmap(scaled, 0f, 0f, paint)

        val pixels = IntArray(output.width * output.height)
        output.getPixels(pixels, 0, output.width, 0, 0, output.width, output.height)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)

            var gray = ((r * 0.299) + (g * 0.587) + (b * 0.114)).toInt()

            // Gentle contrast boost only.
            gray = ((gray - 128) * 1.55 + 128).toInt().coerceIn(0, 255)

            pixels[i] = Color.rgb(gray, gray, gray)
        }

        output.setPixels(pixels, 0, output.width, 0, 0, output.width, output.height)

        if (scaled != source) {
            scaled.recycle()
        }

        return output
    }


    private fun saveFareDebugBitmapIfNeeded(fareBitmap: Bitmap) {
        val now = System.currentTimeMillis()
        try {
            val dir = File(
                getExternalFilesDir(null),
                "tripvalue_ocr_debug"
            )

            if (!dir.exists()) {
                dir.mkdirs()
            }

            val fareFile = File(dir, "ocr_fare_${now}.jpg")
            FileOutputStream(fareFile).use { output ->
                fareBitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)
            }

            Log.d("TripValueOCR", "DEBUG_FARE=${fareFile.absolutePath}")
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Fare debug screenshot save failed", e)
        }
    }

    private fun cropLightFareArea(bitmap: Bitmap): Bitmap {
        return try {
            val width = bitmap.width
            val height = bitmap.height

            // Light fare crop v3:
            // Wider + higher + taller. The last crop missed 59 and 144 because
            // the price line was above the crop on some request cards.
            // We still parse line-by-line, so distance/rating lines are ignored.
            val left = (width * 0.00).toInt()
            val top = (height * 0.455).toInt()
            val cropWidth = (width * 1.00).toInt()
            val cropHeight = (height * 0.36).toInt()

            val safeLeft = left.coerceIn(0, width - 1)
            val safeTop = top.coerceIn(0, height - 1)
            val safeWidth = cropWidth.coerceAtMost(width - safeLeft).coerceAtLeast(1)
            val safeHeight = cropHeight.coerceAtMost(height - safeTop).coerceAtLeast(1)

            Log.d(
                "TripValueOCR",
                "LIGHT_FARE_CROP_V3 left=$safeLeft top=$safeTop width=$safeWidth height=$safeHeight source=${width}x$height"
            )

            Bitmap.createBitmap(bitmap, safeLeft, safeTop, safeWidth, safeHeight)
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Light fare crop v3 failed", e)
            bitmap
        }
    }



    private fun saveLightFareDebugBitmapIfNeeded(fareBitmap: Bitmap) {
        val now = System.currentTimeMillis()
        if (now - lastDebugSavedAt < 20000) return

        try {
            val dir = File(getExternalFilesDir(null), "tripvalue_ocr_debug")

            if (!dir.exists()) {
                dir.mkdirs()
            }

            val fareFile = File(dir, "ocr_light_fare_${now}.jpg")
            FileOutputStream(fareFile).use { output ->
                fareBitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)
            }

            Log.d("TripValueOCR", "DEBUG_LIGHT_FARE=${fareFile.absolutePath}")
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Light fare debug save failed", e)
        }
    }

    private fun extractFareFromLargestLightBlock(result: Text): Double? {
        data class BlockCandidate(
            val text: String,
            val decodedText: String,
            val value: Double,
            val width: Int,
            val height: Int,
            val area: Int,
            val top: Int,
            val left: Int,
            val score: Int
        )

        fun isRating(value: Double): Boolean = value in 3.5..5.0

        fun normalizeDigits(s: String): String {
            return s
                .replace("٠", "0")
                .replace("١", "1")
                .replace("٢", "2")
                .replace("٣", "3")
                .replace("٤", "4")
                .replace("٥", "5")
                .replace("٦", "6")
                .replace("٧", "7")
                .replace("٨", "8")
                .replace("٩", "9")
                .replace("٬", "")
                .replace("٫", ".")
                .replace("،", ".")
                .replace(",", ".")
        }

        fun isBadBlockText(s: String): Boolean {
            val lower = s.lowercase()
            return lower.contains("uberx") ||
                lower.contains("saver") ||
                lower.contains("5aver") ||
                lower.contains("scooter") ||
                lower.contains("5c00ter") ||
                lower.contains("sc00ter") ||
                lower.contains("pickup") ||
                lower.contains("trip") ||
                lower.contains("road") ||
                lower.contains("r0ad") ||
                lower.contains("km") ||
                lower.contains("كلم") ||
                lower.contains("(") ||
                lower.contains(")") ||
                lower.contains("%") ||
                Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(lower)
        }

        fun decodeFareLine(raw: String): List<Double> {
            val values = mutableListOf<Double>()
            val normalized = normalizeDigits(raw)

            Regex("""\d{2,3}\.\d{1,2}""").findAll(normalized).forEach { match ->
                match.value.toDoubleOrNull()?.let { value ->
                    if (value in 20.0..7000.0 && !isRating(value)) {
                        values.add(value)
                    }
                }
            }

            Regex("""\b\d{4,5}\b""").findAll(normalized).forEach { match ->
                val x = match.value
                val value = (x.dropLast(2) + "." + x.takeLast(2)).toDoubleOrNull()
                if (value != null && value in 20.0..7000.0 && !isRating(value)) {
                    values.add(value)
                }
            }

            Regex("""[Yy][rR]?[0Oo](?:\.|,|٫|،)(\d{1,2})""").find(normalized)?.let { m ->
                val dec = m.groupValues[1].padEnd(2, '0').take(2)
                "70.$dec".toDoubleOrNull()?.let(values::add)
            }

            Regex("""[fF](\d)(?:\.|,|٫|،)(\d{1,2})""").find(normalized)?.let { m ->
                val whole = "7${m.groupValues[1]}"
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                "$whole.$dec".toDoubleOrNull()?.let(values::add)
            }

            val decoded = normalized
                .replace("P", "6")
                .replace("p", "6")
                .replace("Y", "7")
                .replace("y", "7")
                .replace("T", "7")
                .replace("B", "8")
                .replace("E", "6")
                .replace("V", "7")
                .replace("v", "7")
                .replace("A", "4")
                .replace("€", "4")
                .replace("£", "4")
                .replace("-", "4")
                .replace("–", "4")
                .replace("O", "0")
                .replace("o", "0")
                .replace("i", "1")
                .replace("I", "1")
                .replace("l", "1")
                .replace("S", "5")
                .replace("s", "5")
                .replace("r", "")
                .replace("R", "")
                .replace(" ", "")

            Regex("""(\d{2,3})\.(\d{1,2})""").findAll(decoded).forEach { m ->
                val whole = m.groupValues[1]
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                "$whole.$dec".toDoubleOrNull()?.let { value ->
                    if (value in 20.0..7000.0 && !isRating(value)) {
                        values.add(value)
                    }
                }
            }

            return values.distinct()
        }

        val blockCandidates = mutableListOf<BlockCandidate>()

        for (block in result.textBlocks) {
            val ownOverlayText = block.text.lowercase()
            if (
                ownOverlayText.contains("egp") &&
                ownOverlayText.contains("pickup") &&
                ownOverlayText.contains("trip")
            ) {
                Log.d("TripValueOCR", "SKIP_OWN_OVERLAY_BLOCK=${block.text}")
                continue
            }
            val box = block.boundingBox ?: continue
            val raw = normalizeText(block.text).trim()
            if (raw.isEmpty()) continue

            val w = box.width()
            val h = box.height()
            val area = w * h

            Log.d(
                "TripValueOCR",
                "LIGHT_BLOCK text=$raw w=$w h=$h area=$area x=${box.left} y=${box.top}"
            )

            if (isBadBlockText(raw)) continue

            val values = decodeFareLine(raw)
            for (value in values) {
                val score = area + (h * 120) - kotlin.math.abs(box.top - 120)
                blockCandidates.add(
                    BlockCandidate(
                        text = raw,
                        decodedText = raw,
                        value = value,
                        width = w,
                        height = h,
                        area = area,
                        top = box.top,
                        left = box.left,
                        score = score
                    )
                )
            }
        }

        if (blockCandidates.isEmpty()) {
            Log.d("TripValueOCR", "LIGHT_BLOCK_FARE_MISSING")
            return null
        }

        val best = blockCandidates.maxByOrNull { it.score }

        Log.d(
            "TripValueOCR",
            "LIGHT_BLOCK_FARE=${best?.value} text=${best?.text} w=${best?.width} h=${best?.height} area=${best?.area} score=${best?.score}"
        )

        return best?.value
    }

    private fun extractFareFromLightCrop(text: String): Double? {
        val normalized = normalizeText(text)

        fun isRating(value: Double): Boolean = value in 3.5..5.0

        fun isBadFareLine(line: String): Boolean {
            val l = line.lowercase()
            return l.contains("pickup") ||
                l.contains("trip") ||
                l.contains("road") ||
                l.contains("r0ad") ||
                l.contains("(") ||
                l.contains(")") ||
                l.contains("km") ||
                l.contains("كلم") ||
                l.contains("%") ||
                Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(l)
        }

        val lines = normalized
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val cleanLines = lines.filterNot { isBadFareLine(it) }

        Log.d("TripValueOCR", "LIGHT_FARE_LINES=$cleanLines")

        for (line in cleanLines) {
            Log.d("TripValueOCR", "LIGHT_FARE_LINE=$line")
        }

        val candidates = mutableListOf<Double>()

        fun normalizeDigits(s: String): String {
            return s
                .replace("٠", "0")
                .replace("١", "1")
                .replace("٢", "2")
                .replace("٣", "3")
                .replace("٤", "4")
                .replace("٥", "5")
                .replace("٦", "6")
                .replace("٧", "7")
                .replace("٨", "8")
                .replace("٩", "9")
                .replace("٬", "")
                .replace("٫", ".")
                .replace("،", ".")
                .replace(",", ".")
        }

        val textForFare = cleanLines.joinToString("\n")
        val digitNormalized = normalizeDigits(textForFare)

        val currencyPatterns = listOf(
            Regex("""(\d+(?:[.,]\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE),
            Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in currencyPatterns) {
            val value = pattern
                .find(digitNormalized)
                ?.groupValues
                ?.getOrNull(1)
                ?.replace(",", ".")
                ?.toDoubleOrNull()

            if (value != null && value in 10.0..7000.0 && !isRating(value)) {
                candidates.add(value)
                Log.d("TripValueOCR", "LIGHT_FARE_CURRENCY=$value")
            }
        }

        Regex("""\d{2,3}\.\d{1,2}""").findAll(digitNormalized).forEach { match ->
            match.value.toDoubleOrNull()?.let { value ->
                if (value in 20.0..7000.0 && !isRating(value)) {
                    candidates.add(value)
                    Log.d("TripValueOCR", "LIGHT_FARE_DECIMAL=$value raw=${match.value}")
                }
            }
        }

        Regex("""\b\d{4,5}\b""").findAll(digitNormalized).forEach { match ->
            val raw = match.value
            val value = (raw.dropLast(2) + "." + raw.takeLast(2)).toDoubleOrNull()
            if (value != null && value in 20.0..7000.0 && !isRating(value)) {
                candidates.add(value)
                Log.d("TripValueOCR", "LIGHT_FARE_JOINED=$value raw=$raw")
            }
        }

        for (line in cleanLines) {
            val rawLine = normalizeDigits(line)

            if (isRating(rawLine.toDoubleOrNull() ?: -1.0)) {
                Log.d("TripValueOCR", "LIGHT_FARE_SKIP_RATING_LINE=$line")
                continue
            }

            // Yr0.40 / Yro.40 / Yr0,i0 => 70.40 / 70.10
            Regex("""[Yy][rR]?[0Oo](?:\.|,|٫|،)(\d{1,2})""").find(rawLine)?.let { m ->
                val dec = m.groupValues[1].padEnd(2, '0').take(2)
                val fixed = "70.$dec".toDoubleOrNull()
                if (fixed != null && fixed in 20.0..7000.0) {
                    candidates.add(fixed)
                    Log.d("TripValueOCR", "LIGHT_FARE_FIXED_YR0=$fixed raw=$line")
                }
            }

            // f1.17 / F1.17 => 71.17
            Regex("""[fF](\d)(?:\.|,|٫|،)(\d{1,2})""").find(rawLine)?.let { m ->
                val whole = "7${m.groupValues[1]}"
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                val fixed = "$whole.$dec".toDoubleOrNull()
                if (fixed != null && fixed in 20.0..7000.0) {
                    candidates.add(fixed)
                    Log.d("TripValueOCR", "LIGHT_FARE_FIXED_F1=$fixed raw=$line")
                }
            }

            Regex("""^\s*([6-9])\.(\d{1,2})\s*$""").find(rawLine)?.let { m ->
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                val fixed = "6${m.groupValues[1]}.$dec".toDoubleOrNull()
                if (fixed != null && fixed in 60.0..99.99) {
                    candidates.add(fixed)
                    Log.d("TripValueOCR", "LIGHT_FARE_FIXED_MISSING_LEADING_6=$fixed raw=$line")
                }
            }

            Regex("""[Pp].*[rR].*[0Oo](?:\.|,|٫|،)[0Oo]""").find(rawLine)?.let {
                candidates.add(60.0)
                Log.d("TripValueOCR", "LIGHT_FARE_FIXED_PR00=60.0 raw=$line")
            }

            val decoded = rawLine
                .replace("P", "6")
                .replace("p", "6")
                .replace("Y", "7")
                .replace("y", "7")
                .replace("T", "7")
                .replace("B", "8")
                .replace("E", "6")
                .replace("V", "7")
                .replace("v", "7")
                .replace("A", "4")
                .replace("€", "4")
                .replace("£", "4")
                .replace("-", "4")
                .replace("–", "4")
                .replace("O", "0")
                .replace("o", "0")
                .replace("i", "1")
                .replace("I", "1")
                .replace("l", "1")
                .replace("S", "5")
                .replace("s", "5")
                .replace("r", "")
                .replace("R", "")
                .replace(" ", "")

            Log.d("TripValueOCR", "LIGHT_FARE_DECODE_LINE raw=$line decoded=$decoded")

            Regex("""(\d{2,3})\.(\d{1,2})""").findAll(decoded).forEach { m ->
                val whole = m.groupValues[1]
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                "$whole.$dec".toDoubleOrNull()?.let { value ->
                    if (value in 20.0..7000.0 && !isRating(value)) {
                        candidates.add(value)
                        Log.d("TripValueOCR", "LIGHT_FARE_DECODED=$value decoded=$decoded")
                    }
                }
            }

            Regex("""\d?(\d{3})\.(\d{1,2})""").find(decoded)?.let { m ->
                val whole = m.groupValues[1]
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                "$whole.$dec".toDoubleOrNull()?.let { value ->
                    if (value in 20.0..7000.0 && !isRating(value)) {
                        candidates.add(value)
                        Log.d("TripValueOCR", "LIGHT_FARE_TAIL_DECODED=$value decoded=$decoded")
                    }
                }
            }

            Regex("""(?:^|\D)(\d{3})(?:\D|$)""").find(decoded)?.let { m ->
                val value = m.groupValues[1].toDoubleOrNull()
                if (value != null && value in 20.0..7000.0 && !isRating(value)) {
                    candidates.add(value)
                    Log.d("TripValueOCR", "LIGHT_FARE_INT3=$value decoded=$decoded")
                }
            }
        }

        val safe = candidates
            .filter { it in 20.0..7000.0 }
            .filter { !isRating(it) }
            .distinct()

        Log.d("TripValueOCR", "LIGHT_FARE_CANDIDATES=$safe")

        return safe.maxOrNull()
    }





    private fun imageToBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer: ByteBuffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val bitmap = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )

        bitmap.copyPixelsFromBuffer(buffer)

        return Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
    }

    private fun handleParsedRide(
        parsed: ParsedRide,
        compactForceReplace: Boolean = false,
        ocrText: String? = null,
        paymentBitmap: Bitmap? = null,
        paymentFullResult: Text? = null
    ) {
        RidePipelineProfiler.measure(RidePipelineProfiler.Stage.VALIDATION) {
        val presentedRide = PresentedRideStore.snapshotFresh()
        val isSwappedRepeat = presentedRide != null &&
            kotlin.math.abs(parsed.fare - presentedRide.fare) <= 0.05 &&
            kotlin.math.abs(parsed.pickup - presentedRide.trip) <= 0.20 &&
            kotlin.math.abs(parsed.trip - presentedRide.pickup) <= 0.20
        if (isSwappedRepeat) {
            Log.d(
                "TripValueOCR",
                "REJECTED_SWAPPED_REPEAT fare=${parsed.fare} " +
                    "pickup=${parsed.pickup} trip=${parsed.trip}"
            )
            return
        }

        if (!compactForceReplace && shouldRejectLockedFareChange(parsed)) {
            return
        }

        if (SystemClock.elapsedRealtime() < suppressOverlayUntilMs) {
            val sameDismissedRide =
                !suppressedFare.isNaN() &&
                !suppressedPickup.isNaN() &&
                    !suppressedTrip.isNaN() &&
                    kotlin.math.abs(parsed.fare - suppressedFare) <= 0.02 &&
                    kotlin.math.abs(parsed.pickup - suppressedPickup) <= 0.20 &&
                    kotlin.math.abs(parsed.trip - suppressedTrip) <= 0.20
            if (sameDismissedRide) {
                Log.d("TripValueOCR", "OVERLAY_SUPPRESSED_SAME_DISMISSED_RIDE")
                return
            }

            // Immediately after Uber replaces/closes a card, its transitional
            // frame can briefly lose the leading digit (128.76 -> 28.76, or
            // 11.6 km -> 1.6 km). Ignore only that narrowly identified frame;
            // every genuinely different offer remains on the zero-delay path.
            val transitionAgeMs = SystemClock.elapsedRealtime() - overlayDismissedAtMs
            val samePickup = !suppressedPickup.isNaN() &&
                kotlin.math.abs(parsed.pickup - suppressedPickup) <= 0.20
            val truncatedFare = !suppressedFare.isNaN() &&
                suppressedFare >= 100.0 && parsed.fare < 100.0 &&
                kotlin.math.abs((suppressedFare % 100.0) - parsed.fare) <= 0.08
            val truncatedTrip = !suppressedTrip.isNaN() &&
                suppressedTrip >= 10.0 && parsed.trip < 10.0 &&
                kotlin.math.abs((suppressedTrip % 10.0) - parsed.trip) <= 0.20
            if (transitionAgeMs in 0L..1_200L && samePickup && (truncatedFare || truncatedTrip)) {
                Log.d(
                    "TripValueOCR",
                    "TRANSITIONAL_FRAME_REJECTED fare=${parsed.fare} " +
                        "pickup=${parsed.pickup} trip=${parsed.trip} ageMs=$transitionAgeMs"
                )
                return
            }

            // A genuinely different offer must never wait for the old card's
            // suppression timeout.
            suppressOverlayUntilMs = 0L
            suppressedFare = Double.NaN
            suppressedPickup = Double.NaN
            suppressedTrip = Double.NaN
            Log.d("TripValueOCR", "OVERLAY_SUPPRESSION_CLEARED_FOR_NEW_RIDE")
        }

        if (parsed.requiresSecondFrame) {
            val overlayVisible = overlayView != null || overlayCloseView != null
            if (overlayVisible && !isCompactScreen() && lockedOverlayFareTrust >= FareTrust.ACCESSIBILITY) {
                Log.d(
                    "TripValueOCR",
                    "OVERLAY_FARE_LOCKED_SKIP_SECOND_FRAME fare=${parsed.fare} locked=$lockedOverlayFareTrust"
                )
                return
            }
            if (overlayVisible) {
                val sameDistances = !lastOverlayPickup.isNaN() && !lastOverlayTrip.isNaN() &&
                    kotlin.math.abs(parsed.pickup - lastOverlayPickup) <= 0.20 &&
                    kotlin.math.abs(parsed.trip - lastOverlayTrip) <= 0.20
                val differentFare = !lastOverlayFare.isNaN() &&
                    kotlin.math.abs(parsed.fare - lastOverlayFare) > 0.08
                if (!sameDistances || !differentFare) {
                    return
                }
                val nowElapsed = SystemClock.elapsedRealtime()
                val previous = unconfirmedRide
                val agreesWithPrevious =
                    previous != null &&
                        nowElapsed - unconfirmedRideAtMs <= 2_500L &&
                        kotlin.math.abs(previous.fare - parsed.fare) <= 0.08 &&
                        kotlin.math.abs(previous.pickup - parsed.pickup) <= 0.20 &&
                        kotlin.math.abs(previous.trip - parsed.trip) <= 0.20

                if (!agreesWithPrevious) {
                    unconfirmedRide = parsed
                    unconfirmedRideAtMs = nowElapsed
                    Log.d(
                        "TripValueOCR",
                        "FARE_AWAITING_SECOND_FRAME_UPDATE fare=${parsed.fare} pickup=${parsed.pickup} trip=${parsed.trip}"
                    )
                    return
                }
                Log.d("TripValueOCR", "FARE_CONFIRMED_UPDATE fare=${parsed.fare}")
                unconfirmedRide = null
                unconfirmedRideAtMs = 0L
                lockedOverlayFareTrust = FareTrust.TEXT
                lastKey = ""
            } else {
                Log.d(
                    "TripValueOCR",
                    "FARE_ACCEPTED_FIRST_FRAME fare=${parsed.fare} pickup=${parsed.pickup} trip=${parsed.trip}"
                )
            }
        } else {
            Log.d("TripValueOCR", "FARE_ACCEPTED_SPATIAL_IMAGE_FIRST_FRAME fare=${parsed.fare}")
        }
        unconfirmedRide = null
        unconfirmedRideAtMs = 0L

        // Never display a decimal fragment as the full fare. All supported
        // Uber cards in this app use fares from 10 through 7000 EGP.
        if (parsed.fare !in 10.0..7000.0) {
            Log.d("TripValueOCR", "REJECTED_FARE_RANGE fare=${parsed.fare}")
            return
        }

        val pickupInRange = parsed.isReservation || parsed.pickup in 0.1..50.0
        if (!pickupInRange || parsed.trip !in 0.1..500.0) {
            Log.d(
                "TripValueOCR",
                "REJECTED_DISTANCE_RANGE pickup=${parsed.pickup} trip=${parsed.trip}"
            )
            return
        }
        }

        val totalDistance = parsed.pickup + parsed.trip
        val calculation = RidePipelineProfiler.measure(RidePipelineProfiler.Stage.CALCULATION) {
            val settings = evaluationSettings()
            val evaluatedDistance = if (parsed.isReservation) {
                parsed.trip
            } else if (settings.includePickup) {
                totalDistance
            } else {
                parsed.trip
            }
            val computedRate = parsed.fare / max(0.1, evaluatedDistance)

            // حماية أخيرة: لو السعر كبير بشكل مش منطقي مقارنة بالمسافة، غالبًا OCR غلط.
            // مثال 480 من تقييم 4.80 أو 257 من عنوان.
            if (!parsed.isReservation && parsed.fare >= 250.0 && totalDistance < 10.0) {
                Log.d(
                    "TripValueOCR",
                    "REJECTED_SUSPICIOUS_FARE fare=${parsed.fare} total=$totalDistance rate=$computedRate"
                )
                return@measure null
            }

            // الحساب الصحيح:
            // fare / (pickupDistance + tripDistance)
            val rejected =
                !parsed.isReservation &&
                    settings.enableTimeFilter &&
                    parsed.tripMinutes != null &&
                    parsed.tripMinutes > settings.maxTripMinutes
            val good = computedRate >= settings.minimumRate && !rejected
            Triple(computedRate, good, rejected to settings)
        } ?: return
        val rate = calculation.first
        val isGood = calculation.second
        val timeRejected = calculation.third.first
        val evaluation = calculation.third.second

        val key = offerPresentationKey(parsed)
        val now = System.currentTimeMillis()

        // Unlike normal offers, a reservation details page may remain open for
        // minutes. Auto-hiding the banner must not allow the same reservation
        // to be parsed and shown again every ten seconds. A different fare or
        // distance is still a different booking and is shown immediately.
        if (parsed.isReservation && key == displayedReservationKey) {
            Log.d("TripValueOCR", "RESERVATION_DUPLICATE_PRESENTATION_SKIPPED key=$key")
            return
        }

        // Present one banner per physical Uber card. Non-compact phones keep
        // the gate until card_gone clears lastKey so an auto-hidden banner
        // cannot respawn on the same card.
        if (!shouldSkipDuplicatePresentation(key, now) || compactForceReplace) {
            val session = ensureSessionForPresentation(parsed, key)
            RideSessionManager.updateState(
                RideSessionState.READY,
                "fare=${parsed.fare} pickup=${parsed.pickup} trip=${parsed.trip}"
            )
            lastKey = key
            lastSentAt = now
            if (parsed.isReservation) {
                displayedReservationKey = key
                displayedReservationTrip = parsed.trip
                reservationMissingFrames = 0
            }

            val resolvedCash = RidePipelineProfiler.measure(RidePipelineProfiler.Stage.PAYMENT_DETECTION) {
                resolvePaymentBeforeShow(
                    parsed,
                    ocrText = ocrText,
                    bitmap = paymentBitmap,
                    fullResult = paymentFullResult,
                    reservationLayout = parsed.isReservation
                )
            }
            val confirmedCash = resolvedCash.confirmedCashOrNull()
            val presentationRide = if (confirmedCash != null) {
                parsed.copy(isCashPayment = confirmedCash)
            } else {
                parsed
            }
            Log.d(
                "TripValueOCR",
                "SHOW_OVERLAY isGood=$isGood fare=${parsed.fare} pickup=${parsed.pickup} " +
                    "trip=${parsed.trip} rate=$rate minRate=${evaluation.minimumRate} " +
                    "includePickup=${evaluation.includePickup} payment=$resolvedCash"
            )
            MyAccessibilityService.peekOfferDetectionLatencyMs()?.let { latencyMs ->
                Log.d("TripValueOCR", "DETECTION_LATENCY_MS=$latencyMs source=show_overlay")
            }
            Log.i(
                "TripValueOCR",
                "Overlay Updated session=${session.id} fare=${parsed.fare} " +
                    "pickup=${parsed.pickup} trip=${parsed.trip}"
            )

            PendingRideStore.update(
                PendingRide(
                    fare = presentationRide.fare,
                    pickup = presentationRide.pickup,
                    trip = presentationRide.trip,
                    rate = rate,
                    isGood = isGood,
                    isReservation = presentationRide.isReservation,
                    tripMinutes = presentationRide.tripMinutes,
                    isCashPayment = confirmedCash ?: parsed.isCashPayment
                )
            )
            // History must use this immutable presentation snapshot, not a
            // later best-effort Accessibility parse of the same Uber card.
            PresentedRideStore.update(PendingRideStore.snapshotFresh()!!)
            lastOverlayFare = parsed.fare
            lastOverlayPickup = parsed.pickup
            lastOverlayTrip = parsed.trip
            lockedOverlayFareTrust = parsed.fareTrust
            currentOverlayIsEnglishOffer = parsed.isEnglishOffer
            currentOverlayIsReservation = parsed.isReservation
            Log.d("TripValueOCR", "PENDING_RIDE_UPDATED key=$key isGood=$isGood")

            // The overlay is the driver's time-critical UI. Android's
            // NotificationManager may block for seconds on a busy device, so
            // enqueue the overlay first and publish the secondary notification
            // only afterwards.
            clearSessionOcrFailures()
            overlayShownWithValidParse = true
            showTopOverlay(
                isGood = isGood,
                fare = presentationRide.fare,
                pickup = presentationRide.pickup,
                trip = presentationRide.trip,
                rate = rate,
                timeRejected = timeRejected,
                tripMinutes = presentationRide.tripMinutes,
                maxTripMinutes = evaluation.maxTripMinutes,
                isReservation = presentationRide.isReservation,
                paymentResolution = resolvedCash,
                pendingPaymentContext = if (resolvedCash == PaymentResolution.Pending) {
                    val paymentCrop =
                        if (
                            paymentBitmap != null &&
                            paymentFullResult != null &&
                            !paymentBitmap.isRecycled
                        ) {
                            createPaymentLabelCrop(
                                paymentBitmap,
                                paymentFullResult,
                                parsed.isReservation
                            )
                        } else {
                            null
                        }
                    PendingPaymentContext(
                        paymentCrop = paymentCrop,
                        reservationLayout = parsed.isReservation
                    )
                } else {
                    null
                }
            )

        }
    }


    private fun extractFareFromFareOnlyText(text: String): Double? {
        val normalized = normalizeText(text)
        val lowerAll = normalized.lowercase()

        Log.d("TripValueOCR", "FARE_ONLY_FULL_TEXT=$normalized")

        if (
            lowerAll.contains("egp | pickup") ||
            lowerAll.contains("egp/km") ||
            lowerAll.contains("pickup") ||
            lowerAll.contains("trip")
        ) {
            Log.d("TripValueOCR", "FARE_ONLY_IGNORED_OWN_OVERLAY")
            return null
        }

        fun rating(value: Double): Boolean = value in 3.5..5.0

        val candidates = mutableListOf<Double>()

        // 1) Explicit currency if OCR catches it.
        val currencyPatterns = listOf(
            Regex("""(\d+(?:[.,]\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE),
            Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in currencyPatterns) {
            val value = pattern.find(normalized)
                ?.groupValues
                ?.getOrNull(1)
                ?.replace(",", ".")
                ?.toDoubleOrNull()

            if (value != null && value in 10.0..7000.0 && !rating(value)) {
                candidates.add(value)
                Log.d("TripValueOCR", "FARE_BIG_CROP_EXPLICIT=$value")
            }
        }

        // 2) Arabic / western digits normalization.
        fun normalizeDigitsOnly(s: String): String {
            return s
                .replace("٠", "0")
                .replace("١", "1")
                .replace("٢", "2")
                .replace("٣", "3")
                .replace("٤", "4")
                .replace("٥", "5")
                .replace("٦", "6")
                .replace("٧", "7")
                .replace("٨", "8")
                .replace("٩", "9")
                .replace("۰", "0")
                .replace("۱", "1")
                .replace("۲", "2")
                .replace("۳", "3")
                .replace("۴", "4")
                .replace("۵", "5")
                .replace("۶", "6")
                .replace("۷", "7")
                .replace("۸", "8")
                .replace("۹", "9")
                .replace("٬", "")
                .replace("٫", ".")
                .replace("،", ".")
                .replace(",", ".")
        }

        val digitNormalized = normalizeDigitsOnly(normalized)

        Regex("""\d{2,3}\.\d{1,2}""").findAll(digitNormalized).forEach { m ->
            m.value.toDoubleOrNull()?.let { value ->
                if (value in 20.0..7000.0 && !rating(value)) {
                    candidates.add(value)
                    Log.d("TripValueOCR", "FARE_BIG_CROP_DECIMAL=$value raw=${m.value}")
                }
            }
        }

        // 3) Garbled OCR decoder from fare crop only.
        val decoded = digitNormalized
            .replace("P", "6")
            .replace("p", "6")
            .replace("Y", "7")
            .replace("y", "7")
            .replace("T", "7")
            .replace("B", "8")
            .replace("S", "5")
            .replace("s", "5")
            .replace("O", "0")
            .replace("o", "0")
            .replace("i", "1")
            .replace("I", "1")
            .replace("l", "1")
            .replace("€", "4")
            .replace("£", "4")
            .replace("-", "4")
            .replace("–", "4")
            .replace(" ", "")

        // Examples:
        // .P-.0Y -> 64.07
        // Yr0.i0 -> 70.10-ish after decoding cleanup.
        Regex("""\.?(\d{2,3})\.(\d{1,2})""").findAll(decoded).forEach { m ->
            val whole = m.groupValues[1]
            val dec = m.groupValues[2].padEnd(2, '0').take(2)
            "$whole.$dec".toDoubleOrNull()?.let { value ->
                if (value in 20.0..7000.0 && !rating(value)) {
                    candidates.add(value)
                    Log.d("TripValueOCR", "FARE_BIG_CROP_DECODED=$value decoded=$decoded")
                }
            }
        }

        // 4) If OCR reads "14474" or "23545" without separator in the fare-only crop,
        // convert to 144.74 / 235.45.
        Regex("""\b(\d{4,5})\b""").findAll(decoded).forEach { m ->
            val raw = m.groupValues[1]
            val asFare = raw.dropLast(2) + "." + raw.takeLast(2)
            asFare.toDoubleOrNull()?.let { value ->
                if (value in 20.0..7000.0 && !rating(value)) {
                    candidates.add(value)
                    Log.d("TripValueOCR", "FARE_BIG_CROP_JOINED=$value raw=$raw")
                }
            }
        }

        val safe = candidates
            .filter { it in 20.0..7000.0 }
            .filter { !rating(it) }
            .distinct()

        Log.d("TripValueOCR", "FARE_BIG_CROP_CANDIDATES=$safe")

        if (safe.isNotEmpty()) return safe.maxOrNull()

        Log.d("TripValueOCR", "FARE_BIG_CROP_REJECTED")
        return null
    }

    private data class OcrDetectedLine(
        val raw: String,
        val normalized: String,
        val box: Rect
    )

    private fun extractFareByBlockDetector(result: Text): Double? {
        val lines = result.textBlocks
            .flatMap { it.lines }
            .mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                val raw = line.text.trim()
                if (raw.isEmpty()) return@mapNotNull null
                OcrDetectedLine(
                    raw = raw,
                    normalized = normalizeText(raw),
                    box = box
                )
            }

        if (lines.isEmpty()) {
            Log.d("TripValueOCR", "BLOCK_DETECTOR_NO_LINES")
            return null
        }

        Log.d(
            "TripValueOCR",
            "BLOCK_LINES=" + lines.joinToString(" || ") {
                "${it.normalized}@[${it.box.left},${it.box.top},${it.box.right},${it.box.bottom}]"
            }
        )

        val productLine = lines
            .filter {
                val lower = it.normalized.lowercase()
                lower.contains("uberx") ||
                    lower.contains("saver") ||
                    lower.contains("5aver") ||
                    lower.contains("comfort") ||
                    lower.contains("uberxl") ||
                    lower.contains("scooter") || lower.contains("5c00ter") ||
                    lower.contains("sc00ter") || lower.contains("intercity")
            }
            .maxByOrNull { it.box.top }

        if (productLine == null) {
            Log.d("TripValueOCR", "BLOCK_DETECTOR_NO_PRODUCT")
            return null
        }

        val productCenterY = (productLine.box.top + productLine.box.bottom) / 2
        val productHeight = max(1, productLine.box.height())

        fun isOwnOverlay(line: String): Boolean {
            val lower = line.lowercase()
            return lower.contains("egp | pickup") ||
                lower.contains("egp/km") ||
                lower.contains("pickup") ||
                lower.contains("trip") ||
                lower.contains("tripvalue") ||
                lower.contains("رحلة جيدة") ||
                lower.contains("رحلة ضعيفة")
        }

        fun isBadFareLine(line: String): Boolean {
            val lower = line.lowercase()
            return isOwnOverlay(line) ||
                lower.contains("(") ||
                lower.contains(")") ||
                lower.contains("كلم") ||
                lower.contains("km") ||
                lower.contains("road") ||
                lower.contains("r0ad") ||
                lower.contains("%") ||
                Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(lower)
        }

        fun rating(value: Double): Boolean = value in 3.5..5.0

        fun explicitCurrencyValue(line: String): Double? {
            val patterns = listOf(
                Regex("""(\d+(?:\.\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE),
                Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            )

            for (pattern in patterns) {
                val value = pattern.find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (value != null && value in 10.0..7000.0 && !rating(value)) {
                    return value
                }
            }

            return null
        }

        fun decodedFareValues(line: String): List<Double> {
            val decoded = line
                .replace("P", "6")
                .replace("p", "6")
                .replace("Y", "7")
                .replace("y", "7")
                .replace("T", "7")
                .replace("B", "8")
                .replace("S", "5")
                .replace("s", "5")
                .replace("O", "0")
                .replace("o", "0")
                .replace("l", "1")
                .replace("I", "1")
                .replace("€", "4")
                .replace("£", "4")
                .replace("-", "4")
                .replace("–", "4")

            val values = mutableListOf<Double>()

            // Handles forms like ".P-.0Y" -> ".64.07" -> 64.07
            Regex("""\.?(\d{2,3})\.(\d{1,2})""").findAll(decoded).forEach { m ->
                val whole = m.groupValues[1]
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                "$whole.$dec".toDoubleOrNull()?.let(values::add)
            }

            // Handles normal decimals after decoding.
            Regex("""\d+\.\d+""").findAll(decoded).forEach { m ->
                m.value.toDoubleOrNull()?.let(values::add)
            }

            return values
                .filter { it in 20.0..7000.0 }
                .filter { !rating(it) }
                .distinct()
        }

        data class FareCandidate(
            val value: Double,
            val line: OcrDetectedLine,
            val reason: String,
            val score: Int
        )

        val candidates = mutableListOf<FareCandidate>()

        for (line in lines) {
            val norm = line.normalized
            if (isBadFareLine(norm)) continue

            val centerY = (line.box.top + line.box.bottom) / 2
            val distanceFromProduct = kotlin.math.abs(centerY - productCenterY)

            // Fare is usually very close to UberX/Saver.
            if (distanceFromProduct > productHeight * 8 + 220) continue

            explicitCurrencyValue(norm)?.let { value ->
                candidates.add(FareCandidate(value, line, "currency", 10000 - distanceFromProduct))
                continue
            }

            val normalDecimals = Regex("""\d+\.\d+""")
                .findAll(norm)
                .mapNotNull { it.value.toDoubleOrNull() }
                .filter { it !in 3.5..5.0 }
                .toList()

            for (value in normalDecimals) {
                if (value in 20.0..7000.0) {
                    candidates.add(FareCandidate(value, line, "decimal_near_product", 5000 - distanceFromProduct))
                }

                if (value in 10.0..19.99 && distanceFromProduct <= productHeight * 5 + 160) {
                    val fixed = value + 50.0
                    candidates.add(FareCandidate(fixed, line, "fixed_6x_from_low_decimal", 6500 - distanceFromProduct))
                }
            }

            for (value in decodedFareValues(line.raw)) {
                candidates.add(FareCandidate(value, line, "decoded_garbled_fare", 7000 - distanceFromProduct))
            }
        }

        if (candidates.isEmpty()) {
            Log.d("TripValueOCR", "BLOCK_DETECTOR_NO_SAFE_FARE product=${productLine.normalized}")
            return null
        }

        val best = candidates.maxWithOrNull(
            compareBy<FareCandidate> { it.score }.thenBy { it.value }
        )

        Log.d(
            "TripValueOCR",
            "BLOCK_DETECTOR_FARE=${best?.value} reason=${best?.reason} line=${best?.line?.raw}"
        )

        return best?.value
    }



    private data class PriceBlockCandidate(
        val text: String,
        val value: Double,
        val width: Int,
        val height: Int,
        val area: Int,
        val left: Int,
        val top: Int,
        val score: Int,
        val reason: String
    )

    private fun detectPriceV2FromBlocks(result: Text, screenWidth: Int, screenHeight: Int): Double? {
        fun isRating(value: Double): Boolean = value in 3.5..5.0

        val fareZone = findFareSpatialZone(result) ?: run {
            Log.d("TripValueOCR", "PRICE_V2_NO_SPATIAL_ZONE")
            return null
        }

        fun normalizeDigitsForPrice(s: String): String {
            return normalizeText(s)
                .replace("٬", "")
                .replace("٫", ".")
                .replace("،", ".")
                .replace(",", ".")
        }

        fun badPriceBlock(raw: String): Boolean {
            val lower = raw.lowercase()
            return lower.contains("uberx") ||
                lower.contains("saver") ||
                lower.contains("5aver") ||
                lower.contains("scooter") || lower.contains("5c00ter") ||
                lower.contains("sc00ter") ||
                lower.contains("pickup") ||
                lower.contains("trip") ||
                lower.contains("road") ||
                lower.contains("r0ad") ||
                lower.contains("km") ||
                lower.contains("كلم") ||
                lower.contains("(") ||
                lower.contains(")") ||
                lower.contains("%") ||
                lower.contains("egp/km") ||
                Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(lower)
        }

        fun decodedValues(raw: String): List<Pair<Double, String>> {
            val rawLowerForFare = raw.lowercase()
            if (
                rawLowerForFare.contains("parcel") ||
                rawLowerForFare.contains("storage") ||
                rawLowerForFare.contains("memory") ||
                rawLowerForFare.contains("phone") ||
                rawLowerForFare.contains("road") ||
                rawLowerForFare.contains("r0ad")
            ) {
                Log.d("TripValueOCR", "PRICE_V2_SKIP_BAD_RAW=$raw")
                return emptyList()
            }

            val values = mutableListOf<Pair<Double, String>>()

            PriceDetector.detectFromText(raw)?.let { detected ->
                values.add(detected to "price_detector_text")
            }

            val n = normalizeDigitsForPrice(raw)

            Regex("""(\d+(?:\.\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE)
                .find(n)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
                    if (it in 10.0..7000.0 && !isRating(it)) values.add(it to "currency")
                }

            Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
                .find(n)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
                    if (it in 10.0..7000.0 && !isRating(it)) values.add(it to "currency")
                }

            Regex("""\d{2,3}\.\d{1,2}""").findAll(n).forEach { m ->
                m.value.toDoubleOrNull()?.let {
                    if (it in 20.0..7000.0 && !isRating(it)) values.add(it to "decimal")
                }
            }

            Regex("""\b\d{4,5}\b""").findAll(n).forEach { m ->
                val x = m.value
                val value = (x.dropLast(2) + "." + x.takeLast(2)).toDoubleOrNull()
                if (value != null && value in 20.0..7000.0 && !isRating(value)) {
                    if (!raw.lowercase().contains("parcel")) {
                        values.add(value to "joined")
                    } else {
                        Log.d("TripValueOCR", "PRICE_V2_SKIP_JOINED_PARCEL raw=$raw value=$value")
                    }
                }
            }

            Regex("""[Yy][rR]?[0Oo](?:\.|,|٫|،)(\d{1,2})""").find(n)?.let { m ->
                val dec = m.groupValues[1].padEnd(2, '0').take(2)
                "70.$dec".toDoubleOrNull()?.let { values.add(it to "yr0") }
            }

            Regex("""[fF][tT](?:11|l1|1l)(?:\.|,|٫|،)([VvEe74]{1,2})""").find(n)?.let { m ->
                val decRaw = m.groupValues[1]
                    .replace("V", "7")
                    .replace("v", "7")
                    .replace("E", "6")
                    .replace("e", "6")
                val dec = decRaw.padEnd(2, '0').take(2)
                "144.$dec".toDoubleOrNull()?.let { values.add(it to "ft11_144") }
            }

            Regex("""[fF](\d)(?:\.|,|٫|،)(\d{1,2})""").find(n)?.let { m ->
                val whole = "7${m.groupValues[1]}"
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                "$whole.$dec".toDoubleOrNull()?.let { values.add(it to "f1") }
            }

            val decoded = n
                .replace("P", "6")
                .replace("p", "6")
                .replace("Y", "7")
                .replace("y", "7")
                .replace("T", "7")
                .replace("B", "8")
                .replace("E", "6")
                .replace("V", "7")
                .replace("v", "7")
                .replace("A", "4")
                .replace("€", "4")
                .replace("£", "4")
                .replace("-", "4")
                .replace("–", "4")
                .replace("O", "0")
                .replace("o", "0")
                .replace("i", "1")
                .replace("I", "1")
                .replace("l", "1")
                .replace("S", "5")
                .replace("s", "5")
                .replace("r", "")
                .replace("R", "")
                .replace(" ", "")

            Regex("""(\d{2,3})\.(\d{1,2})""").findAll(decoded).forEach { m ->
                val whole = m.groupValues[1]
                val dec = m.groupValues[2].padEnd(2, '0').take(2)
                "$whole.$dec".toDoubleOrNull()?.let {
                    if (it in 20.0..7000.0 && !isRating(it)) values.add(it to "decoded")
                }
            }

            return values.distinct()
        }

        val candidates = mutableListOf<PriceBlockCandidate>()

        for (block in result.textBlocks) {
            val box = block.boundingBox ?: continue
            if (box.top < fareZone.top || box.bottom > fareZone.bottom) {
                continue
            }
            val raw = normalizeText(block.text).trim()
            if (raw.isEmpty()) continue

            val w = box.width()
            val h = box.height()
            val area = w * h

            Log.d(
                "TripValueOCR",
                "PRICE_V2_BLOCK text=$raw w=$w h=$h area=$area x=${box.left} y=${box.top}"
            )

            if (badPriceBlock(raw)) continue
            if (h < 18 || w < 35) continue

            val centerX = box.left + (w / 2)
            val centerY = box.top + (h / 2)
            val expectedX = (screenWidth * 0.58).toInt()
            val expectedY = (screenHeight * 0.60).toInt()
            val distancePenalty =
                (kotlin.math.abs(centerX - expectedX) * 2) +
                    kotlin.math.abs(centerY - expectedY)

            for ((value, reason) in decodedValues(raw)) {
                val score = (h * 250) + area - distancePenalty
                candidates.add(
                    PriceBlockCandidate(
                        text = raw,
                        value = value,
                        width = w,
                        height = h,
                        area = area,
                        left = box.left,
                        top = box.top,
                        score = score,
                        reason = reason
                    )
                )
            }
        }

        if (candidates.isEmpty()) {
            Log.d("TripValueOCR", "PRICE_V2_NO_CANDIDATES")
            return null
        }

        val best = candidates.maxByOrNull { it.score }

        Log.d(
            "TripValueOCR",
            "PRICE_V2_BEST value=${best?.value} text=${best?.text} reason=${best?.reason} w=${best?.width} h=${best?.height} area=${best?.area} score=${best?.score}"
        )

        return best?.value
    }

    private data class TripValueRect(
        val id: Int,
        val name: String,
        val leftRatio: Double,
        val topRatio: Double,
        val widthRatio: Double,
        val heightRatio: Double
    )

    private fun cropByRatio(bitmap: Bitmap, rect: TripValueRect): Bitmap {
        val w = bitmap.width
        val h = bitmap.height

        val left = (w * rect.leftRatio).toInt().coerceIn(0, w - 1)
        val top = (h * rect.topRatio).toInt().coerceIn(0, h - 1)
        val width = (w * rect.widthRatio).toInt().coerceAtMost(w - left).coerceAtLeast(1)
        val height = (h * rect.heightRatio).toInt().coerceAtMost(h - top).coerceAtLeast(1)

        Log.d(
            "TripValueOCR",
            "RECT_${rect.id}_${rect.name}_CROP left=$left top=$top width=$width height=$height source=${w}x$h"
        )

        val rawCrop = Bitmap.createBitmap(bitmap, left, top, width, height)

        // Important:
        // OCR was returning empty text from the 3 small rectangles.
        // So we enlarge the crop and gently improve contrast before OCR.
        return preprocessRectBitmapForOcr(rawCrop, rect.id)
    }

    private fun preprocessRectBitmapForOcr(source: Bitmap, rectId: Int): Bitmap {
        return try {
            // V2: scaling only.
            // Contrast boost made the anchor crops return empty text.
            val scale = if (rectId == 1) 4 else 5

            val output = Bitmap.createScaledBitmap(
                source,
                source.width * scale,
                source.height * scale,
                false
            )

            source.recycle()

            Log.d(
                "TripValueOCR",
                "RECT_${rectId}_PREPROCESS_V2_SCALE_ONLY output=${output.width}x${output.height}"
            )

            output
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Rect preprocess v2 failed", e)
            source
        }
    }



    private fun saveRectDebugBitmapIfNeeded(bitmap: Bitmap, rect: TripValueRect) {
        val now = System.currentTimeMillis()
        if (now - lastDebugSavedAt < 20000) return

        try {
            val dir = File(getExternalFilesDir(null), "tripvalue_ocr_debug")
            if (!dir.exists()) {
                dir.mkdirs()
            }

            val file = File(dir, "ocr_rect_${rect.id}_${rect.name}_${now}.jpg")
            FileOutputStream(file).use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)
            }

            Log.d("TripValueOCR", "DEBUG_RECT_${rect.id}_${rect.name}=${file.absolutePath}")
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Rect debug save failed", e)
        }
    }

    private fun normalizeNumberText(input: String): String {
        return normalizeText(input)
            .replace("٬", "")
            .replace("٫", ".")
            .replace("،", ".")
            .replace(",", ".")
            .replace("O", "0")
            .replace("o", "0")
            .replace("D", "0")
            .replace("I", "1")
            .replace("l", "1")
            .replace("S", "5")
            .replace("s", "5")
            .replace("B", "8")
            .replace("€", "4")
            .replace("£", "4")
            .replace("P", "6")
            .replace("p", "6")
            .replace("Y", "7")
            .replace("y", "7")
            .replace("V", "7")
            .replace("v", "7")
            .replace("A", "4")
            .replace(" ", "")
    }

    private fun extractPriceFromRectText(text: String): Double? {
        val original = normalizeText(text)
        val normalized = normalizeNumberText(text)

        Log.d("TripValueOCR", "RECT_1_PRICE_TEXT=$original")
        Log.d("TripValueOCR", "RECT_1_PRICE_NORMALIZED=$normalized")

        val candidates = mutableListOf<Double>()

        // Currency attached to number.
        val currencyPatterns = listOf(
            Regex("""(\d+(?:\.\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE),
            Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in currencyPatterns) {
            pattern.find(original)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()?.let { value ->
                if (value in 10.0..7000.0 && value !in 3.5..5.0) {
                    candidates.add(value)
                }
            }
        }

        // Normal decimal, like 72.85 / 144.74 / 235.45.
        Regex("""\d{2,3}\.\d{1,2}""").findAll(normalized).forEach { m ->
            m.value.toDoubleOrNull()?.let { value ->
                if (value in 20.0..7000.0 && value !in 3.5..5.0) {
                    candidates.add(value)
                }
            }
        }

        // Joined number, like 7285 / 14474 / 23545.
        Regex("""\b\d{4,5}\b""").findAll(normalized).forEach { m ->
            val raw = m.value
            val value = (raw.dropLast(2) + "." + raw.takeLast(2)).toDoubleOrNull()
            if (value != null && value in 20.0..7000.0 && value !in 3.5..5.0) {
                candidates.add(value)
            }
        }

        val safe = candidates.distinct()
        Log.d("TripValueOCR", "RECT_1_PRICE_CANDIDATES=$safe")

        return safe.maxOrNull()
    }

    private fun extractDistanceFromRectText(text: String, rectId: Int): Double? {
        val original = normalizeText(text)
        val normalized = normalizeNumberText(text)

        Log.d("TripValueOCR", "RECT_${rectId}_DIST_TEXT=$original")
        Log.d("TripValueOCR", "RECT_${rectId}_DIST_NORMALIZED=$normalized")

        val candidates = mutableListOf<Double>()

        // Prefer decimal inside parentheses: (3.1) / (5.5)
        Regex("""\(?\s*(\d{1,2}\.\d)\s*\)?""").findAll(normalized).forEach { m ->
            m.groupValues.getOrNull(1)?.toDoubleOrNull()?.let { value ->
                if (value in 0.1..80.0) {
                    candidates.add(value)
                }
            }
        }

        // If OCR drops decimal: 31 means 3.1, 55 means 5.5.
        if (candidates.isEmpty()) {
            Regex("""\b(\d{2})\b""").findAll(normalized).forEach { m ->
                val raw = m.groupValues[1]
                val value = "${raw[0]}.${raw[1]}".toDoubleOrNull()
                if (value != null && value in 0.1..80.0) {
                    candidates.add(value)
                }
            }
        }

        val safe = candidates.distinct()
        Log.d("TripValueOCR", "RECT_${rectId}_DIST_CANDIDATES=$safe")

        return safe.firstOrNull()
    }

    private fun buildRideFromRects(priceText: String, pickupText: String, tripText: String): ParsedRide? {
        val fare = extractPriceFromRectText(priceText)
        val pickup = extractDistanceFromRectText(pickupText, 2)
        val trip = extractDistanceFromRectText(tripText, 3)

        if (fare == null || pickup == null || trip == null) {
            Log.d("TripValueOCR", "RECT_PARSE_FAILED fare=$fare pickup=$pickup trip=$trip")
            return null
        }

        if (pickup <= 0.0 || trip <= 0.0 || pickup > 20.0 || trip > 100.0) {
            Log.d("TripValueOCR", "RECT_PARSE_REJECT_DISTANCE fare=$fare pickup=$pickup trip=$trip")
            return null
        }

        val rate = fare / (pickup + trip)

        Log.d(
            "TripValueOCR",
            "RECT_PARSE_OK fare=$fare pickup=$pickup trip=$trip total=${pickup + trip} rate=$rate"
        )

        return ParsedRide(
            fare = fare,
            pickup = pickup,
            trip = trip
        )
    }


    private data class AnchorRects(
        val fare: Rect,
        val pickup: Rect,
        val trip: Rect,
        val anchor: Rect
    )

    private fun findUberAnchor(result: Text): Rect? {
        var best: Rect? = null
        var bestScore = Int.MIN_VALUE

        for (block in result.textBlocks) {
            val box = block.boundingBox ?: continue
            val raw = normalizeText(block.text)
            val lower = raw.lowercase()

            val hasProduct =
                lower.contains("uberx") ||
                    lower.contains("saver") ||
                    lower.contains("5aver") ||
                    lower.contains("comfort") ||
                    lower.contains("uberxl") ||
                    lower.contains("scooter") || lower.contains("5c00ter") ||
                    lower.contains("sc00ter") || lower.contains("intercity")

            if (!hasProduct) continue

            val score = (box.width() * box.height()) + (box.width() * 15) + (box.height() * 90)

            Log.d("TripValueOCR", "ANCHOR_CANDIDATE text=$raw box=$box score=$score")

            if (score > bestScore) {
                bestScore = score
                best = box
            }
        }

        Log.d("TripValueOCR", "ANCHOR_SELECTED=$best score=$bestScore")
        return best
    }

    private fun makeAnchorRects(anchor: Rect, screenWidth: Int, screenHeight: Int): AnchorRects {
        fun clampRect(left: Int, top: Int, right: Int, bottom: Int): Rect {
            val l = left.coerceIn(0, screenWidth - 1)
            val t = top.coerceIn(0, screenHeight - 1)
            val r = right.coerceIn(l + 1, screenWidth)
            val b = bottom.coerceIn(t + 1, screenHeight)
            return Rect(l, t, r, b)
        }

        val aw = anchor.width().coerceAtLeast(140)
        val ah = anchor.height().coerceAtLeast(28)

        // Anchor V2:
        // Previous pickup/trip rectangles were too high.
        // These are shifted down based on your real log:
        // anchor=Rect(439,902 - 593,930)
        val fare = clampRect(
            left = (anchor.left - aw * 0.95).toInt(),
            top = (anchor.bottom + ah * 0.15).toInt(),
            right = (anchor.right + aw * 0.45).toInt(),
            bottom = (anchor.bottom + ah * 5.70).toInt()
        )

        val pickup = clampRect(
            left = (anchor.left - aw * 0.55).toInt(),
            top = (anchor.bottom + ah * 8.00).toInt(),
            right = (anchor.right + aw * 0.15).toInt(),
            bottom = (anchor.bottom + ah * 11.20).toInt()
        )

        val trip = clampRect(
            left = (anchor.left - aw * 1.50).toInt(),
            top = (anchor.bottom + ah * 12.10).toInt(),
            right = (anchor.right + aw * 0.15).toInt(),
            bottom = (anchor.bottom + ah * 15.40).toInt()
        )

        Log.d("TripValueOCR", "ANCHOR_RECTS_V2 fare=$fare pickup=$pickup trip=$trip anchor=$anchor")

        return AnchorRects(fare = fare, pickup = pickup, trip = trip, anchor = anchor)
    }


private fun preprocessAnchorBitmap(source: Bitmap, rectId: Int): Bitmap {
        return try {
            val scale = if (rectId == 1) 4 else 5
            val scaled = Bitmap.createScaledBitmap(source, source.width * scale, source.height * scale, false)
            val output = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)

            val canvas = Canvas(output)
            val paint = Paint()
            canvas.drawBitmap(scaled, 0f, 0f, paint)

            val pixels = IntArray(output.width * output.height)
            output.getPixels(pixels, 0, output.width, 0, 0, output.width, output.height)
            for (i in pixels.indices) {
                val c = pixels[i]
                var gray = ((Color.red(c) * 0.299) + (Color.green(c) * 0.587) + (Color.blue(c) * 0.114)).toInt()
                gray = ((gray - 128) * 1.55 + 128).toInt().coerceIn(0, 255)
                pixels[i] = Color.rgb(gray, gray, gray)
            }
            output.setPixels(pixels, 0, output.width, 0, 0, output.width, output.height)

            source.recycle()
            scaled.recycle()

            Log.d("TripValueOCR", "ANCHOR_RECT_${rectId}_PREPROCESS output=${output.width}x${output.height}")
            output
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Anchor preprocess failed", e)
            source
        }
    }

    private fun cropAnchorRect(bitmap: Bitmap, rect: Rect, id: Int, name: String): Bitmap {
        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val width = rect.width().coerceAtMost(bitmap.width - left).coerceAtLeast(1)
        val height = rect.height().coerceAtMost(bitmap.height - top).coerceAtLeast(1)

        Log.d("TripValueOCR", "ANCHOR_RECT_${id}_${name}_CROP left=$left top=$top width=$width height=$height source=${bitmap.width}x${bitmap.height}")

        val raw = Bitmap.createBitmap(bitmap, left, top, width, height)
        return preprocessAnchorBitmap(raw, id)
    }

    private fun saveAnchorDebugBitmapIfNeeded(bitmap: Bitmap, id: Int, name: String) {
        val now = System.currentTimeMillis()
        if (now - lastDebugSavedAt < 20000) return
        try {
            val dir = File(getExternalFilesDir(null), "tripvalue_ocr_debug")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "ocr_anchor_${id}_${name}_${now}.jpg")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            Log.d("TripValueOCR", "DEBUG_ANCHOR_${id}_${name}=${file.absolutePath}")
        } catch (e: Exception) {
            Log.e("TripValueOCR", "Anchor debug save failed", e)
        }
    }

    private fun extractAnchorPrice(text: String): Double? {
        val original = normalizeText(text)
        val normalized = normalizeNumberText(text)

        Log.d("TripValueOCR", "ANCHOR_PRICE_TEXT=$original")
        Log.d("TripValueOCR", "ANCHOR_PRICE_NORMALIZED=$normalized")

        val candidates = mutableListOf<Double>()

        Regex("""(\d+(?:\.\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE)
            .find(original)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()?.let {
                if (it in 10.0..7000.0 && it !in 3.5..5.0) candidates.add(it)
            }

        Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            .find(original)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()?.let {
                if (it in 10.0..7000.0 && it !in 3.5..5.0) candidates.add(it)
            }

        Regex("""\d{2,3}\.\d{1,2}""").findAll(normalized).forEach { m ->
            m.value.toDoubleOrNull()?.let {
                if (it in 20.0..7000.0 && it !in 3.5..5.0) candidates.add(it)
            }
        }

        Regex("""\b\d{4,5}\b""").findAll(normalized).forEach { m ->
            val raw = m.value
            val value = (raw.dropLast(2) + "." + raw.takeLast(2)).toDoubleOrNull()
            if (value != null && value in 20.0..7000.0 && value !in 3.5..5.0) candidates.add(value)
        }

        Regex("""[fF][tT](?:11|l1|1l)(?:\.|,|٫|،)([VvEe74]{1,2})""").find(original)?.let { m ->
            val decRaw = m.groupValues[1].replace("V", "7").replace("v", "7").replace("E", "6").replace("e", "6")
            val dec = decRaw.padEnd(2, '0').take(2)
            "144.$dec".toDoubleOrNull()?.let { candidates.add(it) }
        }

        Regex("""[Yy][rR]?[0Oo](?:\.|,|٫|،)(\d{1,2})""").find(original)?.let { m ->
            val dec = m.groupValues[1].padEnd(2, '0').take(2)
            "70.$dec".toDoubleOrNull()?.let { candidates.add(it) }
        }

        val safe = candidates.distinct()
        Log.d("TripValueOCR", "ANCHOR_PRICE_CANDIDATES=$safe")
        return safe.maxOrNull()
    }

    private fun extractAnchorDistance(text: String, id: Int): Double? {
        val original = normalizeText(text)
        val normalized = normalizeNumberText(text)

        Log.d("TripValueOCR", "ANCHOR_DIST_${id}_TEXT=$original")
        Log.d("TripValueOCR", "ANCHOR_DIST_${id}_NORMALIZED=$normalized")

        val candidates = mutableListOf<Double>()

        Regex("""\(?\s*(\d{1,2}\.\d)\s*\)?""").findAll(normalized).forEach { m ->
            m.groupValues.getOrNull(1)?.toDoubleOrNull()?.let {
                if (it in 0.1..100.0) candidates.add(it)
            }
        }

        if (candidates.isEmpty()) {
            Regex("""\b(\d{2})\b""").findAll(normalized).forEach { m ->
                val raw = m.groupValues[1]
                val value = "${raw[0]}.${raw[1]}".toDoubleOrNull()
                if (value != null && value in 0.1..100.0) candidates.add(value)
            }
        }

        val safe = candidates.distinct()
        Log.d("TripValueOCR", "ANCHOR_DIST_${id}_CANDIDATES=$safe")
        return safe.firstOrNull()
    }

    private fun buildRideFromAnchorTexts(priceText: String, pickupText: String, tripText: String): ParsedRide? {
        val fare = extractAnchorPrice(priceText)
        val pickup = extractAnchorDistance(pickupText, 2)
        val trip = extractAnchorDistance(tripText, 3)

        if (fare == null || pickup == null || trip == null) {
            Log.d("TripValueOCR", "ANCHOR_PARSE_FAILED fare=$fare pickup=$pickup trip=$trip")
            return null
        }

        if (pickup <= 0.0 || trip <= 0.0 || pickup > 20.0 || trip > 100.0) {
            Log.d("TripValueOCR", "ANCHOR_PARSE_REJECT_DISTANCE fare=$fare pickup=$pickup trip=$trip")
            return null
        }

        val rate = fare / (pickup + trip)
        Log.d("TripValueOCR", "ANCHOR_PARSE_OK fare=$fare pickup=$pickup trip=$trip total=${pickup + trip} rate=$rate")

        return ParsedRide(fare = fare, pickup = pickup, trip = trip)
    }

    private data class FareSpatialZone(val top: Int, val bottom: Int)

    private fun findFareSpatialZone(result: Text): FareSpatialZone? {
        val product = result.textBlocks
            .mapNotNull { block -> block.boundingBox?.let { block to it } }
            .filter { (block, _) ->
                val lower = normalizeText(block.text).lowercase()
                lower.contains("uberx") || lower.contains("saver") || lower.contains("5aver") ||
                    lower.contains("scooter") || lower.contains("5c00ter") ||
                    lower.contains("sc00ter") || lower.contains("intercity")
            }
            .maxByOrNull { (_, box) -> box.width() * box.height() }
            ?: return null

        val productBox = product.second
        val pickup = result.textBlocks
            .mapNotNull { block -> block.boundingBox?.let { block to it } }
            .filter { (_, box) -> box.top >= productBox.bottom - 10 }
            .filter { (block, _) ->
                val lower = normalizeText(block.text).lowercase()
                lower.contains("pickup") ||
                    lower.contains("(al5") || lower.contains("(als") ||
                    lower.contains("(a15") || lower.contains("(a1s") ||
                    lower.contains("(a5") || lower.contains("(as") ||
                    lower.contains("(ai5") || lower.contains("(ais")
            }
            .minByOrNull { (_, box) -> box.top }
            ?: return null

        val zone = FareSpatialZone(
            top = productBox.bottom - 12,
            bottom = pickup.second.top + 12
        )
        Log.d(
            "TripValueOCR",
            "FARE_SPATIAL_ZONE top=${zone.top} bottom=${zone.bottom} product=${normalizeText(product.first.text)} pickup=${normalizeText(pickup.first.text)}"
        )
        return zone
    }

    private fun findFareImageRect(
        result: Text,
        expandOcrBlock: Boolean = true,
        forceProductAnchor: Boolean = false
    ): Rect? {
        val zone = findFareSpatialZone(result) ?: return null
        val candidate = if (forceProductAnchor) null else result.textBlocks
            .mapNotNull { block -> block.boundingBox?.let { block to it } }
            .filter { (_, box) -> box.top >= zone.top && box.bottom <= zone.bottom }
            .filter { (_, box) -> box.width() >= 60 && box.height() >= 35 }
            .filterNot { (block, _) ->
                val lower = normalizeText(block.text).lowercase()
                lower.contains("uberx") || lower.contains("saver") || lower.contains("5aver") ||
                    lower.contains("scooter") || lower.contains("5c00ter") ||
                    lower.contains("sc00ter") || lower.contains("intercity") ||
                    lower.contains("pickup") || lower.contains("trip") ||
                    lower.contains("(") || lower.contains(")") || lower.contains("%")
            }
            .maxByOrNull { (_, box) -> (box.height() * 250) + (box.width() * box.height()) }

        if (candidate != null) {
            val box = candidate.second
            if (!expandOcrBlock) {
                Log.d(
                    "TripValueOCR",
                    "FARE_IMAGE_RECT=$box text=${normalizeText(candidate.first.text)} source=ocr_block_tight"
                )
                return Rect(box)
            }
            val horizontalMargin = max(18, (box.width() * 0.28f).toInt())
            val verticalMargin = max(5, (box.height() * 0.10f).toInt())
            val expanded = Rect(
                box.left - horizontalMargin,
                max(zone.top, box.top - verticalMargin),
                box.right + horizontalMargin,
                minOf(zone.bottom, box.bottom + verticalMargin)
            )
            Log.d(
                "TripValueOCR",
                "FARE_IMAGE_RECT=$expanded original=$box text=${normalizeText(candidate.first.text)} source=ocr_block_expanded"
            )
            return expanded
        }

        // ML Kit sometimes omits the large Arabic-Indic fare line completely.
        // Derive a stable pixel rectangle from the UberX product anchor instead.
        val productAnchor = result.textBlocks
            .mapNotNull { block -> block.boundingBox?.let { block to it } }
            .filter { (block, _) ->
                val lower = normalizeText(block.text).lowercase()
                lower.contains("uberx") || lower.contains("saver") || lower.contains("5aver") ||
                    lower.contains("scooter") || lower.contains("5c00ter") ||
                    lower.contains("sc00ter") || lower.contains("intercity")
            }
            .maxByOrNull { (_, box) -> box.width() * box.height() }
            ?: return null

        val productText = normalizeText(productAnchor.first.text).lowercase()
        val productBox = productAnchor.second
        val productWidth = productBox.width()
        val longFareLayout =
            productText.contains("scooter") || productText.contains("5c00ter") ||
                productText.contains("sc00ter") || productText.contains("intercity")
        val leftFactor = if (longFareLayout) 2.0 else 1.15
        val rightFactor = if (longFareLayout) 0.65 else 0.45
        val fallback = Rect(
            productBox.left - (productWidth * leftFactor).toInt(),
            productBox.bottom + 2,
            productBox.right + (productWidth * rightFactor).toInt(),
            productBox.bottom + 132
        )
        Log.d("TripValueOCR", "FARE_IMAGE_RECT=$fallback source=product_anchor")
        return fallback
    }

    private fun findBestTextFareFromBlocks(result: Text, pickup: Double, trip: Double): Double? {
        data class SpatialTextCandidate(val value: Double, val text: String, val score: Int)

        val zone = findFareSpatialZone(result) ?: run {
            Log.d("TripValueOCR", "TEXT_FARE_NO_SPATIAL_ZONE")
            return null
        }
        val candidates = mutableListOf<SpatialTextCandidate>()

        for (block in result.textBlocks) {
            val box = block.boundingBox ?: continue
            if (box.top < zone.top || box.bottom > zone.bottom) continue

            val text = normalizeText(block.text)
            val lower = text.lowercase()

            if (
                lower.contains("pickup") ||
                lower.contains("trip") ||
                lower.contains("egp/km") ||
                lower.contains("uberx") ||
                lower.contains("saver") ||
                lower.contains("5aver") ||
                lower.contains("(") ||
                lower.contains(")") ||
                lower.contains("%")
            ) {
                continue
            }

            val detected = PriceDetector.detectFromText(text)
            if (detected != null && isPlausibleRideValue(detected, pickup, trip)) {
                val compact = text.replace(" ", "")
                val risky171 = detected in 170.0..179.99 && compact.contains("171")
                if (!risky171) {
                    val score = (box.height() * 250) + (box.width() * box.height())
                    candidates.add(SpatialTextCandidate(detected, text, score))
                    Log.d("TripValueOCR", "TEXT_FARE_CANDIDATE value=$detected text=$text")
                } else {
                    Log.d("TripValueOCR", "TEXT_FARE_SKIP_RISKY_171 value=$detected text=$text")
                }
            }
        }

        if (candidates.isEmpty()) {
            Log.d("TripValueOCR", "TEXT_FARE_NO_CANDIDATES")
            return null
        }

        val best = candidates.maxByOrNull { it.score }!!
        Log.d("TripValueOCR", "TEXT_FARE_SELECTED value=${best.value} text=${best.text} score=${best.score}")
        return best.value
    }

    private fun isPlausibleRideValue(fare: Double, pickup: Double, trip: Double): Boolean {
        val total = pickup + trip

        if (fare <= 0.0 || pickup <= 0.0 || trip <= 0.0) return false
        if (pickup > 25.0 || trip > 100.0) return false

        val rate = fare / total

        val rejected =
            rate < 3.0 ||
                rate > 45.0 ||
                (total > 20.0 && rate > 22.0) ||
                (total > 40.0 && rate > 12.5)

        if (rejected) {
            Log.d(
                "TripValueOCR",
                "REJECT_IMPLAUSIBLE_RATE_V5 fare=$fare pickup=$pickup trip=$trip total=$total rate=$rate"
            )
            return false
        }

        return true
    }


    private sealed class PaymentResolution {
        data object ConfirmedCash : PaymentResolution()
        data object ConfirmedCard : PaymentResolution()
        data object Pending : PaymentResolution()

        fun confirmedCashOrNull(): Boolean? = when (this) {
            ConfirmedCash -> true
            ConfirmedCard -> false
            Pending -> null
        }
    }

    private data class PendingPaymentContext(
        val paymentCrop: Bitmap? = null,
        val reservationLayout: Boolean
    )

    private data class OverlayBuildResult(
        val root: LinearLayout,
        val closeButton: TextView,
        val paymentView: TextView,
        val params: WindowManager.LayoutParams,
    )

    private data class ParsedRide(
        val fare: Double,
        val pickup: Double,
        val trip: Double,
        val tripMinutes: Int? = null,
        val requiresSecondFrame: Boolean = true,
        val fareTrust: FareTrust = FareTrust.TEXT,
        val isReservation: Boolean = false,
        val isCashPayment: Boolean = false,
        val isEnglishOffer: Boolean = false
    )

    private fun isSameOfferCard(parsed: ParsedRide): Boolean =
        !lastOverlayPickup.isNaN() && !lastOverlayTrip.isNaN() &&
            kotlin.math.abs(parsed.pickup - lastOverlayPickup) <= 0.20 &&
            kotlin.math.abs(parsed.trip - lastOverlayTrip) <= 0.20

    /**
     * After a trusted fare is shown, ignore weaker OCR reads for the same card.
     * Digit OCR may still upgrade accessibility/text fares on compact phones.
     */
    private fun shouldRejectLockedFareChange(parsed: ParsedRide): Boolean {
        if (
            isCompactScreen() &&
            overlayView == null &&
            overlayCloseView == null
        ) {
            return false
        }
        if (lastKey.isEmpty()) return false
        // Radar on compact: a different fare is always a new card even when
        // pickup/trip look similar on the transitional frame.
        if (isCompactScreen()) {
            val differentFare = !lastOverlayFare.isNaN() &&
                kotlin.math.abs(parsed.fare - lastOverlayFare) > 0.08
            if (differentFare) {
                Log.d(
                    "TripValueOCR",
                    "COMPACT_NEW_FARE_ALLOWED fare=${parsed.fare} prev=$lastOverlayFare"
                )
                return false
            }
        }
        if (!isSameOfferCard(parsed)) return false
        val sameFare = !lastOverlayFare.isNaN() &&
            kotlin.math.abs(parsed.fare - lastOverlayFare) <= 0.08
        if (sameFare) {
            Log.d("TripValueOCR", "OVERLAY_DUPLICATE_SKIPPED fare=${parsed.fare}")
            return true
        }
        if (parsed.fareTrust.ordinal <= lockedOverlayFareTrust.ordinal) {
            Log.d(
                "TripValueOCR",
                "OVERLAY_FARE_LOCKED shown=$lastOverlayFare new=${parsed.fare} " +
                    "shownTrust=$lockedOverlayFareTrust newTrust=${parsed.fareTrust}"
            )
            return true
        }
        Log.d(
            "TripValueOCR",
            "OVERLAY_FARE_UPGRADE shown=$lastOverlayFare new=${parsed.fare} trust=${parsed.fareTrust}"
        )
        lastKey = ""
        return false
    }

    private fun detectsCashPayment(raw: String): Boolean {
        val text = normalizeText(raw).lowercase(Locale.ROOT)
        return text.contains("cash payment") ||
            text.contains("ca5h payment") ||
            text.contains("cash pay") ||
            text.contains("ca5h") ||
            text.contains("\u0627\u0644\u062f\u0641\u0639 \u0646\u0642\u062f") ||
            text.contains("\u062f\u0641\u0639 \u0646\u0642\u062f") ||
            text.contains("\u0627\u0644\u062f\u0641\u0639 \u0627\u0644\u0646\u0642\u062f\u064a") ||
            text.contains("\u062f\u0641\u0639 \u0646\u0642\u062f\u064a") ||
            text.contains("\u0646\u0642\u062f\u064b\u0627") ||
            text.contains("\u0646\u0642\u062f\u0627")
    }

    private fun detectsElectronicPayment(raw: String): Boolean {
        val text = normalizeText(raw).lowercase(Locale.ROOT)
        return text.contains("card payment") ||
            text.contains("electronic payment") ||
            text.contains("visa") ||
            text.contains("\u0641\u064a\u0632\u0627") ||
            text.contains("\u0628\u0637\u0627\u0642\u0629") ||
            text.contains("\u0627\u0644\u062f\u0641\u0639 \u0627\u0644\u0625\u0644\u0643\u062a\u0631\u0648\u0646\u064a") ||
            text.contains("\u062f\u0641\u0639 \u0625\u0644\u0643\u062a\u0631\u0648\u0646\u064a")
    }

    private fun detectsArabicCashLabel(
        bitmap: Bitmap,
        result: Text,
        reservationLayout: Boolean = false
    ): Boolean {
        val leftRatio = if (reservationLayout) 0.54f else 0.68f
        val left = (bitmap.width * leftRatio).toInt().coerceIn(0, bitmap.width - 1)
        val right = (bitmap.width * 0.95f).toInt().coerceIn(left + 1, bitmap.width)
        val product = findUberAnchor(result)
        val fallbackTop = (bitmap.height * 0.65f).toInt()
        val top = (product?.let {
            it.bottom + (bitmap.height * if (reservationLayout) 0.12f else 0.072f).toInt()
        } ?: fallbackTop).coerceIn(0, bitmap.height - 1)
        val bottom = (top + (bitmap.height * if (reservationLayout) 0.07f else 0.058f).toInt())
            .coerceIn(top + 1, bitmap.height)
        Log.d(
            "TripValueOCR",
            "PAYMENT_TEXT_RECT=[$left,$top,$right,$bottom] product=$product"
        )
        val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        return try {
            TesseractPriceReader.containsArabicCashLabel(this, crop)
        } finally {
            crop.recycle()
        }
    }

    private fun detectArabicCashLabelBlocking(
        bitmap: Bitmap,
        result: Text,
        reservationLayout: Boolean,
        timeoutMs: Long,
        generation: Long
    ): Boolean? {
        if (!paymentReaderBusy.compareAndSet(false, true)) {
            Log.d("TripValueOCR", "PAYMENT_SYNC_READER_BUSY generation=$generation")
            return null
        }
        val latch = CountDownLatch(1)
        val holder = booleanArrayOf(false)
        val resolved = booleanArrayOf(false)
        val startedAt = SystemClock.elapsedRealtime()
        Thread({
            try {
                if (generation != paymentDetectionGeneration) return@Thread
                val cash = detectsArabicCashLabel(bitmap, result, reservationLayout)
                if (generation != paymentDetectionGeneration) return@Thread
                holder[0] = cash
                resolved[0] = true
            } finally {
                paymentReaderBusy.set(false)
                scheduleTesseractIdleRelease()
                latch.countDown()
            }
        }, "TripValuePaymentReader").start()
        val awaited = try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        Log.d(
            "TripValueOCR",
            "PAYMENT_SYNC_RESULT cash=${if (resolved[0]) holder[0] else "timeout"} " +
                "generation=$generation awaited=$awaited " +
                "durationMs=${SystemClock.elapsedRealtime() - startedAt}"
        )
        return if (resolved[0]) holder[0] else null
    }

    /**
     * Resolve cash vs card before the first overlay paint. Uses accessibility
     * text first, then a bounded sync payment-crop Tesseract read. Returns
     * [PaymentResolution.Pending] when still unknown so the overlay can show a
     * loading badge and finish detection asynchronously.
     */
    private fun resolvePaymentBeforeShow(
        parsed: ParsedRide,
        ocrText: String? = null,
        bitmap: Bitmap? = null,
        fullResult: Text? = null,
        reservationLayout: Boolean = parsed.isReservation
    ): PaymentResolution {
        PaymentCache.snapshot()?.let { cached ->
            logPaymentResolved(
                isCash = cached.isCash,
                source = cached.source,
                detectionMs = cached.detectionLatencyMs
            )
            rememberResolvedPayment(cached.isCash, cached.source)
            return if (cached.isCash) PaymentResolution.ConfirmedCash else PaymentResolution.ConfirmedCard
        }
        if (parsed.isCashPayment) {
            logPaymentResolved(isCash = true, source = "OCR", detectionMs = paymentDetectionLatencyMs())
            rememberResolvedPayment(true, "OCR")
            return PaymentResolution.ConfirmedCash
        }
        ocrText?.let { text ->
            if (detectsCashPayment(text)) {
                logPaymentResolved(isCash = true, source = "OCR", detectionMs = paymentDetectionLatencyMs())
                rememberResolvedPayment(true, "OCR")
                return PaymentResolution.ConfirmedCash
            }
            if (detectsElectronicPayment(text)) {
                logPaymentResolved(isCash = false, source = "OCR", detectionMs = paymentDetectionLatencyMs())
                rememberResolvedPayment(false, "OCR")
                return PaymentResolution.ConfirmedCard
            }
        }
        MyAccessibilityService.parsePaymentMethodFromScreenText(
            MyAccessibilityService.getLatestOfferScreenText()
        )?.let { resolved ->
            logPaymentResolved(
                isCash = resolved,
                source = "Accessibility",
                detectionMs = paymentDetectionLatencyMs()
            )
            rememberResolvedPayment(resolved, "Accessibility")
            return if (resolved) PaymentResolution.ConfirmedCash else PaymentResolution.ConfirmedCard
        }
        lastPaymentCardCash?.let { cached ->
            return if (cached) PaymentResolution.ConfirmedCash else PaymentResolution.ConfirmedCard
        }
        if (bitmap != null && fullResult != null && !bitmap.isRecycled) {
            val generation = paymentDetectionGeneration + 1L
            paymentDetectionGeneration = generation
            val tessStartedAt = SystemClock.elapsedRealtime()
            detectArabicCashLabelBlocking(
                bitmap,
                fullResult,
                reservationLayout,
                timeoutMs = 150L,
                generation = generation
            )?.let { tessCash ->
                val detectionMs = paymentDetectionLatencyMs(tessStartedAt)
                logPaymentResolved(
                    isCash = tessCash,
                    source = "Tesseract",
                    detectionMs = detectionMs
                )
                rememberResolvedPayment(tessCash, "Tesseract")
                return if (tessCash) PaymentResolution.ConfirmedCash else PaymentResolution.ConfirmedCard
            }
        }
        // Last-resort: accessibility may have partial text by now.
        MyAccessibilityService.parsePaymentMethodFromScreenText(
            MyAccessibilityService.getLatestOfferScreenText()
        )?.let { resolved ->
            Log.d("TripValueOCR", "PAYMENT_LAST_RESORT_A11Y cash=$resolved")
            logPaymentResolved(
                isCash = resolved,
                source = "Accessibility",
                detectionMs = paymentDetectionLatencyMs()
            )
            rememberResolvedPayment(resolved, "Accessibility")
            return if (resolved) PaymentResolution.ConfirmedCash else PaymentResolution.ConfirmedCard
        }
        Log.d("TripValueOCR", "PAYMENT_UNRESOLVED pending async completion")
        return PaymentResolution.Pending
    }

    private fun paymentDetectionLatencyMs(sinceMs: Long = 0L): Long {
        MyAccessibilityService.peekOfferDetectionLatencyMs()?.let { return it }
        return if (sinceMs > 0L) SystemClock.elapsedRealtime() - sinceMs else 0L
    }

    private fun logPaymentResolved(isCash: Boolean, source: String, detectionMs: Long) {
        val event = if (isCash) "PAYMENT_FOUND_CASH" else "PAYMENT_FOUND_CARD"
        Log.d(
            "TripValueOCR",
            "$event PAYMENT_SOURCE=$source PAYMENT_DETECTION_TIME=${detectionMs}ms"
        )
        AcceptanceDiagnostics.append(
            this,
            event,
            "source=$source detectionMs=$detectionMs"
        )
    }

    private fun rememberResolvedPayment(isCash: Boolean, source: String = "OCR") {
        lastPaymentCardCash = isCash
        currentFrameCashPayment = isCash
        PaymentCache.update(
            isCash = isCash,
            source = source,
            detectionLatencyMs = paymentDetectionLatencyMs()
        )
    }

    private fun applyPaymentBadgeToView(
        paymentView: TextView,
        resolution: PaymentResolution,
        density: Float
    ) {
        val arabic = prefersArabic()
        when (resolution) {
            PaymentResolution.ConfirmedCash -> {
                paymentView.text = if (arabic) {
                    "\uD83D\uDCB5  \u0643\u0627\u0634"
                } else {
                    "\uD83D\uDCB5  CASH"
                }
                paymentView.contentDescription = if (arabic) {
                    "\u062f\u0641\u0639 \u0646\u0642\u062f\u064a"
                } else {
                    "Cash payment"
                }
                (paymentView.background as? GradientDrawable)?.setStroke(
                    (1.5f * density).toInt().coerceAtLeast(1),
                    Color.parseColor("#CC78F59B")
                )
            }
            PaymentResolution.ConfirmedCard -> {
                paymentView.text = if (arabic) {
                    "\uD83D\uDCB3  \u0641\u064a\u0632\u0627"
                } else {
                    "\uD83D\uDCB3  VISA"
                }
                paymentView.contentDescription = if (arabic) {
                    "\u062f\u0641\u0639 \u0625\u0644\u0643\u062a\u0631\u0648\u0646\u064a"
                } else {
                    "Electronic payment"
                }
                (paymentView.background as? GradientDrawable)?.setStroke(
                    (1.5f * density).toInt().coerceAtLeast(1),
                    Color.parseColor("#CC8DB8FF")
                )
            }
            PaymentResolution.Pending -> {
                paymentView.text = if (arabic) {
                    "\u23F3  \u062c\u0627\u0631\u064a \u062a\u062d\u062f\u064a\u062f \u0637\u0631\u064a\u0642\u0629 \u0627\u0644\u062f\u0641\u0639..."
                } else {
                    "\u23F3  Determining payment method..."
                }
                paymentView.contentDescription = if (arabic) {
                    "\u062c\u0627\u0631\u064a \u062a\u062d\u062f\u064a\u062f \u0637\u0631\u064a\u0642\u0629 \u0627\u0644\u062f\u0641\u0639"
                } else {
                    "Determining payment method"
                }
                (paymentView.background as? GradientDrawable)?.setStroke(
                    (1.5f * density).toInt().coerceAtLeast(1),
                    Color.parseColor("#CCFFD166")
                )
            }
        }
    }

    private fun updateOverlayPaymentBadge(isCash: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { updateOverlayPaymentBadge(isCash) }
            return
        }
        val paymentView = overlayPaymentView ?: return
        RidePipelineProfiler.measure(RidePipelineProfiler.Stage.OVERLAY_UPDATE) {
            val density = resources.displayMetrics.density
            val resolution = if (isCash) {
                PaymentResolution.ConfirmedCash
            } else {
                PaymentResolution.ConfirmedCard
            }
            applyPaymentBadgeToView(paymentView, resolution, density)
            rememberResolvedPayment(isCash, MyAccessibilityService.getCachedPaymentSource() ?: "OCR")
            Log.d("TripValueOCR", "PAYMENT_BADGE_UPDATED cash=$isCash")
            PendingRideStore.snapshotFresh()?.let { pending ->
                if (
                    !lastOverlayFare.isNaN() &&
                    kotlin.math.abs(pending.fare - lastOverlayFare) <= 0.08
                ) {
                    val updated = pending.copy(isCashPayment = isCash)
                    PendingRideStore.update(updated)
                    PresentedRideStore.update(updated)
                }
            }
        }
    }

    private fun createPaymentLabelCrop(
        bitmap: Bitmap,
        result: Text,
        reservationLayout: Boolean
    ): Bitmap? {
        if (bitmap.isRecycled) return null
        val leftRatio = if (reservationLayout) 0.54f else 0.68f
        val left = (bitmap.width * leftRatio).toInt().coerceIn(0, bitmap.width - 1)
        val right = (bitmap.width * 0.95f).toInt().coerceIn(left + 1, bitmap.width)
        val product = findUberAnchor(result)
        val fallbackTop = (bitmap.height * 0.65f).toInt()
        val top = (product?.let {
            it.bottom + (bitmap.height * if (reservationLayout) 0.12f else 0.072f).toInt()
        } ?: fallbackTop).coerceIn(0, bitmap.height - 1)
        val bottom = (top + (bitmap.height * if (reservationLayout) 0.07f else 0.058f).toInt())
            .coerceIn(top + 1, bitmap.height)
        return Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
    }

    private fun scheduleAsyncPaymentDetection(
        context: PendingPaymentContext,
        overlayGenerationAtSchedule: Long
    ) {
        val crop = context.paymentCrop
        if (crop == null || crop.isRecycled) {
            scheduleAccessibilityPaymentRetry(overlayGenerationAtSchedule)
            return
        }
        val generation = paymentDetectionGeneration + 1L
        paymentDetectionGeneration = generation
        if (!paymentReaderBusy.compareAndSet(false, true)) {
            crop.recycle()
            Log.d("TripValueOCR", "PAYMENT_ASYNC_READER_BUSY generation=$generation")
            scheduleAccessibilityPaymentRetry(overlayGenerationAtSchedule)
            return
        }
        Thread({
            try {
                if (generation != paymentDetectionGeneration) return@Thread
                val cash = TesseractPriceReader.containsArabicCashLabel(this, crop)
                if (generation != paymentDetectionGeneration) return@Thread
                mainHandler.post {
                    if (overlayGenerationAtSchedule != overlayGeneration) return@post
                    logPaymentResolved(
                        isCash = cash,
                        source = "Tesseract",
                        detectionMs = paymentDetectionLatencyMs()
                    )
                    updateOverlayPaymentBadge(cash)
                }
            } catch (error: Exception) {
                Log.e("TripValueOCR", "PAYMENT_ASYNC_FAILED", error)
                mainHandler.post {
                    if (overlayGenerationAtSchedule != overlayGeneration) return@post
                    scheduleAccessibilityPaymentRetry(overlayGenerationAtSchedule)
                }
            } finally {
                crop.recycle()
                paymentReaderBusy.set(false)
                scheduleTesseractIdleRelease()
            }
        }, "TripValuePaymentReaderAsync").start()
    }

    private fun scheduleAccessibilityPaymentRetry(
        overlayGenerationAtSchedule: Long,
        attempt: Int = 0
    ) {
        if (attempt >= 4 || overlayGenerationAtSchedule != overlayGeneration) return
        handler.postDelayed({
            if (overlayGenerationAtSchedule != overlayGeneration) return@postDelayed
            MyAccessibilityService.parsePaymentMethodFromScreenText(
                MyAccessibilityService.getLatestOfferScreenText()
            )?.let { resolved ->
                mainHandler.post {
                    if (overlayGenerationAtSchedule != overlayGeneration) return@post
                    logPaymentResolved(
                        isCash = resolved,
                        source = "Accessibility",
                        detectionMs = paymentDetectionLatencyMs()
                    )
                    updateOverlayPaymentBadge(resolved)
                }
            } ?: scheduleAccessibilityPaymentRetry(overlayGenerationAtSchedule, attempt + 1)
        }, 100L * (attempt + 1))
    }

    private fun scheduleTesseractIdleRelease() {
        if (!::handler.isInitialized) return
        handler.removeCallbacks(tesseractIdleReleaseRunnable)
        handler.postDelayed(tesseractIdleReleaseRunnable, 90_000L)
    }

    private fun extractTripMinutes(raw: String): Int? {
        val text = normalizeText(raw)
        ENGLISH_OFFER_TRIP_REGEX.find(text)?.groupValues?.getOrNull(1)
            ?.toIntOrNull()?.takeIf { it in 1..360 }?.let { return it }

        // Long Arabic offers use e.g. "1 س، 22 د". Preserve the hour
        // component instead of treating the trip as only 22 minutes.
        Regex("""(\d{1,2})\s*(?:س|ساعة)[^\d]{0,8}(\d{1,2})\s*(?:د|دقيقة)""")
            .findAll(text)
            .lastOrNull()
            ?.let { match ->
                val hours = match.groupValues[1].toIntOrNull() ?: 0
                val minutes = match.groupValues[2].toIntOrNull() ?: 0
                (hours * 60 + minutes).takeIf { it in 1..360 }?.let { return it }
            }

        // Arabic Uber lines put the duration immediately after the closing
        // distance parenthesis. ML Kit corrupts the word "minutes", while the
        // number and line order remain stable. The trip row is the last match.
        return text.lineSequence()
            .mapNotNull { line ->
                Regex("""\)\s*(\d{1,3})\b""").find(line)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
            }
            .filter { it in 1..360 }
            .lastOrNull()
    }

    private fun parseEnglishOfferCard(raw: String): ParsedRide? =
        RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_PARSING) {
            parseEnglishOfferCardImpl(raw)
        }

    private fun parseEnglishOfferCardImpl(raw: String): ParsedRide? {
        val text = stripOwnOverlayLines(normalizeText(raw))
        val lower = text.lowercase(Locale.ROOT)
        val hasEnglishProduct = lower.contains("uber") ||
            lower.contains("saver") || lower.contains("5aver") ||
            lower.contains("comfort")
        val hasPaymentLabel = detectsCashPayment(text) ||
            lower.contains("card payment") || lower.contains("payment")
        if (!hasEnglishProduct || !hasPaymentLabel) {
            return null
        }

        val fareText = ENGLISH_OFFER_FARE_REGEX.find(text)
            ?.groupValues?.getOrNull(1)?.replace(',', '.')
        val fare = fareText?.toDoubleOrNull() ?: return null
        val pickup = ENGLISH_OFFER_AWAY_REGEX.find(text)
            ?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
        val tripMatch = ENGLISH_OFFER_TRIP_REGEX.find(text) ?: return null
        val tripMinutes = tripMatch.groupValues.getOrNull(1)?.toIntOrNull()
        val trip = tripMatch.groupValues.getOrNull(2)?.toDoubleOrNull() ?: return null

        if (fare !in 20.0..7000.0 || pickup !in 0.0..100.0 || trip !in 0.1..500.0) {
            return null
        }
        return RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_OBJECT_CREATION) {
            ParsedRide(
                fare = fare,
                pickup = pickup,
                trip = trip,
                tripMinutes = tripMinutes,
                // All values are tied to explicit English labels, so a second
                // frame adds delay without adding safety.
                requiresSecondFrame = false,
                isCashPayment = detectsCashPayment(text),
                isEnglishOffer = true
            )
        }
    }

    private fun looksLikeEnglishOfferForVisibility(raw: String): Boolean {
        val text = normalizeText(raw).lowercase(Locale.ROOT)
        val product = text.contains("uberx") || text.contains("saver") ||
            text.contains("5aver") || text.contains("comfort")
        val payment = text.contains("cash") || text.contains("ca5h") ||
            text.contains("payment") || text.contains("bayment")
        val route = text.contains("away") || text.contains("trip") ||
            Regex("""\d+(?:\.\d+)?\s*km""").containsMatchIn(text)
        return product && (payment || route)
    }

    /**
     * Relaxed card visibility while the overlay is already shown. ML Kit on
     * low-end phones often garbles the product row but still exposes X and
     * distance parentheses.
     */
    private fun looksLikeOfferCardForOverlayWatch(raw: String): Boolean {
        if (looksLikeRideRequest(raw)) return true
        if (looksLikeReservationRequest(raw)) return true
        if (looksLikeEnglishOfferForVisibility(raw)) return true

        val lower = stripOwnOverlayLines(raw).lowercase()
        if (isClearlyNotRideRequest(lower)) return false

        val parenthesizedDistances =
            Regex("""\([^)]*\d+(?:\.\d+)?[^)]*\)""").findAll(lower).count()
        if (parenthesizedDistances >= 2) return true

        val hasStandaloneClose = lower.lineSequence().any { it.trim() == "x" }
        val hasDistanceShape =
            parenthesizedDistances >= 1 ||
                lower.contains("km") ||
                lower.contains("كلم") ||
                lower.contains("lual") ||
                lower.contains("lua")
        return hasStandaloneClose && hasDistanceShape
    }

    private fun looksLikeReservationRequest(raw: String): Boolean {
        val text = normalizeReservationDigits(stripOwnOverlayLines(raw)).lowercase()
        val hasReservationAnchor =
            text.contains("\u0637\u0644\u0628 \u0627\u0644\u062d\u062c\u0632") ||
                text.contains("uber reserve") ||
                text.contains("uber re5erve") ||
                text.contains("reservation request")
        if (!hasReservationAnchor) return false
        val hasProduct = text.contains("uberx") || text.contains("saver") ||
            text.contains("5aver") || text.contains("comfort") || text.contains("intercity")
        val hasDistance = extractReservationTrip(text) != null
        return hasProduct && hasDistance
    }

    private fun extractReservationTrip(raw: String): Double? {
        val text = normalizeReservationDigits(stripOwnOverlayLines(raw)).lowercase()
        val explicit = RESERVATION_DISTANCE_REGEX.findAll(text)
            .mapNotNull { it.groupValues.getOrNull(1)?.toDoubleOrNull() }
            .filter { it in 0.1..500.0 }
            .lastOrNull()
        if (explicit != null) return explicit

        // Arabic "km" is frequently transliterated by ML Kit as al5/als,
        // while the numeric value inside the same parentheses stays exact.
        val parenthesized = Regex("""\([^)]{0,45}\)""").findAll(text)
            .mapNotNull { parentheses ->
                val values = Regex("""\d{1,3}(?:\.\d{1,2})?""")
                    .findAll(parentheses.value)
                    .mapNotNull { match ->
                        match.value.toDoubleOrNull()?.let { match.value to it }
                    }
                    .filter { (_, value) -> value in 0.1..500.0 }
                    .toList()
                values.firstOrNull { (rawValue, _) -> rawValue.contains('.') }?.second
                    ?: values.lastOrNull()?.second
            }
            .filter { it in 0.1..500.0 }
            .toList()
        return parenthesized.lastOrNull()
    }

    private fun findReservationFareImageRect(
        result: Text,
        sourceWidth: Int,
        sourceHeight: Int
    ): Rect? {
        val product = result.textBlocks
            .mapNotNull { block -> block.boundingBox?.let { block to it } }
            .filter { (block, _) ->
                val lower = normalizeText(block.text).lowercase()
                lower.contains("uberx") || lower.contains("saver") ||
                    lower.contains("5aver") || lower.contains("comfort") ||
                    lower.contains("intercity")
            }
            .maxByOrNull { (_, box) -> box.width() * box.height() }
            ?: return null
        val box = product.second
        val width = box.width().coerceAtLeast(80)
        val rect = Rect(
            (box.left - width * 1.35).toInt().coerceAtLeast(0),
            (box.bottom + 1).coerceAtLeast(0),
            (box.right + width * 0.55).toInt().coerceAtMost(sourceWidth),
            (box.bottom + 82).coerceAtMost(sourceHeight)
        )
        Log.d(
            "TripValueOCR",
            "RESERVATION_FARE_RECT=$rect product=${normalizeText(product.first.text)} box=$box"
        )
        return rect.takeIf { it.width() >= 100 && it.height() >= 40 }
    }

    private fun parseReservation(raw: String): ParsedRide? =
        RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_PARSING) {
            parseReservationImpl(raw)
        }

    private fun parseReservationImpl(raw: String): ParsedRide? {
        if (!looksLikeReservationRequest(raw)) return null
        val text = normalizeReservationDigits(stripOwnOverlayLines(raw))
        val trip = extractReservationTrip(text) ?: return null
        val fares = RESERVATION_FARE_REGEX.findAll(text)
            .mapNotNull { match ->
                match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toDoubleOrNull()
            }
            .filter { it in 10.0..7000.0 && it !in 3.5..5.0 }
            .toList()
        val fare = fares.maxOrNull() ?: return null
        val rate = fare / trip
        if (rate !in 1.0..150.0) return null
        return ParsedRide(
            fare = fare,
            pickup = 0.0,
            trip = trip,
            requiresSecondFrame = false,
            isReservation = true
        )
    }

    private fun normalizeReservationDigits(value: String): String = buildString(value.length) {
        value.forEach { character ->
            append(
                when (character) {
                    in '\u0660'..'\u0669' -> ('0'.code + character.code - '\u0660'.code).toChar()
                    in '\u06F0'..'\u06F9' -> ('0'.code + character.code - '\u06F0'.code).toChar()
                    '\u066B', ',', '\u060C' -> '.'
                    '\u066C' -> return@forEach
                    else -> character
                }
            )
        }
    }

    private fun parseRide(raw: String): ParsedRide? {
        RidePipelineProfiler.recordRideDetectionToParseStart()
        return RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_PARSING) {
            parseRideImpl(raw)
        }
    }

    private fun parseRideImpl(raw: String): ParsedRide? {
        val text = normalizeText(raw)

        if (!looksLikeRideRequest(text)) {
            Log.d("TripValueOCR", "NOT_REQUEST_CARD")
            return null
        }

        val fare = extractFare(text)
        val distances = extractDistances(text)

        if (fare == null) {
            Log.d("TripValueOCR", "REQUEST_CARD_BUT_FARE_MISSING")
            return null
        }

        if (distances.size < 2) {
            Log.d(
                "TripValueOCR",
                "REQUEST_CARD_BUT_DISTANCES_MISSING numbers=${Regex("""\d+(?:\.\d+)?""").findAll(text).map { it.value }.toList()}"
            )
            return null
        }

        val pickup = distances[0]
        val trip = distances[1]

        if (pickup <= 0.0 || trip <= 0.0 || pickup > 15.0 || trip > 80.0) {
            Log.d("TripValueOCR", "REJECTED_DISTANCE_BAD fare=$fare pickup=$pickup trip=$trip")
            return null
        }

        val rate = fare / (pickup + trip)

        Log.d(
            "TripValueOCR",
            "PARSED_RIDE fare=$fare pickup=$pickup trip=$trip total=${pickup + trip} rate=$rate"
        )

        return RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_OBJECT_CREATION) {
            ParsedRide(
                fare = fare,
                pickup = pickup,
                trip = trip
            )
        }
    }

    private fun stripOwnOverlayLines(input: String): String {
        val normalized = normalizeText(input)
        val lines = normalized.lines()

        val clean = mutableListOf<String>()
        var skipNextKmLine = false

        for (line in lines) {
            val lower = line.lowercase().trim().replace(" ", "")

            // Own overlay examples:
            // "411 EGP| Pickup 2.5 km | Trip 17.7 km | 20.35"
            // "EGP/km"
            val isOwnOverlayLine =
                lower.contains("egp|pickup") ||
                    lower.contains("egp|") ||
                    lower.contains("pickup") && lower.contains("trip") && lower.contains("egp") ||
                    lower.contains("egp/km") ||
                    lower.contains("رحلةجيدة") ||
                    lower.contains("رحلةضعيفة") ||
                    lower.contains("goodride") ||
                    lower.contains("badride")

            if (isOwnOverlayLine) {
                skipNextKmLine = true
                Log.d("TripValueOCR", "STRIP_OWN_OVERLAY_LINE=$line")
                continue
            }

            if (skipNextKmLine && (lower == "km" || lower == "كلم")) {
                Log.d("TripValueOCR", "STRIP_OWN_OVERLAY_WRAP_LINE=$line")
                skipNextKmLine = false
                continue
            }

            skipNextKmLine = false
            clean.add(line)
        }

        return clean.joinToString("\n")
    }


    private fun isClearlyNotRideRequest(text: String): Boolean {
        val lower = text.lowercase()

        // If the actual Uber request markers are present, do not block it.
        if (
            lower.contains("uberx") ||
                lower.contains("saver") ||
                lower.contains("comfort") ||
                lower.contains("uberxl") ||
                lower.contains("scooter") || lower.contains("5c00ter") ||
                lower.contains("sc00ter") || lower.contains("intercity")
        ) {
            return false
        }

        val blockedWords = listOf(
            "tripvalue",
            "auto ocr",
            "ocr running",
            "today revenue",
            "clear all",
            "history",
            "microsoft",
            "telegram",
            "phone",
            "yt kids",
            "indrive",
            "مبلغ إضافي",
            "إكمال",
            "المشاوير فقط",
            "الفرص",
            "وضع عدم الاتصال",
            "هل أنت مستعد",
            "انتقل إلى وضع الاتصال",
            "الصندوق الوارد",
            "الأرباح",
            "القائمة",
            "الصفحة الرئيسية"
        )

        return blockedWords.any { lower.contains(it.lowercase()) }
    }


    private fun looksLikeRideRequest(text: String): Boolean {
        val lower = stripOwnOverlayLines(text).lowercase()

        if (
            lower.contains("show_overlay") ||
            lower.contains("tripvalue")
        ) {
            return false
        }

        if (isClearlyNotRideRequest(lower)) return false

        val hasProduct =
            lower.contains("uberx") ||
                lower.contains("saver") ||
                lower.contains("5aver") ||
                lower.contains("comfort") ||
                lower.contains("uberxl") ||
                lower.contains("scooter") || lower.contains("5c00ter") ||
                lower.contains("sc00ter") || lower.contains("intercity")

        val parenthesizedDistances =
            Regex("""\([^)]*\d+(?:\.\d+)?[^)]*\)""").findAll(lower).count()
        val hasDistanceShape =
            parenthesizedDistances >= 2 ||
                lower.contains("km") ||
                lower.contains("كلم") ||
                lower.contains("lual") ||
                lower.contains("lua")

        if (!hasDistanceShape) return false

        // ML Kit can lose only the product title on an otherwise complete
        // Arabic offer. Two distance rows and the card's standalone X provide
        // a safe fallback while Uber is the foreground application.
        val hasStandaloneClose = lower.lineSequence().any { it.trim() == "x" }
        if (!hasProduct && !(parenthesizedDistances >= 2 && hasStandaloneClose)) {
            return false
        }

        val numbers = Regex("""\d+(?:\.\d+)?""")
            .findAll(lower)
            .mapNotNull { it.value.toDoubleOrNull() }
            .toList()

        return numbers.size >= 3
    }

    private fun normalizeText(input: String): String {
        return input
            .replace("٠", "0")
            .replace("١", "1")
            .replace("٢", "2")
            .replace("٣", "3")
            .replace("٤", "4")
            .replace("٥", "5")
            .replace("٦", "6")
            .replace("٧", "7")
            .replace("٨", "8")
            .replace("٩", "9")
            .replace("۰", "0")
            .replace("۱", "1")
            .replace("۲", "2")
            .replace("۳", "3")
            .replace("۴", "4")
            .replace("۵", "5")
            .replace("۶", "6")
            .replace("۷", "7")
            .replace("۸", "8")
            .replace("۹", "9")
            .replace("٬", "")
            .replace("٫", ".")
            .replace("،", ".")
            .replace(",", ".")
            .replace("•", ".")
            .replace("·", ".")
            .replace("€", "4")
            .replace("£", "4")
            .replace("S", "5")
            .replace("s", "5")
            .replace("O", "0")
            .replace("o", "0")
            .replace("ج.م.", "ج.م")
            .replace("ج م", "ج.م")
            .replace("كم", "كلم")
            .replace("\u200f", "")
            .replace("\u200e", "")
    }

    private fun extractFare(text: String): Double? {
        val normalized = stripOwnOverlayLines(text)

        if (!looksLikeRideRequest(normalized)) return null

        Log.d("TripValueOCR", "FULL_TEXT_FOR_FARE=$normalized")

        val patterns = listOf(
            Regex("""(\d+(?:[.,]\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE),
            Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)
        )

        for (line in normalized.lines()) {
            val lower = line.lowercase().replace(" ", "")

            // Never use our overlay summary as the Uber fare.
            if (
                lower.contains("pickup") ||
                lower.contains("trip") ||
                lower.contains("egp/km") ||
                lower.contains("egp|")
            ) {
                continue
            }

            for (pattern in patterns) {
                val value = pattern
                    .find(line)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.replace(",", ".")
                    ?.toDoubleOrNull()

                if (value != null && value in 10.0..7000.0 && value !in 3.5..5.0) {
                    Log.d("TripValueOCR", "FARE_EXPLICIT_CURRENCY=$value line=$line")
                    return value
                }
            }
        }

        Log.d("TripValueOCR", "FARE_NOT_FOUND_NO_CURRENCY")
        return null
    }

    private fun selectCompleteFareCandidate(values: List<Double>): Double? {
        val candidates = values.distinct()
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()

        fun centsText(value: Double): String =
            kotlin.math.round(value * 100.0).toLong().toString()

        // A tight ML Kit box can start after the first Arabic fare glyph while
        // the wider product-anchor crop still contains it. Prefer the wider
        // value only when its digit sequence is a strict leading extension of
        // another independently detected value (388.98 vs 88.98). Unrelated
        // candidates retain the established crop priority.
        val complete = candidates.firstOrNull { longer ->
            val longerText = centsText(longer)
            candidates.any { shorter ->
                if (shorter == longer) return@any false
                val shorterText = centsText(shorter)
                longerText.length > shorterText.length &&
                    longerText.endsWith(shorterText)
            }
        }
        val selected = complete ?: candidates.first()
        Log.d(
            "TripValueOCR",
            "FARE_IMAGE_CANDIDATES=$candidates selected=$selected"
        )
        return selected
    }

    private fun extractDistances(text: String): List<Double> {
        val normalized = normalizeText(text)
        val result = mutableListOf<Double>()
        val routeRowResult = mutableListOf<Double>()

        fun looksArabicDistance(s: String): Boolean {
            val lower = s.lowercase()
            return lower.contains("a5") ||
                lower.contains("al5") ||
                lower.contains("el5") ||
                lower.contains("ai5") ||
                lower.contains("a15") ||
                lower.contains("e15") ||
                lower.contains("lual") ||
                lower.contains("lua")
        }

        fun fixMissingDecimal(value: Double, rawToken: String, inside: String): Double {
            // 10.0 / 44.0 / 49.4 are real decimals. Never divide them by 10.
            if (rawToken.contains(".")) return value

            // Only plain integers like 16 / 25 / 31 may mean 1.6 / 2.5 / 3.1
            // when the context is the broken Arabic distance text.
            if (
                looksArabicDistance(inside) &&
                value >= 10.0 &&
                value <= 99.0 &&
                value % 1.0 == 0.0
            ) {
                return value / 10.0
            }

            return value
        }

        Regex("""\(([^)]*)\)""")
            .findAll(normalized)
            .forEach { match ->
                val inside = match.groupValues.getOrNull(1) ?: return@forEach

                val tokens = Regex("""\d+(?:\.\d+)?""")
                    .findAll(inside)
                    .map { it.value }
                    .toList()

                if (tokens.isEmpty()) return@forEach

                val decimalTokens = tokens.filter { it.contains(".") }

                val chosenToken = if (decimalTokens.isNotEmpty()) {
                    decimalTokens.last()
                } else {
                    tokens.last()
                }

                val rawValue = chosenToken.toDoubleOrNull() ?: return@forEach
                val fixed = fixMissingDecimal(rawValue, chosenToken, inside)

                if (fixed in 0.1..500.0) {
                    result.add(fixed)
                    if (looksArabicDistance(inside)) {
                        routeRowResult.add(fixed)
                    }
                }
            }

        val strongRouteDistances = routeRowResult.distinct()
        val parenthesizedDistances = if (strongRouteDistances.size >= 2) {
            strongRouteDistances
        } else {
            result.distinct()
        }

        if (parenthesizedDistances.size >= 2) {
            // Status/time/rating noise can occasionally look like an extra
            // parenthesized decimal above the card. Uber's pickup and trip
            // distances are the final two parenthesized values on the two
            // route rows, so keep the tail rather than the first two values.
            var pickup = parenthesizedDistances[parenthesizedDistances.size - 2]
            var trip = parenthesizedDistances[parenthesizedDistances.size - 1]
            // ML Kit/Gallery can return the two card lines in reverse visual
            // order. Pickup is constrained to 50 km, while intercity trips can
            // legitimately be hundreds of kilometres.
            if (pickup > 50.0 && trip <= 50.0) {
                val swap = pickup
                pickup = trip
                trip = swap
            }
            Log.d("TripValueOCR", "DISTANCE_SOURCE=PAREN_CLEAN_V4 pickup=$pickup trip=$trip all=$parenthesizedDistances")
            return listOf(pickup, trip)
        }

        val kmValues = mutableListOf<Double>()

        Regex("""(\d+(?:\.\d+)?)\s*كلم""").findAll(normalized).forEach {
            it.groupValues.getOrNull(1)?.toDoubleOrNull()?.let(kmValues::add)
        }

        Regex("""(\d+(?:\.\d+)?)\s*km""", RegexOption.IGNORE_CASE).findAll(normalized).forEach {
            it.groupValues.getOrNull(1)?.toDoubleOrNull()?.let(kmValues::add)
        }

        val cleanKm = kmValues
            .filter { it in 0.1..500.0 }
            .distinct()
            .toList()

        if (cleanKm.size >= 2) {
            Log.d("TripValueOCR", "DISTANCE_SOURCE=KM_CLEAN_V4 pickup=${cleanKm[0]} trip=${cleanKm[1]} all=$cleanKm")
            return listOf(cleanKm[0], cleanKm[1])
        }

        Log.d(
            "TripValueOCR",
            "DISTANCE_SOURCE=NONE allNumbers=${Regex("""\d+(?:\.\d+)?""").findAll(normalized).map { it.value }.toList()}"
        )

        return emptyList()
    }

    private fun showTopOverlay(
        isGood: Boolean,
        fare: Double,
        pickup: Double,
        trip: Double,
        rate: Double,
        timeRejected: Boolean = false,
        tripMinutes: Int? = null,
        maxTripMinutes: Int = 30,
        isReservation: Boolean = false,
        paymentResolution: PaymentResolution,
        pendingPaymentContext: PendingPaymentContext? = null
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Log.d("TripValueOCR", "Overlay permission not granted")
            return
        }

        if (isCompactScreen()) {
            val presentationKey = "$isReservation-${fare}-${pickup}-${trip}"
            val overlayVisible = overlayView != null || overlayCloseView != null
            if (overlayVisible && presentationKey == lastKey) {
                Log.d("TripValueOCR", "COMPACT_OVERLAY_REFRESH_SKIPPED key=$presentationKey")
                return
            }
            if (
                overlayVisible &&
                (
                    lastOverlayFare.isNaN() ||
                        kotlin.math.abs(fare - lastOverlayFare) > 0.08 ||
                        kotlin.math.abs(pickup - lastOverlayPickup) > 0.20 ||
                        kotlin.math.abs(trip - lastOverlayTrip) > 0.20
                    )
            ) {
                Log.d(
                    "TripValueOCR",
                    "COMPACT_OVERLAY_REPLACE_VISIBLE fare=$fare prev=$lastOverlayFare"
                )
                removeOverlay()
            }
        }

        // Each presentation owns a generation. This permits a genuinely new
        // card to appear even a few milliseconds after the previous card was
        // closed, while stale callbacks from the old card remain harmless.
        overlayGeneration += 1L
        val requestedGeneration = overlayGeneration
        RidePipelineProfiler.ensureRideSession("overlay_${fare}-${pickup}-${trip}")
        mainHandler.postAtFrontOfQueue {
            Log.d("TripValueOCR", "OVERLAY_MAIN_BUILD_START generation=$requestedGeneration")
            if (serviceDestroyed || requestedGeneration != overlayGeneration) {
                pendingPaymentContext?.paymentCrop?.recycle()
                Log.d("TripValueOCR", "OVERLAY_SHOW_CANCELLED_STALE_REQUEST")
                return@postAtFrontOfQueue
            }
            try {
                removeOverlay()

                if (serviceDestroyed || requestedGeneration != overlayGeneration) {
                    pendingPaymentContext?.paymentCrop?.recycle()
                    Log.d("TripValueOCR", "OVERLAY_SHOW_CANCELLED_AFTER_REMOVE")
                    return@postAtFrontOfQueue
                }

                val overlayContent = RidePipelineProfiler.measure(RidePipelineProfiler.Stage.NOTIFICATION_BUILD) {
                val excellent = isGood && rate >= 10.0
                val backgroundColors = when {
                    excellent -> intArrayOf(Color.parseColor("#B8054526"), Color.parseColor("#B8127A43"))
                    isGood -> intArrayOf(Color.parseColor("#B8043D21"), Color.parseColor("#B80B7A33"))
                    else -> intArrayOf(Color.parseColor("#B84F0712"), Color.parseColor("#B8A5112B"))
                }
                val arabic = prefersArabic()
                val density = resources.displayMetrics.density

                val root = LinearLayout(this).apply {
                    // The decision must be visible in the same frame in which
                    // WindowManager adds it. Starting at alpha=0 made a busy
                    // device report OVERLAY_WINDOW_ADDED while RenderThread had
                    // not yet produced the first animation frame, so drivers
                    // could miss the banner completely.
                    alpha = 1f
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding((12 * density).toInt(), (9 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                    background = GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        backgroundColors
                    ).apply {
                        cornerRadius = 22f * density
                        setStroke(
                            (1.5f * density).toInt(),
                            if (isGood) Color.parseColor("#CC43FF83") else Color.parseColor("#CCFF5267")
                        )
                    }
                }

                val arrowHeight =
                    ((if (excellent) 100 else 88) * density).toInt()
                val arrowView = TrendArrowView(this, isGood, excellent).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        arrowHeight,
                        0.29f
                    )
                    contentDescription = if (isGood) {
                        if (arabic) "رحلة جيدة" else "Good ride"
                    } else {
                        if (arabic) "رحلة ضعيفة" else "Bad ride"
                    }
                }

                val fareView = TextView(this).apply {
                    text = if (arabic) {
                        "${String.format(Locale.US, "%.2f", fare)} ج.م"
                    } else {
                        "${String.format(Locale.US, "%.2f", fare)} EGP"
                    }
                    textSize = 29f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setShadowLayer(6f, 2.5f, 4f, Color.parseColor("#AA000000"))
                }

                val rateView = TextView(this).apply {
                    text = if (arabic) {
                        "${String.format(Locale.US, "%.2f", rate)} ج.م/كم"
                    } else {
                        "${String.format(Locale.US, "%.2f", rate)} EGP/km"
                    }
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setTextColor(if (isGood) Color.parseColor("#FF9CFFB9") else Color.parseColor("#FFFF9CAA"))
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setShadowLayer(4f, 1.5f, 2.5f, Color.parseColor("#99000000"))
                }

                val distanceView = TextView(this).apply {
                    text = if (isReservation && arabic) {
                        "\u062d\u062c\u0632  ${String.format(Locale.US, "%.1f", trip)} \u0643\u0645"
                    } else if (isReservation) {
                        "Reservation  ${String.format(Locale.US, "%.1f", trip)} km"
                    } else if (arabic) {
                        "الاستلام ${String.format(Locale.US, "%.1f", pickup)} كم  •  الرحلة ${String.format(Locale.US, "%.1f", trip)} كم"
                    } else {
                        "Pickup ${String.format(Locale.US, "%.1f", pickup)} km  •  Trip ${String.format(Locale.US, "%.1f", trip)} km"
                    }
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setPadding((12 * density).toInt(), (4 * density).toInt(), (12 * density).toInt(), (4 * density).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 18f * density
                        setColor(Color.parseColor("#40000000"))
                        setStroke((density).toInt().coerceAtLeast(1), Color.parseColor("#55FFFFFF"))
                    }
                }

                val centerColumn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        0.47f
                    )
                    addView(fareView)
                    addView(rateView)
                }

                val closeSize = (34 * density).toInt()
                val closeButton = TextView(this).apply {
                    text = "×"
                    textSize = 22f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    contentDescription = if (arabic) "إغلاق الرسالة" else "Close message"
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#DB090B10"))
                        setStroke((density).toInt().coerceAtLeast(1), Color.parseColor("#BBFFFFFF"))
                    }
                    elevation = 8f * density
                    setOnClickListener {
                        if (overlayView === root && !overlayActionInProgress) {
                            overlayActionInProgress = true
                            suppressAndDismissOverlay("manual_close")
                        }
                    }
                }

                val statusView = TextView(this).apply {
                    val rideStatus = if (timeRejected && tripMinutes != null) {
                        if (arabic) {
                            "رحلة طويلة\n$tripMinutes د > $maxTripMinutes د  😟"
                        } else {
                            "Long Trip\n$tripMinutes min > $maxTripMinutes min  😟"
                        }
                    } else when {
                        arabic && excellent -> "رحلة ممتازة\nأنصح بقبولها  😊"
                        arabic && isGood -> "رحلة جيدة\nأنصح بقبولها  🙂"
                        arabic -> "رحلة غير مجزية\nتجنبها  😟"
                        excellent -> "Excellent ride\nAccept  😊"
                        isGood -> "Good ride\nAccept  🙂"
                        else -> "Poor ride\nAvoid  😟"
                    }
                    text = rideStatus
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding((7 * density).toInt(), (7 * density).toInt(), (7 * density).toInt(), (7 * density).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 17f * density
                        setColor(Color.parseColor("#35000000"))
                        setStroke(
                            (density).toInt().coerceAtLeast(1),
                            if (isGood) Color.parseColor("#8843FF83") else Color.parseColor("#88FF5267")
                        )
                    }
                }

                val paymentView = TextView(this).apply {
                    textSize = 17f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding(0, (2 * density).toInt(), 0, (2 * density).toInt())
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 18f * density
                        setColor(Color.parseColor("#AA101216"))
                        setStroke(
                            (1.5f * density).toInt().coerceAtLeast(1),
                            Color.parseColor("#CCFFD166")
                        )
                    }
                    elevation = 5f * density
                }
                applyPaymentBadgeToView(paymentView, paymentResolution, density)
                if (paymentResolution == PaymentResolution.Pending) {
                    Log.d("TripValueOCR", "PAYMENT_LOADING_SHOWN fare=$fare")
                }

                val statusColumn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        0.24f
                    )
                    addView(
                        closeButton,
                        LinearLayout.LayoutParams(closeSize, closeSize).apply {
                            gravity = Gravity.END
                            bottomMargin = (3 * density).toInt()
                        }
                    )
                    addView(
                        statusView,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                    )
                    addView(
                        paymentView,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (48 * density).toInt()
                        ).apply {
                            gravity = Gravity.CENTER_HORIZONTAL
                            topMargin = (4 * density).toInt()
                        }
                    )
                }

                val mainRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(arrowView)
                    addView(centerColumn)
                    addView(statusColumn)
                }
                root.addView(
                    mainRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
                root.addView(
                    distanceView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4 * density).toInt() }
                )

                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }

                val params = WindowManager.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.92).toInt(),
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = 18
                }
                OverlayBuildResult(root, closeButton, paymentView, params)
                }

                RidePipelineProfiler.measure(RidePipelineProfiler.Stage.NOTIFICATION_DISPLAY) {
                    windowManager?.addView(overlayContent.root, overlayContent.params)
                }
                val root = overlayContent.root
                val closeButton = overlayContent.closeButton
                val paymentView = overlayContent.paymentView
                Log.d("TripValueOCR", "OVERLAY_WINDOW_ADDED generation=$requestedGeneration")
                RidePipelineProfiler.finishAndLogReport("overlay_shown", this)
                overlayActionInProgress = false
                lastOverlayShownAtMs = SystemClock.elapsedRealtime()
                val activeAutoHideMs = if (isReservation) {
                    reservationOverlayAutoHideMs
                } else {
                    overlayAutoHideMs
                }
                overlayHoldUntilMs =
                    SystemClock.elapsedRealtime() + overlayShowAnimationMs + activeAutoHideMs
                overlayView = root
                overlayCloseView = closeButton
                overlayPaymentView = paymentView
                currentOverlayIsReservation = isReservation
                overlayMissingCardFrames = 0
                MyAccessibilityService.onDecisionOverlayShown()
                sendBroadcast(
                    Intent(MyAccessibilityService.ACTION_DECISION_OVERLAY_SHOWN)
                        .setPackage(packageName)
                )

                if (paymentResolution == PaymentResolution.Pending) {
                    scheduleAsyncPaymentDetection(
                        pendingPaymentContext ?: PendingPaymentContext(
                            reservationLayout = isReservation
                        ),
                        requestedGeneration
                    )
                }

                val shownOverlay = root
                val shownClose = closeButton
                overlayAutoHideRunnable?.let(mainHandler::removeCallbacks)
                val autoHideRunnable = Runnable {
                    // The card and close button are one Android window. An old
                    // timer must never hide a newer overlay.
                    if (overlayView === shownOverlay || overlayCloseView === shownClose) {
                        Log.d("TripValueOCR", "OVERLAY_PRIMARY_AUTO_HIDE")
                        finishSessionAfterOverlayHidden("overlay_auto_hide")
                        animateAndRemoveOverlay(
                            shownOverlay,
                            requestedGeneration,
                            overlayHideAnimationMs
                        )
                    }
                }
                overlayAutoHideRunnable = autoHideRunnable
                mainHandler.postDelayed(
                    autoHideRunnable,
                    overlayShowAnimationMs + activeAutoHideMs
                )

                overlayWatchdogRunnable?.let { handler.removeCallbacks(it) }
                val watchdogRunnable = Runnable {
                    mainHandler.post {
                        if (overlayView === shownOverlay || overlayCloseView === shownClose) {
                            Log.d("TripValueOCR", "OVERLAY_WATCHDOG_AUTO_HIDE")
                            finishSessionAfterOverlayHidden("overlay_watchdog_auto_hide")
                            removeOverlay()
                        }
                    }
                }
                overlayWatchdogRunnable = watchdogRunnable
                handler.postDelayed(
                    watchdogRunnable,
                    overlayShowAnimationMs + activeAutoHideMs + 500L
                )
            } catch (e: Exception) {
                pendingPaymentContext?.paymentCrop?.recycle()
                Log.e("TripValueOCR", "Overlay failed", e)
                removeOverlay()
            }
        }
    }


    private fun hideOverlayBeforeOcrCapture(reason: String) {
        try {
            overlaySuppressedForCapture = true
            Log.d("TripValueOCR", "HIDE_OVERLAY_BEFORE_CAPTURE reason=$reason")
            removeOverlay()
        } catch (e: Exception) {
            Log.e("TripValueOCR", "hideOverlayBeforeOcrCapture failed", e)
        }
    }

    private fun showParsedRideAfterCleanCapture(
        ride: ParsedRide,
        bitmap: Bitmap? = null,
        fullResult: Text? = null,
        ocrText: String? = null,
        reservationLayout: Boolean = ride.isReservation
    ) {
        pendingOverlayAfterCapture = ride.copy(
            tripMinutes = ride.tripMinutes ?: currentFrameTripMinutes
        )
        try {
            // Do not enqueue this behind Android's busy UI/OCR callback queue.
            // The old 20 ms post could be delayed for seconds on real devices.
            pendingOverlayAfterCapture?.let { parsed ->
                pendingOverlayAfterCapture = null
                overlaySuppressedForCapture = false
                Log.d(
                    "TripValueOCR",
                    "SHOW_OVERLAY_AFTER_CLEAN_CAPTURE fare=${parsed.fare} pickup=${parsed.pickup} trip=${parsed.trip}"
                )
                handleParsedRide(
                    parsed,
                    ocrText = ocrText,
                    paymentBitmap = bitmap,
                    paymentFullResult = fullResult
                )
            }
        } catch (e: Exception) {
            Log.e("TripValueOCR", "showParsedRideAfterCleanCapture failed", e)
        }
    }

    private fun removeOverlay() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { removeOverlay() }
            return
        }

        overlayHoldUntilMs = 0L
        val view = overlayView
        val closeView = overlayCloseView

        overlayAutoHideRunnable?.let(mainHandler::removeCallbacks)
        overlayAutoHideRunnable = null
        overlayWatchdogRunnable?.let { handler.removeCallbacks(it) }
        overlayWatchdogRunnable = null

        try {
            if (view != null) {
                RidePipelineProfiler.measure(RidePipelineProfiler.Stage.NOTIFICATION_DISMISSAL) {
                    windowManager?.removeViewImmediate(view)
                }
                RidePipelineProfiler.finishAndLogReport("overlay_dismissed", this)
                Log.d("TripValueOCR", "OVERLAY_WINDOW_REMOVED")
            } else if (closeView != null) {
                RidePipelineProfiler.measure(RidePipelineProfiler.Stage.NOTIFICATION_DISMISSAL) {
                    windowManager?.removeViewImmediate(closeView)
                }
                RidePipelineProfiler.finishAndLogReport("overlay_dismissed", this)
                Log.d("TripValueOCR", "OVERLAY_CLOSE_VIEW_REMOVED")
            }
        } catch (error: Exception) {
            Log.e("TripValueOCR", "REMOVE_OVERLAY_CARD_FAILED", error)
        } finally {
            overlayView = null
            overlayCloseView = null
            overlayPaymentView = null
            currentOverlayIsReservation = false
            // Compact: allow a later card with the same numbers after hide.
            // A71 keeps lastKey until card_gone / session finish so auto-hide
            // cannot respawn the same physical offer.
            if (isCompactScreen()) {
                lastKey = ""
                lastSentAt = 0L
            }
            Log.d("TripValueOCR", "Overlay Cleared")
        }
    }

    private fun animateAndRemoveOverlay(
        view: View,
        generation: Long,
        durationMs: Long
    ) {
        if (durationMs <= overlayActionHideMs) {
            removeOverlay()
            return
        }
        view.animate()
            .alpha(0f)
            .setDuration(durationMs)
            .withEndAction {
                if (overlayGeneration == generation && overlayView === view) {
                    removeOverlay()
                }
            }
            .start()
    }

    private fun suppressAndDismissOverlay(reason: String) {
        overlayActionInProgress = true
        pendingOverlayAfterCapture = null
        overlaySuppressedForCapture = false
        unconfirmedRide = null
        unconfirmedRideAtMs = 0L
        overlayGeneration += 1L
        overlayDismissedAtMs = SystemClock.elapsedRealtime()
        suppressedFare = lastOverlayFare
        suppressedPickup = lastOverlayPickup
        suppressedTrip = lastOverlayTrip
        suppressOverlayUntilMs = SystemClock.elapsedRealtime() + 10_000L
        overlayAutoHideRunnable?.let(mainHandler::removeCallbacks)
        overlayAutoHideRunnable = null
        removeOverlay()
        overlayDismissQueued = false
        // Terminal dismiss (X, Accept/X, card gone): wipe session caches so
        // Ride #2 cannot inherit PendingRideStore / lastOverlay* from Ride #1.
        finishCurrentRideSession("overlay_dismissed_$reason")
        Log.d("TripValueOCR", "OVERLAY_DISMISSED_AND_SUPPRESSED reason=$reason")
    }

    private fun requestOverlayDismiss(
        reason: String,
        expectedGeneration: Long = overlayGeneration
    ) {
        if (overlayDismissQueued || (overlayView == null && overlayCloseView == null)) return
        overlayDismissQueued = true
        mainHandler.postAtFrontOfQueue {
            if (overlayGeneration != expectedGeneration) {
                overlayDismissQueued = false
                Log.d(
                    "TripValueOCR",
                    "STALE_OVERLAY_DISMISS_IGNORED reason=$reason " +
                        "expected=$expectedGeneration current=$overlayGeneration"
                )
                return@postAtFrontOfQueue
            }
            if (overlayView != null || overlayCloseView != null) {
                suppressAndDismissOverlay(reason)
            } else {
                overlayDismissQueued = false
            }
        }
    }

    private fun showDecisionNotification(
        isGood: Boolean,
        fare: Double,
        pickup: Double,
        trip: Double,
        rate: Double
    ) {
        val arabic = prefersArabic()
        val title = if (arabic) {
            if (isGood) "✅ رحلة جيدة" else "❌ رحلة ضعيفة"
        } else {
            if (isGood) "✅ Good Ride" else "❌ Bad Ride"
        }
        val body = if (arabic) {
            "${String.format(Locale.US, "%.2f", fare)} ج.م | الاستلام ${String.format(Locale.US, "%.1f", pickup)} كم | الرحلة ${String.format(Locale.US, "%.1f", trip)} كم | ${String.format(Locale.US, "%.2f", rate)} ج.م/كم"
        } else {
            "${String.format(Locale.US, "%.2f", fare)} EGP | Pickup ${String.format(Locale.US, "%.1f", pickup)} km | Trip ${String.format(Locale.US, "%.1f", trip)} km | ${String.format(Locale.US, "%.2f", rate)} EGP/km"
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(false)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(3002, notification)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("TripValue OCR Monitor")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun prefersArabic(): Boolean {
        return getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
            .getBoolean("flutter.arabic_language", false)
    }

    private fun evaluationSettings(): EvaluationSettings {
        val preferences =
            getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        return EvaluationSettings(
            minimumRate = preferences.getLong(
                "flutter.evaluation_min_rate_tenths",
                80L
            ) / 10.0,
            maximumPickup = preferences.getLong(
                "flutter.evaluation_max_pickup_tenths",
                50L
            ) / 10.0,
            includePickup = preferences.getBoolean(
                "flutter.evaluation_include_pickup",
                true
            ),
            enableTimeFilter = preferences.getBoolean(
                "flutter.enable_time_filter",
                false
            ),
            maxTripMinutes = preferences.getLong(
                "flutter.max_trip_minutes",
                30L
            ).toInt().coerceIn(5, 180)
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "TripValue OCR Monitor",
                NotificationManager.IMPORTANCE_HIGH
            )

            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun showMonitorStoppedNotification() {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                3003,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(
                if (prefersArabic()) "توقفت مراقبة TripValue" else "TripValue monitoring stopped"
            )
            .setContentText(
                if (prefersArabic()) {
                    "افتح التطبيق واضغط ابدأ المراقبة قبل استقبال الرحلات"
                } else {
                    "Open the app and press Start Observation before receiving rides"
                }
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(3003, notification)
    }

    private fun cleanupProjection() {
        removeOverlay()

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }

        virtualDisplay = null
        imageReader = null
    }

    override fun onDestroy() {
        serviceDestroyed = true
        RideSessionManager.registerOcrClearHook(null)
        if (RideSessionManager.isActive()) {
            RideSessionManager.finishSession("service_destroyed")
        }
        overlayGeneration += 1L
        pendingOverlayAfterCapture = null
        mainHandler.removeCallbacksAndMessages(null)
        if (::handler.isInitialized) {
            handler.removeCallbacks(scanLoopRunnable)
            handler.removeCallbacks(tesseractIdleReleaseRunnable)
        }
        TesseractPriceReader.release()
        removeOverlay()
        if (activeInstance === this) {
            activeInstance = null
        }
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
            wakeLock = null
        }
        super.onDestroy()

        try {
            recognizer.close()
        } catch (_: Exception) {
        }

        cleanupProjection()

        try {
            mediaProjectionCallback?.let {
                mediaProjection?.unregisterCallback(it)
            }
        } catch (_: Exception) {
        }

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }

        handlerThread.quitSafely()
    }
}
