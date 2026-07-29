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
 * Detection pipelines stay intact; this only starts/finishes sessions and clears
 * session-scoped caches via registered hooks.
 */
object RideSessionManager {
    private const val TAG = "TripValueSession"

    data class RideSession(
        val id: String,
        val createdAtMs: Long,
        @Volatile var state: RideSessionState,
    )

    @Volatile
    private var current: RideSession? = null

    @Volatile
    private var ocrClearHook: (() -> Unit)? = null

    @Volatile
    private var accessibilityClearHook: (() -> Unit)? = null

    fun registerOcrClearHook(hook: (() -> Unit)?) {
        ocrClearHook = hook
    }

    fun registerAccessibilityClearHook(hook: (() -> Unit)?) {
        accessibilityClearHook = hook
    }

    fun currentSession(): RideSession? = current

    fun currentSessionId(): String? = current?.id

    fun isActive(): Boolean {
        val state = current?.state ?: return false
        return state != RideSessionState.FINISHED &&
            state != RideSessionState.DISMISSED &&
            state != RideSessionState.EXPIRED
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
            previous.state = RideSessionState.FINISHED
            // Keep incoming Uber screen text; the caller is mid-parse of the
            // new offer and already holds the fresh flattened text.
            clearRideState(
                reason = "replaced_by_new",
                clearAccepted = false,
                clearOfferScreenText = false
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

    /**
     * Terminates the current ride session and clears presentation caches so
     * the next Uber card cannot inherit Ride #1 values.
     *
     * Does not clear [AcceptedRideStore] (History accept-gating) or
     * accessibility "recently gone" accept snapshots.
     */
    @Synchronized
    fun finishSession(reason: String, clearAccepted: Boolean = false) {
        val session = current
        if (session == null || session.state == RideSessionState.FINISHED) {
            clearRideState(
                reason = reason,
                clearAccepted = clearAccepted,
                clearOfferScreenText = true
            )
            return
        }

        val terminal = when {
            reason.contains("accept", ignoreCase = true) -> RideSessionState.ACCEPTED
            reason.contains("expir", ignoreCase = true) ||
                reason.contains("ttl", ignoreCase = true) -> RideSessionState.EXPIRED
            reason.contains("dismiss", ignoreCase = true) ||
                reason.contains("gone", ignoreCase = true) ||
                reason.contains("reject", ignoreCase = true) ||
                reason.contains("cleared", ignoreCase = true) -> RideSessionState.DISMISSED
            else -> RideSessionState.FINISHED
        }
        session.state = terminal
        Log.i(
            TAG,
            "Ride Session Finished session=${session.id} reason=$reason final=$terminal"
        )
        session.state = RideSessionState.FINISHED
        clearRideState(
            reason = reason,
            clearAccepted = clearAccepted,
            clearOfferScreenText = true
        )
        current = null
    }

    private fun clearRideState(
        reason: String,
        clearAccepted: Boolean,
        clearOfferScreenText: Boolean
    ) {
        PendingRideStore.discardSilently()
        PresentedRideStore.discard()
        if (clearAccepted) {
            AcceptedRideStore.clear()
        }
        if (clearOfferScreenText) {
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
        Log.i(TAG, "Overlay Cleared reason=$reason")
        Log.i(TAG, "OCR Reset reason=$reason")
        Log.i(TAG, "Accessibility Reset reason=$reason")
    }
}
