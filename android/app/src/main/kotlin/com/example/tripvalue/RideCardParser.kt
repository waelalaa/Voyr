package com.example.tripvalue

import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.text.Text
import kotlin.math.abs

/**
 * V14 Spatial Ride Card Parser
 *
 * الهدف:
 * - نعامل السعر زي المسافات: لازم يطلع من مكانه الصح في كارت Uber.
 * - ممنوع ناخد أرقام عشوائية زي PARCEL 8547 أو وقت أو نسبة بطارية.
 * - السعر يتاخد من:
 *   1) سطر واضح فيه EGP + Pickup + Trip.
 *   2) أو بلوك السعر الموجود تحت UberX/Fare row وفوق pickup.
 * - لو السعر مش واضح، نرجع null بدل رقم غلط.
 */
object RideCardParser {

    data class RideValues(
        val fare: Double,
        val pickup: Double,
        val trip: Double,
        val source: String
    )

    private data class BlockInfo(
        val text: String,
        val norm: String,
        val box: Rect?
    ) {
        val left: Int get() = box?.left ?: 0
        val top: Int get() = box?.top ?: 0
        val right: Int get() = box?.right ?: 0
        val bottom: Int get() = box?.bottom ?: 0
        val width: Int get() = box?.width() ?: 0
        val height: Int get() = box?.height() ?: 0
        val area: Int get() = width * height
        val centerY: Int get() = box?.centerY() ?: 0
    }

    fun parseFromTextResult(result: Text): RideValues? {
        val blocks = result.textBlocks.map {
            BlockInfo(
                text = it.text,
                norm = normalize(it.text),
                box = it.boundingBox
            )
        }

        return parseBlocks(blocks)
    }

    fun parse(fullText: String, blockTexts: List<String> = fullText.lines()): RideValues? {
        val blocks = blockTexts.map { BlockInfo(it, normalize(it), null) }
        return parseBlocks(blocks)
    }

    private fun parseBlocks(rawBlocks: List<BlockInfo>): RideValues? {
        val rawMerged = rawBlocks.joinToString("\n") { it.norm }

        // TripValue's decision overlay is split by ML Kit into separate blocks
        // (fare, EGP/km and Pickup/Trip). Filtering blocks one by one is not
        // enough: the fare-only block can look exactly like Uber's fare. Reject
        // the text parser for this frame and let the pixel reader inspect the
        // actual fare rectangle instead.
        val overlayFingerprint =
            rawMerged.contains("EGP/KM", ignoreCase = true) &&
                rawMerged.contains("PICKUP", ignoreCase = true) &&
                rawMerged.contains("TRIP", ignoreCase = true)
        if (overlayFingerprint) {
            Log.d("TripValueParser", "PARSER_SKIPPED_OWN_OVERLAY_FINGERPRINT")
            return null
        }

        val blocks = rawBlocks
            .filter { it.norm.isNotBlank() }
            .filterNot { isOwnTripValueUi(it.norm) }

        val merged = blocks.joinToString("\n") { it.norm }

        // 1) أفضل حالة: السطر المجمع من Uber/overlay بعد القراءة.
        parseCompactLine(blocks)?.let {
            Log.d("TripValueParser", "PARSER_COMPACT=$it")
            return it
        }

        // 2) المسافات من نفس منطق الأقواس.
        val distances = extractDistances(merged)
        if (distances.size < 2) {
            Log.d("TripValueParser", "PARSER_NO_DISTANCES text=$merged")
            return null
        }

        val pickup = distances[0]
        val trip = distances[1]

        // 3) سعر صريح فيه EGP بعيد عن UI بتاعنا.
        extractFareWithEgp(merged)?.let { fare ->
            val ride = RideValues(fare, pickup, trip, "explicit_egp_plus_distances")
            if (isPlausible(ride)) {
                Log.d("TripValueParser", "PARSER_EGP=$ride")
                return ride
            }
        }

        // 4) السعر من مكانه جوه كارت Uber فقط، مش أي رقم عشوائي.
        extractSpatialFare(blocks, pickup, trip)?.let { fare ->
            val ride = RideValues(fare, pickup, trip, "spatial_fare_near_uber_card")
            if (isPlausible(ride)) {
                Log.d("TripValueParser", "PARSER_SPATIAL=$ride")
                return ride
            }
        }

        Log.d("TripValueParser", "PARSER_NO_RESULT text=$merged")
        return null
    }

