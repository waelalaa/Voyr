package com.example.tripvalue.detection

import android.util.Log

/**
 * Parses ride values from accessibility tree text (primary path).
 */
object AccessibilityParser {
    private const val TAG = "TripValueA11y"

    private val ARABIC_FARE_REGEX = Regex("""(\d{1,4}(?:\.\d{1,2})?)\s*ج\.?\s*م\.?""")
    private val FARE_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*(?:ج\.?\s*م|جم|EGP)|(?:ج\.?\s*م|جم|EGP)\s*(\d+(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val ARABIC_DISTANCE_REGEX = Regex(
        """\((?:لمسافة\s*)?(\d{1,3}(?:\.\d{1,2})?)\s*(?:كلم|كم|km)\)""",
        RegexOption.IGNORE_CASE
    )
    private val DISTANCE_REGEX = Regex("""\(([^)]*)\)""")

    data class ParsedRide(
        val fare: Double,
        val pickup: Double,
        val trip: Double,
        val source: String
    )

    fun parse(rawText: String?): ParsedRide? {
        if (rawText.isNullOrBlank()) return null
        val text = normalizeDigits(rawText)
        val fare = extractFare(text) ?: run {
            Log.d(TAG, "A11Y_PARSE_NO_FARE")
            return null
        }
        val distances = extractDistances(text)
        if (distances.size < 2) {
            Log.d(TAG, "A11Y_PARSE_NO_DISTANCES fare=$fare")
            return null
        }
        val pickup = distances[0]
        val trip = distances[1]
        val validation = ValidationEngine.validateRide(fare, pickup, trip)
        if (!validation.accepted) {
            Log.d(TAG, "A11Y_PARSE_REJECTED reason=${validation.reason}")
            return null
        }
        val ride = ParsedRide(fare, pickup, trip, "accessibility_text")
        Log.d(TAG, "A11Y_PARSE_OK fare=$fare pickup=$pickup trip=$trip")
        return ride
    }

    private fun extractFare(text: String): Double? {
        val candidates = mutableListOf<Double>()
        ARABIC_FARE_REGEX.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { value ->
            if (value in ValidationEngine.MIN_FARE..ValidationEngine.MAX_FARE && value >= 10.0) {
                candidates.add(value)
            }
        }
        for (match in FARE_REGEX.findAll(text)) {
            val value = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toDoubleOrNull()
                ?: continue
            if (value !in ValidationEngine.MIN_FARE..ValidationEngine.MAX_FARE) continue
            // Samsung A71: driver rating (4.xx) can appear near currency labels.
            if (value in 3.5..5.0) continue
            if (value < 10.0) continue
            candidates.add(value)
        }
        // The trip fare is the largest explicit currency amount on the card.
        return candidates.maxOrNull()
    }

    private fun extractDistances(text: String): List<Double> {
        val out = mutableListOf<Double>()
        ARABIC_DISTANCE_REGEX.findAll(text).forEach { match ->
            match.groupValues.getOrNull(1)?.toDoubleOrNull()?.let { raw ->
                if (raw in ValidationEngine.MIN_PICKUP..ValidationEngine.MAX_TRIP) {
                    out.add(raw)
                }
            }
        }
        if (out.size >= 2) return out.takeLast(2)
        DISTANCE_REGEX.findAll(text).forEach { match ->
            val inside = match.groupValues.getOrNull(1).orEmpty()
            val tokens = Regex("""\d+(?:\.\d+)?""").findAll(inside).map { it.value }.toList()
            if (tokens.isEmpty()) return@forEach
            val decimalTokens = tokens.filter { it.contains(".") }
            val chosen = if (decimalTokens.isNotEmpty()) decimalTokens.last() else tokens.last()
            val raw = chosen.toDoubleOrNull() ?: return@forEach
            val fixed = if (
                !chosen.contains(".") &&
                raw in 10.0..99.0 &&
                looksArabicDistance(inside)
            ) {
                raw / 10.0
            } else {
                raw
            }
            if (fixed in ValidationEngine.MIN_PICKUP..ValidationEngine.MAX_TRIP) {
                out.add(fixed)
            }
        }
        if (out.size >= 2) return out.takeLast(2)
        Regex("""(?i)Pickup\s*(\d{1,3}(?:\.\d+)?)\s*km""")
            .find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let(out::add)
        Regex("""(?i)Trip\s*(\d{1,3}(?:\.\d+)?)\s*km""")
            .find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let(out::add)
        return out
    }

    private fun looksArabicDistance(s: String): Boolean {
        val l = s.lowercase()
        return l.contains("a5") || l.contains("as") || l.contains("al5") || l.contains("als") ||
            l.contains("el5") || l.contains("els") || l.contains("ai5") || l.contains("ais") ||
            l.contains("a15") || l.contains("a1s") || l.contains("lual") || l.contains("lua")
    }

    private fun normalizeDigits(value: String): String {
        val arabic = "٠١٢٣٤٥٦٧٨٩"
        val persian = "۰۱۲۳۴۵۶۷۸۹"
        val output = StringBuilder(value.length)
        value.forEach { character ->
            if (character == '٬') return@forEach
            val arabicIndex = arabic.indexOf(character)
            if (arabicIndex >= 0) {
                output.append(arabicIndex)
                return@forEach
            }
            val persianIndex = persian.indexOf(character)
            if (persianIndex >= 0) {
                output.append(persianIndex)
                return@forEach
            }
            output.append(
                when (character) {
                    '٫', '،' -> '.'
                    else -> character
                }
            )
        }
        return output.toString()
    }
}
