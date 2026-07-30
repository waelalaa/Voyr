package com.example.tripvalue.accessibility

import android.graphics.Rect
import com.example.tripvalue.profiling.RidePipelineProfiler
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * Read-only accessibility tree walks with immediate [AccessibilityNodeInfo] recycling.
 * Never retains node references beyond a single walk.
 */
object AccessibilityNodeReader {

    private val FARE_SIGNAL_REGEX =
        Regex("""(\d{1,4}(?:\.\d{1,2})?)\s*(?:ج\.?\s*م\.?|egp)""", RegexOption.IGNORE_CASE)
    private val DISTANCE_SIGNAL_REGEX =
        Regex("""\((?:لمسافة\s*)?(\d{1,3}(?:\.\d{1,2})?)\s*(?:كلم|كم|km)\)""", RegexOption.IGNORE_CASE)
    private val PAYMENT_CASH_REGEX = Regex(
        """cash\s*pay|الدفع\s*نقد|دفع\s*نقد|نقد(?:اً|ا)?""",
        RegexOption.IGNORE_CASE
    )
    private val PAYMENT_CARD_REGEX = Regex(
        """card\s*pay|electronic\s*pay|visa|فيزا|بطاقة|الدفع\s*ال[إi]لكتروني|دفع\s*[إi]لكتروني""",
        RegexOption.IGNORE_CASE
    )

    data class ClickSnapshot(
        val className: String,
        val eventText: String,
        val bounds: Rect,
        val clickedText: String
    )

    fun readWindowText(
        root: AccessibilityNodeInfo?,
        maxNodes: Int = 220,
        earlyExit: Boolean = true
    ): String {
        if (root == null) return ""
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val values = ArrayList<String>(64)
        queue.addLast(root)
        var visited = 0
        val traverseStartNs = System.nanoTime()
        try {
            while (queue.isNotEmpty() && visited < maxNodes) {
                val node = queue.removeFirst()
                visited++
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(values::add)
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let(values::add)
                if (earlyExit && values.size >= 6 && hasCompleteOfferSignals(values)) {
                    break
                }
                for (index in 0 until node.childCount) {
                    node.getChild(index)?.let(queue::addLast)
                }
                if (node !== root) {
                    recycleSafely(node)
                }
            }
            recycleQueue(queue)
        } finally {
            RidePipelineProfiler.addStageDuration(
                RidePipelineProfiler.Stage.TREE_TRAVERSAL,
                (System.nanoTime() - traverseStartNs) / 1_000_000L
            )
            recycleSafely(root)
        }
        val extractStartNs = System.nanoTime()
        val text = values.distinct().joinToString(" ")
        RidePipelineProfiler.addStageDuration(
            RidePipelineProfiler.Stage.TEXT_EXTRACTION,
            (System.nanoTime() - extractStartNs) / 1_000_000L
        )
        return text
    }

    fun collectClickSnapshot(
        event: AccessibilityEvent,
        className: String,
        screenWidth: Int,
        screenHeight: Int,
        maxDepth: Int = 3,
        boundsMaxDepth: Int = 6
    ): ClickSnapshot {
        val values = ArrayList<String>(4)
        event.text.mapNotNullTo(values) { it?.toString()?.trim() }
        event.contentDescription?.toString()?.trim()?.let(values::add)

        val source = event.source
        var bounds = Rect()
        val walked = ArrayList<AccessibilityNodeInfo>(boundsMaxDepth)
        try {
            // Text: walk up to maxDepth, stop at first clickable node.
            var textNode = source
            var textDepth = 0
            while (textNode != null && textDepth < maxDepth) {
                val current = textNode
                current.text?.toString()?.trim()?.let(values::add)
                current.contentDescription?.toString()?.trim()?.let(values::add)
                textNode = if (current.isClickable) {
                    null
                } else {
                    val parent = current.parent
                    if (parent != null && parent !== current && textNode !== source) {
                        walked.add(textNode)
                    }
                    parent
                }
                textDepth++
            }

            // Bounds: prefer control-sized ancestor within boundsMaxDepth.
            var boundsNode = source
            var boundsDepth = 0
            var widest = Rect()
            while (boundsNode != null && boundsDepth < boundsMaxDepth) {
                val nodeBounds = Rect()
                boundsNode.getBoundsInScreen(nodeBounds)
                if (!nodeBounds.isEmpty) {
                    if (nodeBounds.width() * nodeBounds.height() >
                        widest.width() * widest.height()
                    ) {
                        widest = Rect(nodeBounds)
                    }
                    if (screenWidth > 0 && screenHeight > 0 &&
                        nodeBounds.width() <= screenWidth * 0.85 &&
                        nodeBounds.height() <= screenHeight * 0.25
                    ) {
                        bounds = nodeBounds
                        break
                    }
                }
                val parent = boundsNode.parent
                if (boundsNode !== source) walked.add(boundsNode)
                boundsNode = parent
                boundsDepth++
            }
            if (bounds.isEmpty) bounds = widest
        } finally {
            walked.forEach(::recycleSafely)
            recycleSafely(source)
        }

        val clickedText = values
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")
            .replace("\u200f", "")
            .replace("\u200e", "")
            .lowercase()

        val eventText = event.text
            ?.joinToString(" ") { it?.toString().orEmpty() }
            .orEmpty()
            .trim()

        return ClickSnapshot(
            className = className,
            eventText = eventText,
            bounds = bounds,
            clickedText = clickedText
        )
    }

    fun contentHash(text: String): Int = text.hashCode()

    /** Fare + pickup/trip distances + payment keyword all present in collected text. */
    fun hasCompleteOfferSignals(textChunks: List<String>): Boolean {
        if (textChunks.isEmpty()) return false
        return hasCompleteOfferSignals(textChunks.joinToString(" "))
    }

    fun hasCompleteOfferSignals(flatText: String): Boolean {
        if (flatText.isBlank()) return false
        val hasFare = FARE_SIGNAL_REGEX.containsMatchIn(flatText)
        val distanceCount = DISTANCE_SIGNAL_REGEX.findAll(flatText).count()
        val hasPayment =
            PAYMENT_CASH_REGEX.containsMatchIn(flatText) ||
                PAYMENT_CARD_REGEX.containsMatchIn(flatText)
        return hasFare && distanceCount >= 2 && hasPayment
    }

    fun recycleSafely(node: AccessibilityNodeInfo?) {
        if (node == null) return
        runCatching { node.recycle() }
    }

    private fun recycleQueue(queue: ArrayDeque<AccessibilityNodeInfo>) {
        while (queue.isNotEmpty()) {
            recycleSafely(queue.removeFirst())
        }
    }
}