    private fun parseCompactLine(blocks: List<BlockInfo>): RideValues? {
        for (block in blocks) {
            val line = block.norm

            if (!line.contains("EGP", true)) continue
            if (!line.contains("Pickup", true)) continue
            if (!line.contains("Trip", true)) continue

            val fare = Regex("""(?i)\b(\d{2,4}(?:\.\d{1,2})?)\s*EGP\b""")
                .find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

            val pickup = Regex("""(?i)Pickup\s*(\d{1,3}(?:\.\d+)?)\s*km""")
                .find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

            val trip = Regex("""(?i)Trip\s*(\d{1,3}(?:\.\d+)?)\s*km""")
                .find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

            if (fare != null && pickup != null && trip != null) {
                val ride = RideValues(fare, pickup, trip, "compact_line")
                if (isPlausible(ride)) return ride
            }
        }

        return null
    }

    private fun extractFareWithEgp(text: String): Double? {
        val values = mutableListOf<Double>()

        Regex("""(?i)\b(\d{2,4}(?:\.\d{1,2})?)\s*EGP\b""")
            .findAll(text)
            .forEach { it.groupValues.getOrNull(1)?.toDoubleOrNull()?.let(values::add) }

        Regex("""(?i)\bEGP\s*(\d{2,4}(?:\.\d{1,2})?)\b""")
            .findAll(text)
            .forEach { it.groupValues.getOrNull(1)?.toDoubleOrNull()?.let(values::add) }

        return values.filter { it in 20.0..7000.0 }.maxOrNull()
    }

    private fun extractSpatialFare(blocks: List<BlockInfo>, pickup: Double, trip: Double): Double? {
        val product = blocks
            .filter { isProductLine(it.norm) }
            .maxByOrNull { it.area }

        val firstPickup = blocks
            .filter { isPickupDistanceLine(it.norm) }
            .minByOrNull { it.top }

        if (product == null || firstPickup == null || product.box == null || firstPickup.box == null) {
            Log.d(
                "TripValueParser",
                "SPATIAL_MISSING_ANCHORS product=${product?.norm} pickup=${firstPickup?.norm} all=${blocks.joinToString(" || ") { it.norm }}"
            )
            return null
        }

        val yMin = product.bottom
        val yMax = firstPickup.top

        val candidates = mutableListOf<Pair<Double, String>>()

        for (b in blocks) {
            if (b.box == null) continue
            if (b.top < yMin - 15 || b.bottom > yMax + 15) continue
            if (isBadFareCandidateLine(b.norm)) continue

            val vals = extractFareNumbersFromLine(b.norm)

            vals.forEach { value ->
                if (isPlausibleFare(value, pickup, trip)) {
                    candidates.add(value to b.norm)
                }
            }
        }

        Log.d(
            "TripValueParser",
            "SPATIAL_FARE_CANDIDATES=${candidates.joinToString(" | ") { "${it.first} <= ${it.second}" } } yMin=$yMin yMax=$yMax product=${product.norm} pickupLine=${firstPickup.norm}"
        )

        return candidates.maxByOrNull { it.first }?.first
    }

    private fun extractFareNumbersFromLine(line: String): List<Double> {
        val values = mutableListOf<Double>()
        val clean = normalizePriceLikeText(line)

        // رقم عادي بفاصلة.
        Regex("""\d{2,4}\.\d{1,2}""").findAll(clean).forEach { m ->
            m.value.toDoubleOrNull()?.let(values::add)
        }

        // أرقام ملتصقة، بس في منطقة السعر فقط.
        Regex("""\b\d{4,6}\b""").findAll(clean).forEach { m ->
            val x = m.value
            (x.dropLast(2) + "." + x.takeLast(2)).toDoubleOrNull()?.let(values::add)
        }

        return values.distinct()
    }

