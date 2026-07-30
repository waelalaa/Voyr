package com.example.tripvalue

import android.util.Log
import java.util.UUID

enum class RideSessionState {
    WAITING,
    DETECTED,
    ANALYZING,
    READY,
    ACCEPTED,
    DISMISSED,
    EXPIRED,
    FINISHED,
}

/**
 * Owns per-offer lifecycle so Ride #N never reuses Ride #N-1 presentation state.
 * [performFullReset] is the single entry point that wipes session-scoped caches via
 * registered OCR and accessibility hooks.
 */
object RideSessionManager {
    private const val TAG = "TripValueSession"

    data class RideSession(
        val id: String,
        val createdAtMs: Long,
        @Volatile var state: RideSessionState,
    )

    data class ResetOptions(
        val clearAccepted: Boolean = true,
        val clearOfferScreenText: Boolean = true,
        val preserveRecentlyGone: Boolean = false,
    )

    @Volatile
    private var current: RideSession? = null

    @Volatile
    private var ocrClearHook: (() -> Unit)? = null

    @Volatile
    private var accessibilityClearHook: (() -> Unit)? = null

    /** Read by accessibility clear hook during [performFullReset]. */
    @Volatile
    private var pendingResetOptions = ResetOptions()

    fun registerOcrClearHook(hook: (() -> Unit)?) {
        ocrClearHook = hook
    }

    fun registerAccessibilityClearHook(hook: (() -> Unit)?) {
        accessibilityClearHook = hook
    }

    fun currentResetOptions(): ResetOptions = pendingResetOptions

    fun currentSession(): RideSession? = current

    fun currentSessionId(): String? = current?.id

    fun isActive(): Boolean {
        val state = current?.state ?: return false
        return state != RideSessionState.FINISHED &&
            state != RideSessionState.DISMISSED &&
            state != RideSessionState.EXPIRED
    }

    /**
     * Single authoritative wipe for ride #N → #N+1 transitions. Cancels session
     * state, store caches, and runs OCR + accessibility reset hooks.
     */
    @Synchronized
    fun performFullReset(reason: String, options: ResetOptions = ResetOptions()) {
        pendingResetOptions = options

        val session = current
        if (session != null && session.state != RideSessionState.FINISHED) {
            val terminal = when {
                reason.contains("accept", ignoreCase = true) -> RideSessionState.ACCEPTED
                reason.contains("expir", ignoreCase = true) ||
                    reason.contains("ttl", ignoreCase = true) -> RideSessionState.EXPIRED
                reason.contains("dismiss", ignoreCase = true) ||
                    reason.contains("gone", ignoreCase = true) ||
                    reason.contains("reject", ignoreCase = true) ||
                    reason.contains("cleared", ignoreCase = true) ||
                    reason.contains("auto_hide", ignoreCase = true) -> RideSessionState.DISMISSED
                reason.contains("inactivity", ignoreCase = true) -> RideSessionState.EXPIRED
                else -> RideSessionState.FINISHED
            }
            Log.i(
                TAG,
                "Ride Session Finished session=${session.id} reason=$reason final=$terminal"
            )
            session.state = RideSessionState.FINISHED
        } else if (session != null) {
            Log.i(
                TAG,
                "Ride Session Finished session=${session.id} reason=$reason final=FINISHED"
            )
        }
        current = null

        clearRideState(reason, options)
        Log.i(TAG, "FULL_RESET reason=$reason")
    }

    /**
     * Starts a brand-new session. Any previous active session is finished and
     * its presentation caches are wiped before the new ID is assigned.
     */
    @Synchronized
    fun startNewSession(reason: String): RideSession {
        current?.takeIf { it.state != RideSessionState.FINISHED }?.let { previous ->
            Log.i(
                TAG,
                "Ride Session Finished session=${previous.id} reason=replaced_by_new " +
                    "final=${previous.state}"
            )
            performFullReset(
                reason = "replaced_by_new",
                options = ResetOptions(
                    clearAccepted = true,
                    clearOfferScreenText = false,
                    preserveRecentlyGone = false,
                )
            )
        }

        val session = RideSession(
            id = UUID.randomUUID().toString().replace("-", "").take(10),
            createdAtMs = System.currentTimeMillis(),
            state = RideSessionState.DETECTED,
        )
        current = session
        Log.i(TAG, "New Ride Detected reason=$reason session=${session.id}")
        Log.i(TAG, "Ride Session Started session=${session.id} reason=$reason")
        return session
    }

    /**
     * Ensures an active session exists for presentation without wiping a
     * session that accessibility already started for this same offer.
     */
    @Synchronized
    fun ensureActiveSession(reason: String): RideSession {
        val existing = current
        if (existing != null && isActive()) {
            return existing
        }
        return startNewSession(reason)
    }

    @Synchronized
    fun updateState(state: RideSessionState, detail: String = "") {
        val session = current ?: return
        if (session.state == RideSessionState.FINISHED) return
        session.state = state
        val suffix = if (detail.isBlank()) "" else " $detail"
        Log.i(
            TAG,
            "Ride Session Updated session=${session.id} state=$state$suffix"
        )
    }

    /** Terminates the current ride session and clears all presentation caches. */
    @Synchronized
    fun finishSession(reason: String, clearAccepted: Boolean = true) {
        performFullReset(
            reason = reason,
            options = ResetOptions(
                clearAccepted = clearAccepted,
                clearOfferScreenText = true,
                preserveRecentlyGone = reason.contains("card_gone", ignoreCase = true) ||
                    reason.contains("ocr_card_disappeared", ignoreCase = true),
            )
        )
    }

    private fun clearRideState(reason: String, options: ResetOptions) {
        PendingRideStore.discardSilently()
        PresentedRideStore.discard()
        if (options.clearAccepted) {
            AcceptedRideStore.clear()
        }
        if (options.clearOfferScreenText) {
            MyAccessibilityService.clearCachedOfferScreenText()
        }

        try {
            ocrClearHook?.invoke()
        } catch (error: Exception) {
            Log.e(TAG, "OCR clear hook failed reason=$reason", error)
        }
        try {
            accessibilityClearHook?.invoke()
        } catch (error: Exception) {
            Log.e(TAG, "Accessibility clear hook failed reason=$reason", error)
        }

        Log.i(TAG, "Ride State Cleared reason=$reason")
        Log.i(TAG, "LIFECYCLE_RESET reason=$reason")
        Log.i(TAG, "Overlay Cleared reason=$reason")
        Log.i(TAG, "OCR Reset reason=$reason")
        Log.i(TAG, "Accessibility Reset reason=$reason")
    }
}