    private fun extractDistances(text: String): List<Double> {
        val out = mutableListOf<Double>()

        Regex("""\(([^)]*)\)""").findAll(text).forEach { match ->
            val inside = match.groupValues.getOrNull(1).orEmpty()
            val tokens = Regex("""\d+(?:\.\d+)?""").findAll(inside).map { it.value }.toList()
            if (tokens.isEmpty()) return@forEach

            val decimalTokens = tokens.filter { it.contains(".") }
            val chosen = if (decimalTokens.isNotEmpty()) decimalTokens.last() else tokens.last()
            val raw = chosen.toDoubleOrNull() ?: return@forEach

            val fixed = if (!chosen.contains(".") && raw in 10.0..99.0 && looksArabicDistance(inside)) raw / 10.0 else raw
            if (fixed in 0.1..500.0) out.add(fixed)
        }

        if (out.size >= 2) return out.distinct()

        Regex("""(?i)Pickup\s*(\d{1,3}(?:\.\d+)?)\s*km""")
            .find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let(out::add)

        Regex("""(?i)Trip\s*(\d{1,3}(?:\.\d+)?)\s*km""")
            .find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let(out::add)

        return out.distinct()
    }

    private fun isProductLine(s: String): Boolean {
        val l = s.lowercase()
        return l.contains("uberx") || l.contains("5aver") || l.contains("saver") ||
            l.contains("scooter") || l.contains("5c00ter") || l.contains("sc00ter") ||
            l.contains("intercity")
    }

    private fun isPickupDistanceLine(s: String): Boolean {
        val l = s.lowercase()
        return l.contains("(al5") ||
            l.contains("(als") ||
            l.contains("(a15") ||
            l.contains("(a1s") ||
            l.contains("(a5") ||
            l.contains("(as") ||
            l.contains("(ai5") ||
            l.contains("(ais") ||
            l.contains("pickup")
    }

    private fun isBadFareCandidateLine(s: String): Boolean {
        val l = s.lowercase()

        if (l.contains("parcel")) return true
        if (l.contains("uber")) return true
        if (l.contains("saver") || l.contains("5aver")) return true
        if (l.contains("pickup") || l.contains("trip") || l.contains("km")) return true
        if (l.contains("(") || l.contains(")")) return true
        if (l.contains("%")) return true
        if (Regex("""\d{1,2}:\d{2}""").containsMatchIn(l)) return true

        // Rating line 4.xx
        if (Regex("""^\s*4\.\d{1,2}\s*[A*]?$""").matches(l)) return true

        return false
    }

    private fun isPlausibleFare(fare: Double, pickup: Double, trip: Double): Boolean {
        val total = pickup + trip
        if (total <= 0.0) return false

        val rate = fare / total

        if (fare !in 20.0..7000.0) return false
        if (rate < 3.0 || rate > 45.0) return false
        if (total > 20.0 && rate > 22.0) return false
        if (total > 40.0 && rate > 12.5) return false

        return true
    }

    private fun isPlausible(ride: RideValues): Boolean {
        return isPlausibleFare(ride.fare, ride.pickup, ride.trip)
    }

    private fun looksArabicDistance(s: String): Boolean {
        val l = s.lowercase()
        return l.contains("a5") || l.contains("as") ||
            l.contains("al5") || l.contains("als") ||
            l.contains("el5") || l.contains("els") ||
            l.contains("ai5") || l.contains("ais") ||
            l.contains("a15") || l.contains("a1s") ||
            l.contains("lual") || l.contains("lua")
    }

    private fun isOwnTripValueUi(text: String): Boolean {
        val l = text.lowercase()
        return l.contains("tripvalue") ||
            l.contains("ocr running") ||
            l.contains("today revenue") ||
            l.contains("start ocr") ||
            l.contains("stop monitor") ||
            l.contains("stop ocr")
    }

    private fun normalize(input: String): String {
        return input
            .replace("٠", "0").replace("١", "1").replace("٢", "2")
            .replace("٣", "3").replace("٤", "4").replace("٥", "5")
            .replace("٦", "6").replace("٧", "7").replace("٨", "8")
            .replace("٩", "9")
            .replace("٬", "").replace("٫", ".").replace("،", ".").replace(",", ".")
            .replace("|", " | ")
            .replace("  ", " ")
            .trim()
    }

    private fun normalizePriceLikeText(input: String): String {
        return normalize(input)
            .replace("O", "0").replace("o", "0")
            .replace("I", "1").replace("l", "1").replace("L", "1")
            .replace("S", "5").replace("s", "5")
            .replace("B", "8")
            .replace(" ", "")
    }
}
